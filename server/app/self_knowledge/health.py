"""Whether Jarvis is working, and what has recently failed.

Two questions the assistant could not answer about itself. "Are you healthy?"
was answerable only by curling ``/readyz`` from a laptop, and "what has been
going wrong?" was not answerable at all — the rows existed, nothing read them.

The readiness checks live here rather than in ``main.py`` so the endpoint and
the tool cannot drift apart. A health answer that disagrees with the health
endpoint is worse than no health answer.
"""

from __future__ import annotations

from datetime import UTC, datetime, timedelta
from typing import Any

from sqlalchemy import func, select, text
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.model_check import verify_model_ids
from app.brain.model_config import load_models
from app.config import Settings
from app.models import CommandJob, Message, ToolExecution

#: Never return more than this many failures, however bad a day it was.
_MAX_ERRORS = 25

#: Statuses that mean the tool did not do what was asked. "denied" is excluded
#: deliberately: the policy engine refusing a RESTRICTED tool is the system
#: working, not failing, and listing it as an error would teach the user to
#: distrust the thing protecting them.
_FAILED_TOOL_STATUSES = ("error", "unknown_tool", "rejected")


async def readiness(session: AsyncSession, settings: Settings) -> dict[str, Any]:
    """Every dependency, reported independently so a failure names itself.

    Only the database is fatal. A model or embedding problem degrades Jarvis to
    deterministic answers — timetable, deadlines, the plan — which is still a
    useful assistant, so it is reported as ``degraded`` rather than as down.
    """
    checks: dict[str, dict[str, Any]] = {}

    try:
        await session.execute(text("SELECT 1"))
        checks["database"] = {"ok": True}
    except Exception as exc:
        checks["database"] = {"ok": False, "detail": f"{type(exc).__name__}: {exc}"}

    models = {}
    try:
        models = await load_models(session, settings)
        checks["model_config"] = {"ok": True, "roles": sorted(models)}
    except Exception as exc:
        checks["model_config"] = {"ok": False, "detail": str(exc)}

    ok, detail = await verify_model_ids(models, settings.gemini_api_key)
    checks["model_ids"] = {"ok": ok, "detail": detail}

    # The hash embedder is a development fixture. Serving retrieval on
    # pseudo-embeddings produces confident nonsense, so say so out loud.
    embedder_ok = settings.embedding_provider != "hash"
    checks["embeddings"] = {
        "ok": embedder_ok,
        "detail": (
            "hash stub — retrieval results are not semantically meaningful"
            if not embedder_ok
            else settings.embedding_provider
        ),
    }

    if not checks["database"]["ok"]:
        state = "unready"
    elif all(check["ok"] for check in checks.values()):
        state = "ready"
    else:
        state = "degraded"

    return {"status": state, "version": settings.app_version, "checks": checks}


async def recent_errors(session: AsyncSession, user_id: str, *, hours: int = 24) -> dict[str, Any]:
    """What has failed lately, from the rows that already record it.

    Three sources, because a failure can land in three places and a user asking
    "what went wrong?" does not know which: a tool that errored, a durable job
    that gave up, and a chat turn that never produced a reply.

    Deliberately excludes *denied* tool calls. A refused RESTRICTED tool is the
    permission system working; filing it under "errors" would train the user to
    read their own safety net as a malfunction.
    """
    since = datetime.now(UTC) - timedelta(hours=max(1, hours))

    tools = (
        await session.execute(
            select(
                ToolExecution.tool,
                ToolExecution.status,
                ToolExecution.created_at,
            )
            .where(
                ToolExecution.user_id == user_id,
                ToolExecution.status.in_(_FAILED_TOOL_STATUSES),
                ToolExecution.created_at >= since,
            )
            .order_by(ToolExecution.created_at.desc())
            .limit(_MAX_ERRORS)
        )
    ).all()

    jobs = (
        await session.execute(
            select(
                CommandJob.id,
                CommandJob.request,
                CommandJob.failure_step,
                CommandJob.failure_reason,
                CommandJob.finished_at,
            )
            .where(
                CommandJob.user_id == user_id,
                CommandJob.state == "FAILED",
                CommandJob.created_at >= since,
            )
            .order_by(CommandJob.created_at.desc())
            .limit(_MAX_ERRORS)
        )
    ).all()

    turns = (
        await session.execute(
            select(Message.id, Message.error, Message.created_at)
            .where(
                Message.status == "failed",
                Message.error.is_not(None),
                Message.created_at >= since,
            )
            .order_by(Message.created_at.desc())
            .limit(_MAX_ERRORS)
        )
    ).all()

    total = len(tools) + len(jobs) + len(turns)
    return {
        "window_hours": hours,
        "total": total,
        # Said explicitly, because "no errors" and "nothing recorded" look the
        # same in an empty list and mean very different things.
        "note": (
            "No failures recorded in this window."
            if total == 0
            else f"{total} failure(s) recorded in the last {hours}h."
        ),
        "failed_tools": [
            {"tool": tool, "status": status, "at": at.isoformat() if at else None}
            for tool, status, at in tools
        ],
        "failed_jobs": [
            {
                "id": job_id,
                "request": (request or "")[:120],
                "step": step,
                "reason": (reason or "")[:200],
                "at": at.isoformat() if at else None,
            }
            for job_id, request, step, reason, at in jobs
        ],
        "failed_turns": [
            {"message_id": mid, "error": (err or "")[:200], "at": at.isoformat() if at else None}
            for mid, err, at in turns
        ],
    }


async def error_rate(session: AsyncSession, user_id: str, *, hours: int = 24) -> dict[str, Any]:
    """Failed tool calls as a share of all of them, so "a lot" has a denominator."""
    since = datetime.now(UTC) - timedelta(hours=max(1, hours))
    total = (
        await session.execute(
            select(func.count(ToolExecution.id)).where(
                ToolExecution.user_id == user_id, ToolExecution.created_at >= since
            )
        )
    ).scalar_one()
    failed = (
        await session.execute(
            select(func.count(ToolExecution.id)).where(
                ToolExecution.user_id == user_id,
                ToolExecution.created_at >= since,
                ToolExecution.status.in_(_FAILED_TOOL_STATUSES),
            )
        )
    ).scalar_one()
    return {
        "window_hours": hours,
        "tool_calls": int(total),
        "failed": int(failed),
        "failure_rate": round(failed / total, 3) if total else 0.0,
    }
