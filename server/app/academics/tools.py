"""Academic tools exposed to the Jarvis reasoning loop."""

from datetime import date as date_type
from datetime import time as time_type
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from sqlalchemy import select

from app.academics.service import (
    calculate_grade,
    class_schedule,
    next_class,
    today_classes,
    upcoming_deadlines,
)
from app.models import Assessment, Course, TimetableEvent, Topic
from app.permissions.policy import Risk
from app.tools.registry import ToolContext, jarvis_tool


async def _owned_course(course_id: str, ctx: ToolContext) -> Course | None:
    course = await ctx.session.get(Course, course_id)
    return course if course is not None and course.user_id == ctx.user_id else None


@jarvis_tool(risk=Risk.READ)
async def get_today_classes(ctx: ToolContext) -> list[dict[str, str | int]]:
    """List today's classes in the user's configured timezone."""
    return await today_classes(ctx.session, ctx.user_id)


@jarvis_tool(risk=Risk.READ)
async def get_next_class(ctx: ToolContext) -> dict[str, str | int] | None:
    """Return the next scheduled class, including its local start time."""
    return await next_class(ctx.session, ctx.user_id)


@jarvis_tool(risk=Risk.READ)
async def get_class_schedule(ctx: ToolContext, course: str = "", day: str = "") -> dict[str, Any]:
    """Look up weekly class times from the timetable. Use this for "when is my X
    lecture" / "what's on Tuesday". Filter by course (code or name, e.g. "COSC 464"
    or "Cryptography") and/or day (a name like "Tuesday" or 0-6 with Monday=0);
    both empty returns the whole weekly timetable. Call this ONCE; if events is
    empty there is no authoritative timetable record — tell the user it isn't in
    their timetable and never invent a time."""
    events = await class_schedule(ctx.session, ctx.user_id, course=course, day=day)
    if not events:
        return {
            "events": [],
            "note": (
                "No matching timetable entry. There is no authoritative record for this "
                "filter — tell the user this class isn't in their stored timetable and do "
                "not guess a time. Do not call this tool again for the same question."
            ),
        }
    return {"events": events}


@jarvis_tool(risk=Risk.READ)
async def get_upcoming_deadlines(ctx: ToolContext, days: int = 7) -> list[dict[str, str | float]]:
    """List assessment deadlines from today through the inclusive day window."""
    return await upcoming_deadlines(ctx.session, ctx.user_id, days=days)


@jarvis_tool(risk=Risk.WRITE)
async def add_course(
    code: str,
    title: str,
    semester: str,
    ctx: ToolContext,
    lecturer: str = "",
    credit_hours: float | None = None,
) -> dict[str, str]:
    """Add a course for a semester. Reuses an existing matching course."""
    normalized_code = " ".join(code.strip().upper().split())
    stmt = select(Course).where(
        Course.user_id == ctx.user_id,
        Course.code == normalized_code,
        Course.semester == semester.strip(),
    )
    existing = (await ctx.session.execute(stmt)).scalar_one_or_none()
    if existing is not None:
        return {"id": existing.id, "code": existing.code, "status": "existing"}
    if credit_hours is not None and credit_hours <= 0:
        return {"error": "credit_hours must be positive"}
    course = Course(
        user_id=ctx.user_id,
        code=normalized_code,
        title=title.strip(),
        semester=semester.strip(),
        lecturer=lecturer.strip() or None,
        credit_hours=credit_hours,
    )
    ctx.session.add(course)
    await ctx.session.flush()
    return {"id": course.id, "code": course.code, "status": "created"}


@jarvis_tool(risk=Risk.WRITE)
async def add_timetable_event(
    course_id: str,
    weekday: int,
    start_time: str,
    end_time: str,
    tz: str,
    ctx: ToolContext,
    venue: str = "",
) -> dict[str, Any]:
    """Add a weekly class meeting. Monday is weekday 0 and Sunday is 6."""
    if await _owned_course(course_id, ctx) is None:
        return {"error": "Course not found."}
    if weekday < 0 or weekday > 6:
        return {"error": "weekday must be between 0 and 6"}
    try:
        start = time_type.fromisoformat(start_time)
        end = time_type.fromisoformat(end_time)
        ZoneInfo(tz)
    except (ValueError, ZoneInfoNotFoundError):
        return {"error": "Invalid time or IANA timezone."}
    if end <= start:
        return {"error": "end_time must be later than start_time"}
    event = TimetableEvent(
        user_id=ctx.user_id,
        course_id=course_id,
        weekday=weekday,
        start_time=start,
        end_time=end,
        venue=venue.strip() or None,
        tz=tz,
    )
    ctx.session.add(event)
    await ctx.session.flush()
    return {"id": event.id, "course_id": course_id, "weekday": weekday}


@jarvis_tool(risk=Risk.WRITE)
async def record_assessment_score(
    course_id: str,
    kind: str,
    weight: float,
    assessment_date: str,
    ctx: ToolContext,
    earned: float | None = None,
    max_score: float | None = None,
) -> dict[str, Any]:
    """Record an assessment or upcoming deadline, optionally with its score."""
    if await _owned_course(course_id, ctx) is None:
        return {"error": "Course not found."}
    if weight <= 0 or weight > 100:
        return {"error": "weight must be greater than 0 and at most 100"}
    if (earned is None) != (max_score is None):
        return {"error": "earned and max_score must be supplied together"}
    if earned is not None and max_score is not None:
        if earned < 0 or max_score <= 0 or earned > max_score:
            return {"error": "Score must satisfy 0 <= earned <= max_score"}
    try:
        due = date_type.fromisoformat(assessment_date)
    except ValueError:
        return {"error": "assessment_date must be ISO 8601 (YYYY-MM-DD)"}
    assessment = Assessment(
        user_id=ctx.user_id,
        course_id=course_id,
        kind=kind.strip(),
        weight=weight,
        assessment_date=due,
        earned=earned,
        max_score=max_score,
    )
    ctx.session.add(assessment)
    await ctx.session.flush()
    return {"id": assessment.id, "course_id": course_id, "kind": assessment.kind}


@jarvis_tool(risk=Risk.READ)
async def list_topics(course_id: str, ctx: ToolContext) -> list[dict[str, str]]:
    """List the topics currently attached to a course."""
    if await _owned_course(course_id, ctx) is None:
        return []
    stmt = (
        select(Topic)
        .where(Topic.user_id == ctx.user_id, Topic.course_id == course_id)
        .order_by(Topic.name)
    )
    topics = (await ctx.session.execute(stmt)).scalars().all()
    return [
        {"id": topic.id, "name": topic.name, "parent_id": topic.parent_id or ""} for topic in topics
    ]


@jarvis_tool(risk=Risk.READ)
async def list_courses(ctx: ToolContext) -> list[dict[str, str]]:
    """List the user's courses with their ids, for resolving a code to a course_id."""
    stmt = (
        select(Course).where(Course.user_id == ctx.user_id).order_by(Course.code, Course.semester)
    )
    courses = (await ctx.session.execute(stmt)).scalars().all()
    return [
        {"id": course.id, "code": course.code, "title": course.title, "semester": course.semester}
        for course in courses
    ]


@jarvis_tool(risk=Risk.READ)
async def grade_calculator(
    course_id: str,
    ctx: ToolContext,
    target_grades: list[float] | None = None,
) -> dict[str, Any]:
    """Calculate the current grade and scores required on remaining work."""
    try:
        summary = await calculate_grade(
            ctx.session,
            ctx.user_id,
            course_id,
            target_grades=tuple(target_grades) if target_grades else (50.0, 60.0, 70.0, 80.0),
        )
    except (LookupError, ValueError) as exc:
        return {"error": str(exc)}
    return summary.model_dump()
