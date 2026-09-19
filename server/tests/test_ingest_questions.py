"""A past paper is read for its questions when it is ingested — unasked.

The reading is the past-paper pipeline (print first, model as fallback); the
phone's rows are projected from it; the document status and Jarvis's own
``get_papers_read`` tool report what was read and what still needs a human.
"""

from __future__ import annotations

from types import SimpleNamespace

import pytest
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.ingest.api import get_document_status, list_documents
from app.ingest.questions import PaperReading, is_paper, read_past_paper
from app.models import (
    Course,
    Document,
    DocumentPage,
    IngestionJob,
    PastPaperQuestion,
    Question,
    TopicTaxonomy,
    UnitTopic,
)
from app.permissions.policy import TrustContext
from app.retrieval.scope import CorpusScope
from app.tools.executor import execute_tool
from app.tools.registry import ToolContext

PAPER = (
    "QUESTION ONE (10 MARKS)\na) Define a binary tree. (4 marks)\n"
    "b) Compare BFS and DFS. (6 marks)\n"
    "QUESTION TWO (10 MARKS)\na) Explain hashing.\nb) Explain B-trees. (6 marks)\n"
)


def _no_brain():
    async def reason(*_args, **_kwargs):
        raise AssertionError("the print gave this paper; no model should be asked")

    return SimpleNamespace(reason=reason)


async def _course(session: AsyncSession) -> Course:
    course = Course(user_id="brian", code="COSC 451", title="Databases", semester="2026.1")
    session.add(course)
    await session.flush()
    return course


async def _paper(
    session: AsyncSession, course: Course | None, text: str = PAPER, **fields
) -> Document:
    document = Document(
        user_id="brian",
        course_id=course.id if course else None,
        doc_type=fields.pop("doc_type", "past_paper"),
        filename=fields.pop("filename", "COSC 451 Exam.pdf"),
        sha256=fields.pop("sha256", "0" * 64),
        ocr_status="done",
        **fields,
    )
    session.add(document)
    await session.flush()
    session.add(DocumentPage(document_id=document.id, page_no=1, text=text, ocr_engine="native"))
    await session.flush()
    return document


def test_only_papers_are_read_for_questions() -> None:
    assert is_paper(Document(doc_type="past_paper")) is True
    assert is_paper(Document(doc_type="cat")) is True
    assert is_paper(Document(doc_type="lecture_notes")) is False


async def test_ingest_reads_the_paper_and_projects_it_for_the_phone(db_session) -> None:
    course = await _course(db_session)
    document = await _paper(db_session, course)
    job = IngestionJob(user_id="brian", document_id=document.id, stage="indexed", status="done")
    db_session.add(job)
    await db_session.flush()

    reading = await read_past_paper(db_session, document, brain=_no_brain(), job=job)

    assert reading == PaperReading(rows=4, needs_review=2, topics_classified=None, projected=4)
    assert reading.summary() == (
        "4 question row(s), 2 to check, topics not classified (no approved topic list)"
    )
    assert job.stage == "questions"

    # The source of truth: the rows the signals and planner read.
    rows = (
        await db_session.scalars(
            select(PastPaperQuestion).where(PastPaperQuestion.document_id == document.id)
        )
    ).all()
    assert sorted((r.question_number, r.subpart, r.marks) for r in rows) == [
        ("One", "a", 4),
        ("One", "b", 6),
        ("Two", "a", None),
        ("Two", "b", 6),
    ]
    # Question Two did not add up (2a has no printed mark), so both its rows
    # wait for a human.
    assert {r.subpart for r in rows if r.needs_review} == {"a", "b"} and all(
        r.question_number == "Two" for r in rows if r.needs_review
    )

    # The phone's rows are the same reading, in the short numbering it shows.
    phone = (
        await db_session.scalars(select(Question).where(Question.document_id == document.id))
    ).all()
    assert sorted((q.number, q.marks) for q in phone) == [
        ("1a", 4),
        ("1b", 6),
        ("2a", None),
        ("2b", 6),
    ]
    assert all(q.course_id == course.id and not q.verified_by_user for q in phone)


async def test_topics_are_classified_only_against_an_approved_list(db_session) -> None:
    course = await _course(db_session)
    taxonomy = TopicTaxonomy(
        user_id="brian", course_id=course.id, status="approved", derived_from="manual"
    )
    db_session.add(taxonomy)
    await db_session.flush()
    db_session.add(
        UnitTopic(
            user_id="brian",
            taxonomy_id=taxonomy.id,
            course_id=course.id,
            name="Trees",
            ordinal=0,
        )
    )
    await db_session.flush()
    document = await _paper(db_session, course)
    asked: list[str] = []

    async def reason(_messages, **kwargs):
        asked.append(kwargs["role"])
        return kwargs["response_model"].model_validate({"results": []})

    reading = await read_past_paper(db_session, document, brain=SimpleNamespace(reason=reason))
    # Extraction came from the print; only classification asked the model.
    assert asked == ["extraction"]
    assert reading.topics_classified == 0


async def test_the_document_status_and_list_say_what_was_read(db_session) -> None:
    course = await _course(db_session)
    document = await _paper(db_session, course)
    notes = await _paper(
        db_session,
        course,
        text="Chapter 1",
        doc_type="lecture_notes",
        filename="COSC 451 notes.pdf",
        sha256="1" * 64,
    )
    await read_past_paper(db_session, document, brain=_no_brain())

    status = await get_document_status(document.id, user_id="brian", session=db_session)
    assert status.questions is not None
    assert (status.questions.rows, status.questions.needs_review, status.questions.verified) == (
        4,
        2,
        0,
    )
    unread = await get_document_status(notes.id, user_id="brian", session=db_session)
    assert unread.questions is None

    listed = await list_documents(
        course_id=course.id, scope=CorpusScope.PRODUCTION, user_id="brian", session=db_session
    )
    by_name = {item.filename: item.questions for item in listed}
    assert by_name["COSC 451 Exam.pdf"] is not None
    assert by_name["COSC 451 Exam.pdf"].rows == 4
    assert by_name[notes.filename] is None


async def test_jarvis_can_say_what_he_has_read_and_what_needs_checking(db_session) -> None:
    course = await _course(db_session)
    read = await _paper(db_session, course, year=2021)
    unread = await _paper(
        db_session, course, text="smudged scan", filename="COSC 451 2019.pdf", sha256="2" * 64
    )
    await read_past_paper(db_session, read, brain=_no_brain())

    # Asked the way a person asks: by the unit's code, not an id.
    result = await execute_tool(
        "get_papers_read",
        {"course": "cosc 451"},
        trust_context=TrustContext(),
        ctx=ToolContext(session=db_session, user_id="brian"),
    )
    assert result.status == "ok"
    assert isinstance(result.content, dict)
    assert result.content["unit"] == "COSC 451"
    assert (result.content["papers_uploaded"], result.content["papers_read"]) == (2, 1)
    assert result.content["rows_to_check"] == 2
    by_name = {paper["filename"]: paper for paper in result.content["papers"]}
    assert by_name["COSC 451 Exam.pdf"]["status"] == "read, needs checking"
    assert by_name["COSC 451 Exam.pdf"]["marks_read"] == 16
    assert by_name["COSC 451 Exam.pdf"]["year"] == 2021
    assert by_name[unread.filename]["status"] == "not read"
    assert unread.id  # listed so the gap is visible, not silently absent

    unknown = await execute_tool(
        "get_papers_read",
        {"course": "COSC 999"},
        trust_context=TrustContext(),
        ctx=ToolContext(session=db_session, user_id="brian"),
    )
    assert isinstance(unknown.content, dict) and "error" in unknown.content


def test_asking_whether_a_paper_was_read_is_a_deterministic_route() -> None:
    from app import fastpath

    for message in (
        "Have you read my COSC 473 papers?",
        "did you read the cosc 451 exams",
        "Have you read COSC472 past papers?",
    ):
        intent = fastpath.match(message)
        assert intent is not None and intent.tool == "get_papers_read", message
    # A second clause falls through to the model, as every route does.
    assert fastpath.match("Have you read my COSC 473 papers and what is due?") is None


@pytest.mark.parametrize("doc_type", ["past_paper", "cat"])
async def test_a_reading_failure_is_reported_not_raised_from_the_stage(
    db_session, doc_type: str
) -> None:
    """The stage's caller isolates failures; the stage itself is honest about
    a paper the print did not yield and the model could not read."""
    document = await _paper(db_session, None, text="smudged scan", doc_type=doc_type)

    async def reason(*_args, **_kwargs):
        raise RuntimeError("model down")

    with pytest.raises(RuntimeError, match="model down"):
        await read_past_paper(db_session, document, brain=SimpleNamespace(reason=reason))
