"""Planner tools for chat.

The LLM asks the planner what the plan is; it does not do the planning. Reading
a plan is READ, adding work and recording what happened are WRITE and reversible
through the ordinary task and session records.
"""

from __future__ import annotations

from datetime import date as date_cls
from typing import Any

from app.models import StudyTask
from app.permissions.policy import Risk
from app.planner.service import generate_plan, get_plan, record_session, reviews_due
from app.tools.registry import ToolContext, jarvis_tool


def _render(plan_items: list[Any]) -> list[dict[str, Any]]:
    return [
        {
            "id": item.id,
            "title": item.title,
            "kind": item.kind,
            "start": item.start_at.isoformat(),
            "minutes": item.minutes,
            "status": item.status,
            "why": item.reasons,
        }
        for item in plan_items
    ]


@jarvis_tool(risk=Risk.READ)
async def get_study_plan(ctx: ToolContext, day: str = "") -> dict[str, Any]:
    """What the planner scheduled for a day, and why each block is there.

    Use this for "what should I study today", "what's my plan", "why is that
    first". The reasons come from the planner's own arithmetic — report them as
    given rather than inventing a rationale. day is YYYY-MM-DD; omit for today.
    If there are no items, the plan has not been built yet — say so and offer to
    build it rather than describing a plan that does not exist.
    """
    target = date_cls.fromisoformat(day.strip()) if day.strip() else None
    plan = await get_plan(ctx.session, ctx.user_id, day=target)
    return {
        "date": plan.plan_date.isoformat(),
        "generated_at": plan.generated_at.isoformat() if plan.generated_at else None,
        "free_minutes": plan.free_minutes,
        "scheduled_minutes": plan.scheduled_minutes,
        "reviews_due": await reviews_due(ctx.session, ctx.user_id),
        "items": _render(plan.items),
    }


# Scores every candidate against the whole semester and re-places the day.
# Idempotent by construction — a rebuild replaces the plan rather than adding to
# it — so a resumed job may safely run it again.
@jarvis_tool(risk=Risk.WRITE, expected_seconds=3.0, retry_safe=True)
async def build_study_plan(ctx: ToolContext, day: str = "") -> dict[str, Any]:
    """Build or rebuild the plan for a day. Blocks the user pinned are kept.

    Returns what was scheduled and what did not fit. Anything in "unscheduled"
    genuinely had no room — report that honestly instead of implying it was
    planned.
    """
    target = date_cls.fromisoformat(day.strip()) if day.strip() else None
    plan = await generate_plan(ctx.session, ctx.user_id, day=target)
    return {
        "date": plan.plan_date.isoformat(),
        "free_minutes": plan.free_minutes,
        "scheduled_minutes": plan.scheduled_minutes,
        "items": _render(plan.items),
        "unscheduled": plan.unscheduled,
    }


@jarvis_tool(risk=Risk.WRITE)
async def add_study_task(
    ctx: ToolContext,
    title: str,
    estimated_minutes: int = 60,
    kind: str = "revision",
    course_id: str = "",
    topic_id: str = "",
) -> dict[str, str]:
    """Add a piece of study work for the planner to schedule.

    kind is one of revision, assignment, practice, reading, project. This does
    not schedule anything by itself — call build_study_plan afterwards.
    """
    minutes = max(1, int(estimated_minutes))
    task = StudyTask(
        user_id=ctx.user_id,
        title=title,
        kind=kind,
        estimated_minutes=minutes,
        remaining_minutes=minutes,
        course_id=course_id or None,
        topic_id=topic_id or None,
    )
    ctx.session.add(task)
    await ctx.session.flush()
    return {"id": task.id, "title": task.title, "minutes": str(minutes)}


@jarvis_tool(risk=Risk.WRITE)
async def record_study_session(
    ctx: ToolContext,
    plan_item_id: str,
    outcome: str = "completed",
    actual_minutes: int = 0,
    difficulty: int = 0,
) -> dict[str, Any]:
    """Record what happened in a planned block: completed, partial, or skipped.

    A skip is ordinary data — record it plainly and do not editorialise about
    it. difficulty is 1 (easy) to 5 (hard); pass 0 to leave it unrated.
    """
    if outcome not in ("completed", "partial", "skipped"):
        return {"error": "outcome must be completed, partial or skipped"}
    record = await record_session(
        ctx.session,
        ctx.user_id,
        plan_item_id=plan_item_id,
        outcome=outcome,
        actual_minutes=max(0, int(actual_minutes)),
        difficulty=int(difficulty) if 1 <= int(difficulty) <= 5 else None,
    )
    if record is None:
        return {"error": "no such plan item"}
    return {
        "outcome": record.outcome,
        "planned_minutes": record.planned_minutes,
        "actual_minutes": record.actual_minutes,
    }
