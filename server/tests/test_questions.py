"""M6b — the phone's question rows, human correction, and the F1 evaluation.

Since 2026-09-18 the phone's rows are a projection of the past-paper reading:
the print is read first and a model is only the fallback. The fake brain here
plays that fallback (no network, no key). Correction endpoints are called as
plain functions against the isolated in-memory ``db_session``.
"""

from __future__ import annotations

from typing import Any
from uuid import uuid4

import pytest
from fastapi import HTTPException
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.papers import ExtractedPaper
from app.academics.papers import ExtractedQuestion as PaperQuestion
from app.models import Document, DocumentPage, Question
from app.questions.api import (
    correct_question,
    delete_question,
    list_document_questions,
    verify_question,
)
from app.questions.schemas import ExtractedQuestion, QuestionUpdate
from app.questions.service import evaluate_extraction, extract_questions


class _FakeBrain:
    """Duck-typed BrainProvider playing the model fallback of the paper reader."""

    def __init__(self, questions: list[ExtractedQuestion]) -> None:
        self.questions = questions
        self.calls = 0

    async def reason(
        self,
        messages: list[dict[str, Any]],
        *,
        response_model: type[Any] | None = None,
        tools: list[dict[str, Any]] | None = None,
        role: str = "default",
    ) -> Any:
        self.calls += 1
        assert role == "extraction"
        assert response_model is ExtractedPaper
        return ExtractedPaper(
            questions=[
                PaperQuestion(question_number=q.number, text=q.text, marks=q.marks)
                for q in self.questions
            ]
        )


async def _doc_with_text(session: AsyncSession, text: str, user_id: str = "brian") -> Document:
    doc = Document(
        user_id=user_id,
        filename="paper.pdf",
        content_type="application/pdf",
        sha256=uuid4().hex,
        ocr_status="done",
    )
    session.add(doc)
    await session.flush()
    session.add(DocumentPage(document_id=doc.id, page_no=1, text=text, ocr_engine="native"))
    await session.flush()
    return doc


async def _questions(session: AsyncSession, document_id: str) -> list[Question]:
    rows = (
        (await session.execute(select(Question).where(Question.document_id == document_id)))
        .scalars()
        .all()
    )
    return list(rows)


@pytest.mark.asyncio
async def test_extract_creates_unverified_questions(db_session: AsyncSession) -> None:
    doc = await _doc_with_text(db_session, "1. Define a binary tree. (10 marks)")
    brain = _FakeBrain(
        [
            ExtractedQuestion(number="1", text="Define a binary tree.", marks=10),
            ExtractedQuestion(number="2", text="Compare BFS and DFS.", marks=10),
        ]
    )

    created = await extract_questions(db_session, doc, brain=brain)

    assert brain.calls == 1
    assert len(created) == 2
    assert all(q.verified_by_user is False for q in created)
    assert {q.text for q in created} == {"Define a binary tree.", "Compare BFS and DFS."}
    assert created[0].user_id == "brian"


@pytest.mark.asyncio
async def test_reextraction_preserves_verified(db_session: AsyncSession) -> None:
    """A human's version of a question stands; a re-read adds only what is new."""
    doc = await _doc_with_text(db_session, "1. Old question.")
    first = await extract_questions(
        db_session, doc, brain=_FakeBrain([ExtractedQuestion(number="1", text="Old question.")])
    )
    first[0].verified_by_user = True  # a human confirmed it
    await db_session.flush()

    await extract_questions(
        db_session,
        doc,
        brain=_FakeBrain(
            [
                ExtractedQuestion(number="1", text="Fresh question."),
                ExtractedQuestion(number="2", text="A new one."),
            ]
        ),
    )

    rows = await _questions(db_session, doc.id)
    texts = {q.text for q in rows}
    assert "Old question." in texts  # verified row kept
    assert "Fresh question." not in texts  # the machine does not shadow the human
    assert "A new one." in texts  # what the re-read found that was not there
    assert len(rows) == 2


@pytest.mark.asyncio
async def test_a_typeset_paper_is_read_from_print_with_no_model_call(
    db_session: AsyncSession,
) -> None:
    """The phone's rows come from the same reading the signals use."""
    doc = await _doc_with_text(
        db_session,
        "QUESTION ONE (10 MARKS)\na) Define a binary tree. (4 marks)\n"
        "b) Compare BFS and DFS. (6 marks)\n",
    )
    brain = _FakeBrain([])

    created = await extract_questions(db_session, doc, brain=brain)

    assert brain.calls == 0
    assert [(q.number, q.marks, q.page_no) for q in created] == [("1a", 4, 1), ("1b", 6, 1)]
    assert created[0].text == "Define a binary tree."
    assert all(q.verified_by_user is False for q in created)


@pytest.mark.asyncio
async def test_correct_question_updates_and_verifies(db_session: AsyncSession) -> None:
    doc = await _doc_with_text(db_session, "1. Explain the question in some detail.")
    (created,) = await extract_questions(
        db_session, doc, brain=_FakeBrain([ExtractedQuestion(number="1", text="typo txt")])
    )
    assert created.verified_by_user is False

    out = await correct_question(
        created.id,
        QuestionUpdate(text="Corrected text.", marks=5),
        user_id="brian",
        session=db_session,
    )
    assert out.text == "Corrected text."
    assert out.marks == 5
    assert out.verified_by_user is True


@pytest.mark.asyncio
async def test_verify_and_delete(db_session: AsyncSession) -> None:
    doc = await _doc_with_text(db_session, "1. Explain the question in some detail.")
    (created,) = await extract_questions(
        db_session, doc, brain=_FakeBrain([ExtractedQuestion(number="1", text="q")])
    )

    verified = await verify_question(created.id, user_id="brian", session=db_session)
    assert verified.verified_by_user is True

    result = await delete_question(created.id, user_id="brian", session=db_session)
    assert result == {"deleted": created.id}
    assert await _questions(db_session, doc.id) == []


@pytest.mark.asyncio
async def test_correction_is_owner_scoped(db_session: AsyncSession) -> None:
    doc = await _doc_with_text(
        db_session, "1. Explain the question in some detail.", user_id="brian"
    )
    (created,) = await extract_questions(
        db_session, doc, brain=_FakeBrain([ExtractedQuestion(number="1", text="q")])
    )
    with pytest.raises(HTTPException) as exc:
        await correct_question(
            created.id, QuestionUpdate(text="hijack"), user_id="mallory", session=db_session
        )
    assert exc.value.status_code == 404


@pytest.mark.asyncio
async def test_list_returns_document_questions(db_session: AsyncSession) -> None:
    doc = await _doc_with_text(db_session, "1. Explain the question in some detail.")
    await extract_questions(
        db_session,
        doc,
        brain=_FakeBrain(
            [
                ExtractedQuestion(number="1", text="First."),
                ExtractedQuestion(number="2", text="Second."),
            ]
        ),
    )
    listed = await list_document_questions(doc.id, user_id="brian", session=db_session)
    assert {q.text for q in listed} == {"First.", "Second."}


def test_evaluate_extraction_scores_f1() -> None:
    gold = [
        "Define a binary search tree.",
        "Compare BFS and DFS traversal.",
        "State the time complexity of quicksort.",
    ]
    # Two correct (token-overlap matches despite minor differences), one spurious.
    predicted = [
        "Define a binary search tree",
        "Compare BFS and DFS traversal in graphs",
        "What is your favourite colour?",
    ]
    result = evaluate_extraction(predicted, gold)
    assert result["true_positives"] == 2
    assert result["false_positives"] == 1
    assert result["false_negatives"] == 1
    assert result["precision"] == pytest.approx(2 / 3)
    assert result["recall"] == pytest.approx(2 / 3)
    assert result["f1"] == pytest.approx(2 / 3)


def test_evaluate_extraction_perfect_and_empty() -> None:
    gold = ["a b c", "d e f"]
    assert evaluate_extraction(gold, gold)["f1"] == pytest.approx(1.0)
    empty = evaluate_extraction([], gold)
    assert empty["f1"] == 0.0
    assert empty["recall"] == 0.0


def test_extract_endpoint_requires_auth(client: Any) -> None:
    resp = client.post("/documents/does-not-exist/questions/extract")
    assert resp.status_code == 401


@pytest.mark.asyncio
async def test_the_deck_lists_what_waits_and_a_batch_confirms_it(db_session: AsyncSession) -> None:
    from app.models import Course
    from app.questions.api import unverified_questions, verify_questions
    from app.questions.schemas import VerifyBatchIn

    course = Course(user_id="brian", code="COSC 434", title="Distributed Systems", semester="Y4S1")
    db_session.add(course)
    await db_session.flush()
    doc = await _doc_with_text(db_session, "1. Define a distributed system.\n2. Explain RPC.")
    doc.course_id = course.id
    theirs = await _doc_with_text(db_session, "1. Not mine.", user_id="someone-else")
    await db_session.flush()
    for document, owner in ((doc, "brian"), (theirs, "someone-else")):
        for number in ("1", "2"):
            db_session.add(
                Question(
                    user_id=owner,
                    document_id=document.id,
                    course_id=document.course_id,
                    number=number,
                    text=f"Question {number}",
                )
            )
    await db_session.flush()

    deck = await unverified_questions(user_id="brian", session=db_session, limit=10)
    assert [card.number for card in deck] == ["1", "2"]
    assert deck[0].course_code == "COSC 434"
    assert deck[0].document_name == "paper.pdf"

    result = await verify_questions(
        VerifyBatchIn(ids=[deck[0].id, "not-a-question"]), user_id="brian", session=db_session
    )
    assert (result.verified, result.remaining) == (1, 1)
    # Again: nothing new is verified, and the other owner's rows are untouched.
    again = await verify_questions(
        VerifyBatchIn(ids=[deck[0].id]), user_id="brian", session=db_session
    )
    assert (again.verified, again.remaining) == (0, 1)
    assert [
        card.id for card in await unverified_questions(user_id="brian", session=db_session)
    ] == [deck[1].id]
    theirs_rows = await _questions(db_session, theirs.id)
    assert all(not row.verified_by_user for row in theirs_rows)
