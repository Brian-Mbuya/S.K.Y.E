"""Deterministic academic queries and calculations.

No language model is used here. The LLM may format these results, but dates,
selection, and arithmetic are owned by Python and SQL.
"""

from __future__ import annotations

from datetime import UTC, date, datetime, timedelta
from decimal import Decimal
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from sqlalchemy import or_, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.schemas import GradeSummary, GradeTarget
from app.models import Assessment, Course, Profile, TimetableEvent

_DEFAULT_TARGETS = (50.0, 60.0, 70.0, 80.0)
_WEEKDAY_NAMES = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]
_WEEKDAY_LOOKUP = {
    "monday": 0,
    "mon": 0,
    "tuesday": 1,
    "tue": 1,
    "tues": 1,
    "wednesday": 2,
    "wed": 2,
    "thursday": 3,
    "thu": 3,
    "thur": 3,
    "thurs": 3,
    "friday": 4,
    "fri": 4,
    "saturday": 5,
    "sat": 5,
    "sunday": 6,
    "sun": 6,
}


def parse_weekday(value: str) -> int | None:
    """Parse "Tuesday" / "tue" / "1" to a weekday index (Monday=0), or None."""
    text = value.strip().lower()
    if not text:
        return None
    if text.isdigit():
        number = int(text)
        return number if 0 <= number <= 6 else None
    return _WEEKDAY_LOOKUP.get(text)


async def class_schedule(
    session: AsyncSession,
    user_id: str,
    *,
    course: str = "",
    day: str = "",
) -> list[dict[str, str | int]]:
    """Weekly class times, optionally filtered by course (code or name) and day.

    Empty filters return the whole weekly timetable. Course matches a code or
    title substring, so "Cryptography" resolves the same event as "COSC 464".
    """
    stmt = (
        select(TimetableEvent, Course)
        .join(Course, Course.id == TimetableEvent.course_id)
        .where(TimetableEvent.user_id == user_id)
    )
    if course.strip():
        pattern = f"%{course.strip()}%"
        stmt = stmt.where(or_(Course.code.ilike(pattern), Course.title.ilike(pattern)))
    weekday = parse_weekday(day)
    if weekday is not None:
        stmt = stmt.where(TimetableEvent.weekday == weekday)
    stmt = stmt.order_by(TimetableEvent.weekday, TimetableEvent.start_time)
    rows = (await session.execute(stmt)).all()
    result: list[dict[str, str | int]] = []
    for event, matched_course in rows:
        payload = _event_payload(event, matched_course)
        payload["weekday_name"] = _WEEKDAY_NAMES[event.weekday]
        result.append(payload)
    return result


async def _user_timezone(session: AsyncSession, user_id: str) -> ZoneInfo:
    tz_name = (
        await session.execute(select(Profile.tz).where(Profile.user_id == user_id))
    ).scalar_one_or_none()
    try:
        return ZoneInfo(tz_name or "UTC")
    except ZoneInfoNotFoundError:
        return ZoneInfo("UTC")


def _event_payload(
    event: TimetableEvent,
    course: Course,
    *,
    occurrence_date: date | None = None,
) -> dict[str, str | int]:
    payload: dict[str, str | int] = {
        "event_id": event.id,
        "course_id": course.id,
        "course_code": course.code,
        "course_title": course.title,
        "weekday": event.weekday,
        "start_time": event.start_time.isoformat(timespec="minutes"),
        "end_time": event.end_time.isoformat(timespec="minutes"),
        "venue": event.venue or "",
        "tz": event.tz,
    }
    if occurrence_date is not None:
        start = datetime.combine(occurrence_date, event.start_time, tzinfo=ZoneInfo(event.tz))
        payload["starts_at"] = start.isoformat()
    return payload


async def today_classes(
    session: AsyncSession,
    user_id: str,
    *,
    now: datetime | None = None,
) -> list[dict[str, str | int]]:
    now_utc = now or datetime.now(UTC)
    if now_utc.tzinfo is None:
        raise ValueError("now must be timezone-aware")
    user_tz = await _user_timezone(session, user_id)
    local_date = now_utc.astimezone(user_tz).date()
    stmt = (
        select(TimetableEvent, Course)
        .join(Course, Course.id == TimetableEvent.course_id)
        .where(
            TimetableEvent.user_id == user_id,
            TimetableEvent.weekday == local_date.weekday(),
            TimetableEvent.deleted_at.is_(None),
            Course.deleted_at.is_(None),
        )
        .order_by(TimetableEvent.start_time)
    )
    rows = (await session.execute(stmt)).all()
    return [_event_payload(event, course, occurrence_date=local_date) for event, course in rows]


def _next_occurrence(event: TimetableEvent, now_utc: datetime) -> datetime:
    event_tz = ZoneInfo(event.tz)
    local_now = now_utc.astimezone(event_tz)
    days_ahead = (event.weekday - local_now.weekday()) % 7
    event_date = local_now.date() + timedelta(days=days_ahead)
    candidate = datetime.combine(event_date, event.start_time, tzinfo=event_tz)
    if candidate <= local_now:
        candidate += timedelta(days=7)
    return candidate


async def next_class(
    session: AsyncSession,
    user_id: str,
    *,
    now: datetime | None = None,
) -> dict[str, str | int] | None:
    now_utc = now or datetime.now(UTC)
    if now_utc.tzinfo is None:
        raise ValueError("now must be timezone-aware")
    stmt = (
        select(TimetableEvent, Course)
        .join(Course, Course.id == TimetableEvent.course_id)
        .where(
            TimetableEvent.user_id == user_id,
            TimetableEvent.deleted_at.is_(None),
            Course.deleted_at.is_(None),
        )
    )
    rows = (await session.execute(stmt)).all()
    if not rows:
        return None
    event, course = min(rows, key=lambda row: _next_occurrence(row[0], now_utc))
    occurrence = _next_occurrence(event, now_utc)
    payload = _event_payload(event, course, occurrence_date=occurrence.date())
    payload["starts_at"] = occurrence.isoformat()
    return payload


async def upcoming_deadlines(
    session: AsyncSession,
    user_id: str,
    *,
    days: int = 7,
    now: datetime | None = None,
) -> list[dict[str, str | float]]:
    if days < 0 or days > 365:
        raise ValueError("days must be between 0 and 365")
    now_utc = now or datetime.now(UTC)
    if now_utc.tzinfo is None:
        raise ValueError("now must be timezone-aware")
    user_tz = await _user_timezone(session, user_id)
    start_date = now_utc.astimezone(user_tz).date()
    end_date = start_date + timedelta(days=days)
    stmt = (
        select(Assessment, Course)
        .join(Course, Course.id == Assessment.course_id)
        .where(
            Assessment.user_id == user_id,
            Assessment.assessment_date >= start_date,
            Assessment.assessment_date <= end_date,
            Assessment.deleted_at.is_(None),
            Course.deleted_at.is_(None),
        )
        .order_by(Assessment.assessment_date, Assessment.kind)
    )
    rows = (await session.execute(stmt)).all()
    return [
        {
            "assessment_id": assessment.id,
            "course_id": course.id,
            "course_code": course.code,
            "course_title": course.title,
            "kind": assessment.kind,
            "weight": assessment.weight,
            "assessment_date": assessment.assessment_date.isoformat(),
        }
        for assessment, course in rows
    ]


def calculate_grade_from_rows(
    course_id: str,
    assessments: list[Assessment],
    *,
    target_grades: tuple[float, ...] = _DEFAULT_TARGETS,
) -> GradeSummary:
    # A weight of None means "not known yet". Such an assessment is recorded
    # and reminded about, but it cannot contribute to a weighted average.
    scored = [
        item
        for item in assessments
        if item.earned is not None
        and item.max_score is not None
        and item.max_score > 0
        and item.weight is not None
    ]
    weight_assessed = sum(
        (Decimal(str(item.weight)) for item in scored),
        start=Decimal("0"),
    )
    if weight_assessed > Decimal("100"):
        raise ValueError("Scored assessment weights exceed 100%")

    grade_points = sum(
        (
            Decimal(str(item.earned)) / Decimal(str(item.max_score)) * Decimal(str(item.weight))
            for item in scored
            if item.earned is not None and item.max_score is not None
        ),
        start=Decimal("0"),
    )
    weight_remaining = Decimal("100") - weight_assessed
    current = grade_points / weight_assessed * Decimal("100") if weight_assessed > 0 else None

    targets: list[GradeTarget] = []
    for raw_target in target_grades:
        target = Decimal(str(raw_target))
        if target < 0 or target > 100:
            raise ValueError("Target grades must be between 0 and 100")
        if weight_remaining == 0:
            possible = grade_points >= target
            required: Decimal | None = None
        else:
            required = (target - grade_points) / weight_remaining * Decimal("100")
            required = max(required, Decimal("0"))
            possible = required <= 100
        targets.append(
            GradeTarget(
                target_grade=float(target),
                required_score_on_remaining=(
                    round(float(required), 2) if required is not None else None
                ),
                possible=possible,
            )
        )

    return GradeSummary(
        course_id=course_id,
        current_weighted_average=round(float(current), 2) if current is not None else None,
        weight_assessed=round(float(weight_assessed), 2),
        weight_remaining=round(float(weight_remaining), 2),
        grade_points_earned=round(float(grade_points), 2),
        targets=targets,
    )


async def calculate_grade(
    session: AsyncSession,
    user_id: str,
    course_id: str,
    *,
    target_grades: tuple[float, ...] = _DEFAULT_TARGETS,
) -> GradeSummary:
    course = await session.get(Course, course_id)
    if course is None or course.user_id != user_id:
        raise LookupError("Course not found")
    assessments = list(
        (
            await session.execute(
                select(Assessment).where(
                    Assessment.user_id == user_id, Assessment.course_id == course_id
                )
            )
        )
        .scalars()
        .all()
    )
    return calculate_grade_from_rows(course_id, assessments, target_grades=target_grades)
