"""Today overview + unit cards (Study home)."""

from __future__ import annotations

from datetime import time
from uuid import uuid4

import pytest
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.dashboard import today_overview, unit_cards
from app.models import Attempt, Course, Document, Question, TimetableEvent


async def _course(session: AsyncSession, code: str = "COSC 464") -> Course:
    course = Course(user_id="brian", code=code, title="Cryptography", semester="SEM1")
    session.add(course)
    await session.flush()
    return course


@pytest.mark.asyncio
async def test_unit_cards_report_real_counts(db_session: AsyncSession) -> None:
    course = await _course(db_session)
    doc = Document(
        user_id="brian",
        filename="p.pdf",
        sha256=uuid4().hex,
        ocr_status="done",
        course_id=course.id,
    )
    session_add = db_session.add
    session_add(doc)
    await db_session.flush()
    q = Question(
        user_id="brian",
        document_id=doc.id,
        course_id=course.id,
        text="Q?",
        verified_by_user=True,
    )
    session_add(q)
    await db_session.flush()
    session_add(Attempt(user_id="brian", question_id=q.id, is_correct=True))
    session_add(Attempt(user_id="brian", question_id=q.id, is_correct=False))
    await db_session.flush()

    cards = await unit_cards(db_session, "brian")
    assert len(cards) == 1
    card = cards[0]
    assert card.code == "COSC 464"
    assert card.materials_count == 1
    assert card.questions_count == 1
    assert card.verified_questions == 1
    assert card.attempts == 2
    assert card.accuracy == pytest.approx(0.5)
    assert card.next_class is None  # no timetable event yet


@pytest.mark.asyncio
async def test_unit_card_accuracy_none_without_attempts(db_session: AsyncSession) -> None:
    await _course(db_session, code="COSC 473")
    cards = await unit_cards(db_session, "brian")
    assert cards[0].accuracy is None
    assert cards[0].attempts == 0


@pytest.mark.asyncio
async def test_unit_card_includes_next_class(db_session: AsyncSession) -> None:
    course = await _course(db_session)
    db_session.add(
        TimetableEvent(
            user_id="brian",
            course_id=course.id,
            weekday=1,
            start_time=time(10, 0),
            end_time=time(11, 0),
            venue="LT1",
            tz="Africa/Nairobi",
        )
    )
    await db_session.flush()
    cards = await unit_cards(db_session, "brian")
    assert cards[0].next_class is not None
    assert cards[0].next_class["venue"] == "LT1"


@pytest.mark.asyncio
async def test_today_overview_shape(db_session: AsyncSession) -> None:
    overview = await today_overview(db_session, "brian")
    assert overview.next_class is None
    assert overview.today_classes == []
    assert overview.deadlines == []


@pytest.mark.asyncio
async def test_today_carries_the_planner_focus_strip(
    db_session: AsyncSession, planner_at_morning: object
) -> None:
    """Full Today is one request and never waits on a model."""
    from datetime import UTC, datetime
    from zoneinfo import ZoneInfo

    from app.models import StudyTask
    from app.planner.service import generate_plan

    course = await _course(db_session, code="COSC 434")
    await db_session.commit()

    empty = await today_overview(db_session, "brian")
    # No plan built is "no plan yet", not "nothing to do".
    assert empty.focus == []
    assert empty.reviews_due == 0

    db_session.add(
        StudyTask(
            user_id="brian",
            course_id=course.id,
            topic_id="tp1",
            title="Revise consensus",
            kind="revision",
            estimated_minutes=60,
            remaining_minutes=60,
        )
    )
    await db_session.commit()
    today = datetime.now(UTC).astimezone(ZoneInfo("Africa/Nairobi")).date()
    await generate_plan(db_session, "brian", day=today)
    await db_session.commit()

    overview = await today_overview(db_session, "brian")
    assert overview.focus, "a built plan should surface on Today"
    assert all(block["why"] for block in overview.focus)
    assert overview.scheduled_minutes > 0
