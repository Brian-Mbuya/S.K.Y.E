"""§8 — document classification and unit linking."""

from __future__ import annotations

from typing import Any
from uuid import uuid4

import pytest
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.ingest.api import list_documents, update_document
from app.ingest.classify import DocumentClassification, classify_document
from app.ingest.schemas import DocumentUpdate
from app.models import Course, Document, DocumentPage, Question


class _FakeBrain:
    def __init__(self, result: DocumentClassification) -> None:
        self.result = result

    async def reason(
        self,
        messages: list[dict[str, Any]],
        *,
        response_model: type[Any] | None = None,
        tools: list[dict[str, Any]] | None = None,
        role: str = "default",
    ) -> Any:
        assert response_model is DocumentClassification
        assert role == "extraction"
        return self.result


async def _course(session: AsyncSession, code: str = "COSC 464") -> Course:
    course = Course(user_id="brian", code=code, title="Cryptography", semester="SEM1")
    session.add(course)
    await session.flush()
    return course


async def _doc(session: AsyncSession, text: str, course_id: str | None = None) -> Document:
    doc = Document(
        user_id="brian",
        filename="p.pdf",
        sha256=uuid4().hex,
        ocr_status="done",
        course_id=course_id,
    )
    session.add(doc)
    await session.flush()
    session.add(DocumentPage(document_id=doc.id, page_no=1, text=text, ocr_engine="native"))
    await session.flush()
    return doc


@pytest.mark.asyncio
async def test_classify_sets_type_and_links_course(db_session: AsyncSession) -> None:
    course = await _course(db_session)
    doc = await _doc(db_session, "COSC 464 End Sem Exam. Question 1. Define AES.")
    # Note the spaceless code — matching must normalise.
    brain = _FakeBrain(
        DocumentClassification(doc_type="past_paper", course_code="COSC464", course_confidence=0.9)
    )
    await classify_document(db_session, doc, brain=brain)
    assert doc.doc_type == "past_paper"
    assert doc.course_id == course.id


@pytest.mark.asyncio
async def test_classify_low_confidence_leaves_unlinked(db_session: AsyncSession) -> None:
    await _course(db_session)
    doc = await _doc(db_session, "Some ambiguous notes.")
    brain = _FakeBrain(
        DocumentClassification(
            doc_type="lecture_notes", course_code="COSC 464", course_confidence=0.2
        )
    )
    await classify_document(db_session, doc, brain=brain)
    assert doc.doc_type == "lecture_notes"
    assert doc.course_id is None


@pytest.mark.asyncio
async def test_classify_never_overrides_explicit_link(db_session: AsyncSession) -> None:
    linked = await _course(db_session, code="COSC 464")
    other = await _course(db_session, code="COSC 435")
    doc = await _doc(db_session, "text", course_id=linked.id)
    brain = _FakeBrain(
        DocumentClassification(
            doc_type="past_paper", course_code="COSC 435", course_confidence=0.99
        )
    )
    await classify_document(db_session, doc, brain=brain)
    assert doc.course_id == linked.id  # untouched
    assert other.id != linked.id


@pytest.mark.asyncio
async def test_update_document_relinks_questions(db_session: AsyncSession) -> None:
    course = await _course(db_session)
    doc = await _doc(db_session, "text")
    q = Question(user_id="brian", document_id=doc.id, text="Q?", verified_by_user=False)
    db_session.add(q)
    await db_session.flush()

    await update_document(
        doc.id,
        DocumentUpdate(course_id=course.id, doc_type="past_paper"),
        user_id="brian",
        session=db_session,
    )
    refreshed_doc = await db_session.get(Document, doc.id)
    assert refreshed_doc is not None
    assert refreshed_doc.course_id == course.id
    assert refreshed_doc.doc_type == "past_paper"
    question = (await db_session.execute(select(Question).where(Question.id == q.id))).scalar_one()
    assert question.course_id == course.id


@pytest.mark.asyncio
async def test_list_documents_filters_by_course(db_session: AsyncSession) -> None:
    """The in-unit Materials view fetches only that unit's documents."""
    course = await _course(db_session)
    other = await _course(db_session, code="COSC 435")
    mine = await _doc(db_session, "linked to this unit", course_id=course.id)
    await _doc(db_session, "linked elsewhere", course_id=other.id)
    await _doc(db_session, "unlinked entirely")

    scoped = await list_documents(course_id=course.id, user_id="brian", session=db_session)
    assert [d.id for d in scoped] == [mine.id]
    assert scoped[0].course_id == course.id

    everything = await list_documents(user_id="brian", session=db_session)
    assert len(everything) == 3
