"""Academic tools exposed to the Jarvis reasoning loop."""

from datetime import date as date_type
from typing import Any

from sqlalchemy import select

from app.academics import setup_service as svc
from app.academics.papers import papers_analysed, papers_read, topic_signals
from app.academics.service import (
    calculate_grade,
    class_schedule,
    next_class,
    today_classes,
    upcoming_deadlines,
)
from app.models import Assessment, Course, Topic
from app.permissions.policy import Risk
from app.retrieval.scope import CorpusScope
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


@jarvis_tool(risk=Risk.READ)
async def get_papers_read(course: str, ctx: ToolContext) -> dict[str, Any]:
    """What has been read from a unit's past papers, and what still needs a human.

    ``course`` is the unit as the user says it — "COSC 473", or its title.
    Papers are read automatically when uploaded: every question and subpart
    with its marks, and the sections and their attempt rules. Use this for
    "have you read my COSC 473 papers", "what did you find in that paper",
    "is there anything I need to check". Per paper it reports the rows read,
    how many a human should look at (a part without a printed mark, or a
    question whose parts did not add up to its total), and how many a human
    has confirmed.

    Only confirmed rows feed the topic weighting and the planner, so a paper
    with rows but nothing verified has been read, not yet trusted — say which.
    A paper with no rows was uploaded but could not be read; say that too.
    """
    try:
        unit = await svc.resolve_course(ctx.session, ctx.user_id, course)
    except svc.Ambiguous as exc:
        return {"error": str(exc), "candidates": exc.candidates}
    except svc.AcademicError as exc:
        return {"error": str(exc)}
    papers = await papers_read(ctx.session, ctx.user_id, unit.id, scope=CorpusScope.PRODUCTION)
    return {
        "course_id": unit.id,
        "papers": [
            {
                "document_id": paper.document_id,
                "filename": paper.filename,
                "year": paper.year,
                "rows": paper.rows,
                "needs_review": paper.needs_review,
                "verified": paper.verified,
                "marks_read": paper.marks,
                "status": (
                    "not read"
                    if paper.rows == 0
                    else "read, needs checking"
                    if paper.needs_review
                    else "read, not yet confirmed"
                    if paper.verified < paper.rows
                    else "confirmed"
                ),
            }
            for paper in papers
        ],
        "unit": unit.code,
        "papers_uploaded": len(papers),
        "papers_read": sum(1 for paper in papers if paper.rows),
        "rows_to_check": sum(paper.needs_review for paper in papers),
    }


@jarvis_tool(risk=Risk.READ)
async def get_topic_weighting(course_id: str, ctx: ToolContext) -> dict[str, Any]:
    """What the past papers say each topic is worth, ranked by marks.

    Use this for "what comes up most", "what's worth the most marks", "what
    should I prioritise for the exam". This is evidence about the *papers*.

    It is NOT the same question as "what am I weak on" — that is
    `get_weak_topics`, which is about your attempts. Never present one as the
    other: a topic can carry heavy marks and be a strength, or be rare and be a
    weakness, and conflating them produces confident bad advice.

    Weighted by marks rather than by how often a topic appears, and then by
    whether a candidate could avoid the question at all — five optional
    twenty-mark questions of which three are attempted means any one is worth
    0.6 of its printed value in expectation.

    Reads only rows a human has verified. If papers_analysed is 0 the honest
    answer is that there is no evidence yet, NOT that the topics are unimportant.
    Always say how many papers the claim rests on.
    """
    course = await _owned_course(course_id, ctx)
    if course is None:
        return {"error": "Unit not found."}

    signals = await topic_signals(ctx.session, ctx.user_id, course_id, scope=CorpusScope.PRODUCTION)
    papers = await papers_analysed(
        ctx.session, ctx.user_id, course_id, scope=CorpusScope.PRODUCTION
    )
    if not signals:
        return {
            "course_id": course_id,
            "unit": course.code,
            "papers_analysed": papers,
            "topics": [],
            "note": (
                "No verified past-paper questions for this unit yet, so there is "
                "no evidence about what carries marks. This is missing evidence, "
                "not evidence that the topics are unimportant."
            ),
        }

    total = sum(signal.attemptable_weight for signal in signals) or 1.0
    ranked = sorted(signals, key=lambda s: s.attemptable_weight, reverse=True)
    return {
        "course_id": course_id,
        "unit": course.code,
        "papers_analysed": papers,
        "topics": [
            {
                "topic_id": signal.topic_id,
                "topic": signal.topic,
                "share_of_marks": round(signal.attemptable_weight / total, 3),
                "expected_marks_per_paper": round(signal.per_paper, 1),
                "printed_marks": round(signal.printed_weight, 1),
                "questions": signal.question_count,
                "compulsory_questions": signal.compulsory_questions,
                "papers_seen": signal.papers_seen,
                "latest_year": signal.latest_year,
            }
            for signal in ranked
        ],
        "note": (
            f"Based on {papers} verified paper(s). Marks are what a candidate can "
            "expect to face, not what is printed, so optional questions are "
            "discounted."
        ),
    }
