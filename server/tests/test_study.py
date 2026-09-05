"""M6c — attempts and analytics (gated on verified questions)."""

from __future__ import annotations

from typing import Any
from uuid import uuid4

import pytest
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Document, Question
from app.study.service import analytics_summary, record_attempt, weak_questions


async def _question(
    session: AsyncSession, *, verified: bool, user_id: str = "brian", text: str = "Q?"
) -> Question:
    doc = Document(user_id=user_id, filename="p.pdf", sha256=uuid4().hex, ocr_status="done")
    session.add(doc)
    await session.flush()
    question = Question(user_id=user_id, document_id=doc.id, text=text, verified_by_user=verified)
    session.add(question)
    await session.flush()
    return question


async def _attempts(session: AsyncSession, question: Question, corrects: list[bool]) -> None:
    for is_correct in corrects:
        await record_attempt(
            session,
            user_id=question.user_id,
            question_id=question.id,
            is_correct=is_correct,
            confidence=None,
        )


@pytest.mark.asyncio
async def test_record_attempt_and_ownership(db_session: AsyncSession) -> None:
    question = await _question(db_session, verified=True)
    attempt = await record_attempt(
        db_session, user_id="brian", question_id=question.id, is_correct=True, confidence=4
    )
    assert attempt is not None
    assert attempt.is_correct is True
    assert attempt.confidence == 4

    # Another user can't attempt Brian's question.
    assert (
        await record_attempt(
            db_session, user_id="mallory", question_id=question.id, is_correct=True, confidence=None
        )
        is None
    )


@pytest.mark.asyncio
async def test_summary_counts_only_verified_questions(db_session: AsyncSession) -> None:
    verified = await _question(db_session, verified=True, text="verified")
    unverified = await _question(db_session, verified=False, text="unverified")
    await _attempts(db_session, verified, [True, True, False])  # 2/3 on verified
    await _attempts(db_session, unverified, [False, False])  # must be ignored

    summary = await analytics_summary(db_session, "brian")
    assert summary.verified_questions == 1
    assert summary.attempted_questions == 1
    assert summary.total_attempts == 3  # only the verified question's attempts
    assert summary.correct == 2
    assert summary.accuracy == pytest.approx(2 / 3)


@pytest.mark.asyncio
async def test_weak_questions_orders_by_accuracy(db_session: AsyncSession) -> None:
    strong = await _question(db_session, verified=True, text="strong")
    weak = await _question(db_session, verified=True, text="weak")
    await _attempts(db_session, strong, [True, True, True])  # 100%
    await _attempts(db_session, weak, [False, False, True])  # 33%

    ranked = await weak_questions(db_session, "brian", limit=10)
    assert [w.text for w in ranked] == ["weak", "strong"]  # lowest accuracy first
    assert ranked[0].accuracy == pytest.approx(1 / 3)


@pytest.mark.asyncio
async def test_weak_questions_ignores_unverified(db_session: AsyncSession) -> None:
    unverified = await _question(db_session, verified=False, text="unverified")
    await _attempts(db_session, unverified, [False, False])
    assert await weak_questions(db_session, "brian") == []


def test_attempt_endpoint_requires_auth(client: Any) -> None:
    resp = client.post("/questions/x/attempts", json={"is_correct": True})
    assert resp.status_code == 401
