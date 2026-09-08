"""Academic tools exposed to the Jarvis reasoning loop."""

from datetime import date as date_type
from typing import Any

from sqlalchemy import select

from app.academics.service import (
    calculate_grade,
    class_schedule,
    next_class,
    today_classes,
    upcoming_deadlines,
)
from app.models import Assessment, Course, Topic
from app.permissions.policy import Risk
from app.tools.registry import ToolContext, jarvis_tool


async def _owned_course(course_id: str, ctx: ToolContext) -> Course | None:
    course = await ctx.session.get(Course, course_id)
    if course is None or course.user_id != ctx.user_id or course.deleted_at is not None:
        return None
    return course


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
