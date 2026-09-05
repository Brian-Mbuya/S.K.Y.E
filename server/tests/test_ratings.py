"""M9 — Elo topic ratings, gated behind a minimum verified-attempt count."""

from __future__ import annotations

from uuid import uuid4

import pytest
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Attempt, Course, Document, Question, Topic
from app.study.ratings import (
    RATINGS_MIN_VERIFIED_ATTEMPTS,
    _elo,
    get_topic_ratings,
    update_topic_rating,
)


async def _question(
    session: AsyncSession, *, verified: bool = True, with_topic: bool = True
) -> tuple[Question, Topic | None]:
    course = Course(user_id="brian", code=uuid4().hex[:8], title="CS", semester="2025")
    session.add(course)
    await session.flush()
    topic: Topic | None = None
    if with_topic:
        topic = Topic(user_id="brian", course_id=course.id, name="Graphs")
        session.add(topic)
        await session.flush()
    doc = Document(user_id="brian", filename="p.pdf", sha256=uuid4().hex, ocr_status="done")
    session.add(doc)
    await session.flush()
    question = Question(
        user_id="brian",
        document_id=doc.id,
        text="Q?",
        verified_by_user=verified,
        topic_id=topic.id if topic else None,
    )
    session.add(question)
    await session.flush()
    return question, topic


def test_elo_direction() -> None:
    assert _elo(1500.0, True) > 1500.0
    assert _elo(1500.0, False) < 1500.0


@pytest.mark.asyncio
async def test_update_rating_moves_with_outcome(db_session: AsyncSession) -> None:
    question, _ = await _question(db_session)
    up = await update_topic_rating(db_session, "brian", question.id, is_correct=True)
    assert up is not None
    assert up.rating > 1500.0
    assert up.matches == 1

    down = await update_topic_rating(db_session, "brian", question.id, is_correct=False)
    assert down is not None
    assert down.matches == 2


@pytest.mark.asyncio
async def test_update_skips_unverified_or_untopic(db_session: AsyncSession) -> None:
    unverified, _ = await _question(db_session, verified=False)
    assert await update_topic_rating(db_session, "brian", unverified.id, is_correct=True) is None

    no_topic, _ = await _question(db_session, with_topic=False)
    assert await update_topic_rating(db_session, "brian", no_topic.id, is_correct=True) is None


@pytest.mark.asyncio
async def test_ratings_locked_below_threshold(db_session: AsyncSession) -> None:
    question, _ = await _question(db_session)
    db_session.add_all(
        [Attempt(user_id="brian", question_id=question.id, is_correct=True) for _ in range(5)]
    )
    await db_session.flush()
    await update_topic_rating(db_session, "brian", question.id, is_correct=True)

    response = await get_topic_ratings(db_session, "brian")
    assert response.locked is True
    assert response.ratings == []
    assert response.needed == RATINGS_MIN_VERIFIED_ATTEMPTS


@pytest.mark.asyncio
async def test_ratings_unlock_at_threshold(db_session: AsyncSession) -> None:
    question, _ = await _question(db_session)
    db_session.add_all(
        [
            Attempt(user_id="brian", question_id=question.id, is_correct=True)
            for _ in range(RATINGS_MIN_VERIFIED_ATTEMPTS)
        ]
    )
    await db_session.flush()
    await update_topic_rating(db_session, "brian", question.id, is_correct=True)

    response = await get_topic_ratings(db_session, "brian")
    assert response.locked is False
    assert response.verified_attempts >= RATINGS_MIN_VERIFIED_ATTEMPTS
    assert [r.topic_name for r in response.ratings] == ["Graphs"]
