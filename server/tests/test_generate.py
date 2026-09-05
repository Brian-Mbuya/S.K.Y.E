"""§9 — practice-paper generation (new questions, not extraction)."""

from __future__ import annotations

from typing import Any
from uuid import uuid4

import pytest
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Course, Document, DocumentPage
from app.questions.generate import (
    GeneratedPaper,
    GeneratedQuestion,
    generate_practice,
)


class _FakeBrain:
    def __init__(self, questions: list[GeneratedQuestion]) -> None:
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
        assert response_model is GeneratedPaper
        return GeneratedPaper(questions=self.questions)


async def _course(session: AsyncSession, code: str = "COSC 464") -> Course:
    course = Course(user_id="brian", code=code, title="Cryptography", semester="SEM1")
    session.add(course)
    await session.flush()
    return course


@pytest.mark.asyncio
async def test_generate_creates_generated_questions_grounded(db_session: AsyncSession) -> None:
    course = await _course(db_session)
    doc = Document(
        user_id="brian",
        filename="p.pdf",
        sha256=uuid4().hex,
        ocr_status="done",
        course_id=course.id,
    )
    db_session.add(doc)
    await db_session.flush()
    db_session.add(
        DocumentPage(
            document_id=doc.id,
            page_no=1,
            text="AES is a symmetric block cipher used widely in practice.",
            ocr_engine="native",
        )
    )
    await db_session.flush()

    brain = _FakeBrain(
        [
            GeneratedQuestion(
                number="1", text="Explain the AES key schedule.", marks=10, difficulty="hard"
            )
        ]
    )
    created, grounded = await generate_practice(
        db_session, "brian", course.id, brain=brain, count=5
    )

    assert grounded is True
    assert len(created) == 1
    q = created[0]
    assert q.generated is True
    assert q.difficulty == "hard"
    assert q.course_id == course.id
    assert q.document_id is None  # not tied to a single source doc


@pytest.mark.asyncio
async def test_generate_ungrounded_without_material(db_session: AsyncSession) -> None:
    course = await _course(db_session)
    brain = _FakeBrain([GeneratedQuestion(text="Define confidentiality.", marks=5)])
    created, grounded = await generate_practice(
        db_session, "brian", course.id, brain=brain, count=5
    )
    assert grounded is False
    assert len(created) == 1


@pytest.mark.asyncio
async def test_generate_respects_count_and_skips_empty(db_session: AsyncSession) -> None:
    course = await _course(db_session)
    brain = _FakeBrain(
        [
            GeneratedQuestion(text="Q1", marks=5),
            GeneratedQuestion(text="   ", marks=5),  # skipped
            GeneratedQuestion(text="Q2", marks=5),
            GeneratedQuestion(text="Q3", marks=5),
        ]
    )
    created, _ = await generate_practice(db_session, "brian", course.id, brain=brain, count=2)
    assert [q.text for q in created] == ["Q1", "Q2"]


@pytest.mark.asyncio
async def test_generate_rejects_other_user(db_session: AsyncSession) -> None:
    course = await _course(db_session)
    with pytest.raises(LookupError):
        await generate_practice(db_session, "mallory", course.id, brain=_FakeBrain([]), count=5)
