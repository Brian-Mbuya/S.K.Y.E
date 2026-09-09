"""Deterministic data for the Today dashboard and the unit-based Study home.

Counts are real (documents/questions/attempts linked to each course). Anything
unknown is None/empty so the UI never invents a value.
"""

from __future__ import annotations

from datetime import UTC, datetime
from typing import Any

from sqlalchemy import case, func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.schemas import TodayOverview, UnitCard
from app.academics.service import _next_occurrence, next_class, today_classes, upcoming_deadlines
from app.models import Attempt, Course, Document, Question, TimetableEvent
from app.planner.service import get_plan, reviews_due
from app.retrieval.scope import course_filter


async def today_overview(session: AsyncSession, user_id: str) -> TodayOverview:
    """Full Today in one query pass, with no model call anywhere in it.

    The focus strip is read, never generated: building a plan is a write, and a
    screen that silently replans every time it is opened would make the plan
    change under the user while they read it.
    """
    plan = await get_plan(session, user_id)
    return TodayOverview(
        next_class=await next_class(session, user_id),
        today_classes=await today_classes(session, user_id),
        deadlines=await upcoming_deadlines(session, user_id, days=14),
        focus=[
            {
                "id": item.id,
                "title": item.title,
                "kind": item.kind,
                "start": item.start_at.isoformat(),
                "end": item.end_at.isoformat(),
                "minutes": item.minutes,
                "status": item.status,
                "why": item.reasons,
            }
            for item in plan.items
        ],
        reviews_due=await reviews_due(session, user_id),
        free_minutes=plan.free_minutes,
        scheduled_minutes=plan.scheduled_minutes,
    )


async def _course_next_class(
    session: AsyncSession, user_id: str, course_id: str, now: datetime
) -> dict[str, Any] | None:
    events = (
        (
            await session.execute(
                select(TimetableEvent).where(
                    TimetableEvent.user_id == user_id,
                    TimetableEvent.deleted_at.is_(None),
                    TimetableEvent.course_id == course_id,
                )
            )
        )
        .scalars()
        .all()
    )
    if not events:
        return None
    soonest = min(events, key=lambda e: _next_occurrence(e, now))
    occurrence = _next_occurrence(soonest, now)
    return {
        "weekday": soonest.weekday,
        "start_time": soonest.start_time.isoformat(timespec="minutes"),
        "end_time": soonest.end_time.isoformat(timespec="minutes"),
        "venue": soonest.venue or "",
        "starts_at": occurrence.isoformat(),
    }


async def unit_cards(session: AsyncSession, user_id: str) -> list[UnitCard]:
    courses = (
        (
            await session.execute(
                select(Course)
                .where(
                    Course.user_id == user_id,
                    Course.deleted_at.is_(None),
                    course_filter(),
                )
                .order_by(Course.code)
            )
        )
        .scalars()
        .all()
    )
    now = datetime.now(UTC)
    cards: list[UnitCard] = []
    for course in courses:
        materials = (
            await session.execute(
                select(func.count(Document.id)).where(
                    Document.user_id == user_id, Document.course_id == course.id
                )
            )
        ).scalar_one()
        questions = (
            await session.execute(
                select(func.count(Question.id)).where(
                    Question.user_id == user_id, Question.course_id == course.id
                )
            )
        ).scalar_one()
        verified = (
            await session.execute(
                select(func.count(Question.id)).where(
                    Question.user_id == user_id,
                    Question.course_id == course.id,
                    Question.verified_by_user.is_(True),
                )
            )
        ).scalar_one()
        total_attempts, correct = (
            await session.execute(
                select(
                    func.count(Attempt.id),
                    func.coalesce(func.sum(case((Attempt.is_correct, 1), else_=0)), 0),
                )
                .join(Question, Question.id == Attempt.question_id)
                .where(
                    Question.user_id == user_id,
                    Question.course_id == course.id,
                    Question.verified_by_user.is_(True),
                )
            )
        ).one()
        cards.append(
            UnitCard(
                id=course.id,
                code=course.code,
                title=course.title,
                semester=course.semester,
                next_class=await _course_next_class(session, user_id, course.id, now),
                materials_count=materials,
                questions_count=questions,
                verified_questions=verified,
                attempts=total_attempts,
                accuracy=(correct / total_attempts) if total_attempts else None,
            )
        )
    return cards
