"""M7 — FSRS scheduling and the greedy time-blocker."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta
from uuid import uuid4

import pytest
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Document, Question
from app.study.blocker import build_study_plan
from app.study.fsrs import schedule_review
from app.study.schemas import DueReview
from app.study.service import due_reviews


async def _question(session: AsyncSession, *, verified: bool = True) -> Question:
    doc = Document(user_id="brian", filename="p.pdf", sha256=uuid4().hex, ocr_status="done")
    session.add(doc)
    await session.flush()
    question = Question(user_id="brian", document_id=doc.id, text="Q?", verified_by_user=verified)
    session.add(question)
    await session.flush()
    return question


@pytest.mark.asyncio
async def test_schedule_review_sets_future_due(db_session: AsyncSession) -> None:
    question = await _question(db_session)
    state = await schedule_review(db_session, "brian", question.id, is_correct=True)
    assert state is not None
    assert state.reps == 1
    assert state.due_at > datetime.now(UTC)
    assert state.stability > 0


@pytest.mark.asyncio
async def test_incorrect_is_scheduled_sooner_than_correct(db_session: AsyncSession) -> None:
    good_q = await _question(db_session)
    again_q = await _question(db_session)
    good = await schedule_review(db_session, "brian", good_q.id, is_correct=True)
    again = await schedule_review(db_session, "brian", again_q.id, is_correct=False)
    assert good is not None and again is not None
    assert again.due_at < good.due_at  # a wrong answer comes back sooner


@pytest.mark.asyncio
async def test_schedule_review_is_owner_scoped(db_session: AsyncSession) -> None:
    question = await _question(db_session)
    assert await schedule_review(db_session, "mallory", question.id, is_correct=True) is None


@pytest.mark.asyncio
async def test_due_reviews_returns_past_due_verified(db_session: AsyncSession) -> None:
    question = await _question(db_session, verified=True)
    state = await schedule_review(db_session, "brian", question.id, is_correct=True)
    assert state is not None
    state.due_at = datetime.now(UTC) - timedelta(days=1)  # force it overdue
    await db_session.flush()

    due = await due_reviews(db_session, "brian", now=datetime.now(UTC))
    assert [d.question_id for d in due] == [question.id]


def test_build_study_plan_greedy() -> None:
    now = datetime.now(UTC)
    due = [
        DueReview(question_id=f"q{i}", text="t", due_at=now, stability=1.0, difficulty=1.0)
        for i in range(5)
    ]
    # A 15-minute slot at 5 min/question fits 3.
    plan = build_study_plan(due, [(now, now + timedelta(minutes=15))], minutes_per_question=5)
    assert len(plan.blocks) == 1
    assert plan.blocks[0].question_ids == ["q0", "q1", "q2"]
    assert plan.unscheduled == 2


def test_build_study_plan_multiple_slots() -> None:
    now = datetime.now(UTC)
    due = [
        DueReview(question_id=f"q{i}", text="t", due_at=now, stability=1.0, difficulty=1.0)
        for i in range(4)
    ]
    slots = [
        (now, now + timedelta(minutes=10)),  # fits 2
        (now + timedelta(hours=1), now + timedelta(hours=1, minutes=20)),  # fits 4, needs 2
    ]
    plan = build_study_plan(due, slots, minutes_per_question=5)
    assert [len(b.question_ids) for b in plan.blocks] == [2, 2]
    assert plan.unscheduled == 0
