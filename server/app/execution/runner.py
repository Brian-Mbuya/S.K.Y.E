"""The worker side of the durable lane.

One tick: return anything orphaned by a crash to the queue, claim the oldest
runnable job, and continue it from its checkpoint. That is the whole design —
no broker, no second process, no framework (N8). The scheduler that already runs
the reminder tick runs this one too, as a *separate* job, so a stuck command can
never stop a reminder firing (N9).

The worker runs with **no deadline**. That is the entire point of the lane: the
interactive budget exists because a client is waiting, and here nothing is. The
reasoning role is whatever the job recorded, never something cheaper — work does
not get dumber for having taken a while.
"""

from __future__ import annotations

import logging
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.model_config import build_brain
from app.config import Settings
from app.db import SessionLocal
from app.execution import jobs as job_service
from app.execution.jobs import JobState
from app.memory.embeddings import get_embedder
from app.models import CommandJob, Message
from app.notifications.fcm import get_fcm_sender
from app.permissions.policy import TrustContext
from app.tools.registry import ToolContext, openai_tool_specs

logger = logging.getLogger(__name__)


def _messages_for(job: CommandJob) -> list[dict[str, Any]]:
    """The conversation to resume from.

    A job created by escalation always carries one — it is captured at the
    moment the budget ran out, complete with every tool result already
    gathered. The fallback exists so a job created another way still has
    something coherent to run, rather than resuming into nothing.
    """
    checkpoint = job.checkpoint or {}
    stored = checkpoint.get("messages")
    if isinstance(stored, list) and stored:
        return list(stored)
    return [{"role": "user", "content": job.request}]


async def _trust_for(session: AsyncSession, job: CommandJob) -> TrustContext:
    """Rule of Two, re-evaluated at execution time.

    Not carried over from the escalating turn: the conversation may have taken
    on untrusted content since, and a job that was safe an hour ago is not
    automatically safe now.
    """
    tainted = await session.scalar(
        select(Message.id)
        .where(
            Message.conversation_id == job.conversation_id,
            Message.trust_context == "untrusted",
        )
        .limit(1)
    )
    return TrustContext(untrusted=tainted is not None)


async def execute_job(session: AsyncSession, job: CommandJob, settings: Settings) -> str:
    """Run one claimed job to a terminal state (or to waiting-for-approval).

    Returns the state it ended in. Every exit path leaves the row saying
    something actionable: what finished, what is waiting, or which step failed.
    """
    from app.chat import ApprovalPause, run_conversation  # imported late: chat imports jobs

    job_service.record_progress(job, "Working")
    await session.flush()

    brain = await build_brain(session, settings)

    async def report(label: str) -> None:
        """Publish a stage from inside a long tool, durably.

        The commit is the whole reason this exists. ``record_progress`` flushes,
        and a flush is invisible to the request handler answering ``GET /jobs``
        on another connection until this job ends — so without committing, a
        job that runs for two minutes looks queued for two minutes and then
        finished, which is precisely the "is it working or hung?" question the
        progress lines were added to answer.
        """
        job_service.record_progress(job, label[:200])
        await session.commit()

    ctx = ToolContext(
        session=session,
        user_id=job.user_id,
        embedder=get_embedder(settings),
        fcm=get_fcm_sender(settings),
        message_id=job.message_id,
        report_progress=report,
    )
    allowlist = frozenset(
        name.strip() for name in settings.jarvis_restricted_tools.split(",") if name.strip()
    )

    try:
        reply, _model, _changed = await run_conversation(
            _messages_for(job),
            brain=brain,
            ctx=ctx,
            trust_context=await _trust_for(session, job),
            tools=openai_tool_specs(include_diagnostics=settings.diagnostics_enabled),
            restricted_allowlist=allowlist,
            role=job.reasoning_role,
            deadline=None,  # nobody is waiting on a socket; that is the point
            job=job,
        )
    except ApprovalPause as pause:
        await job_service.checkpoint_job(
            session,
            job,
            messages=pause.messages,
            step=pause.step,
            note="paused for approval",
        )
        await job_service.wait_for_approval(
            session, job, pending_action_id=pause.pending_action_id, summary=pause.summary
        )
        return JobState.WAITING_FOR_APPROVAL.value
    except Exception as exc:
        # The checkpoint stands. A failed job that still holds its resume point
        # can be continued; one that cleaned up after itself cannot.
        await session.rollback()
        fresh = await session.get(CommandJob, job.id)
        if fresh is None:
            return JobState.FAILED.value
        await job_service.fail_job(
            session,
            fresh,
            step=f"step {fresh.current_step}",
            reason=f"{type(exc).__name__}: {exc}",
        )
        logger.warning("command job %s failed: %s: %s", job.id, type(exc).__name__, exc)
        return fresh.state

    await job_service.complete_job(session, job, reply)
    await job_service.deliver_result(session, job)
    if job.message_id:
        original = await session.get(Message, job.message_id)
        if original is not None:
            original.status = "complete"
    return JobState.COMPLETED.value


async def run_once(settings: Settings) -> dict[str, Any]:
    """One worker tick. Returns what it did, for the log and for tests."""
    async with SessionLocal() as session:
        reclaimed = await job_service.reclaim_expired(session)
        await session.commit()

        job = await job_service.claim_next(session)
        if job is None:
            return {"reclaimed": reclaimed, "ran": None}
        # The claim is committed before any work starts. If this process dies
        # in the next instruction, the row already says a worker took it and
        # the lease is what gets it back.
        await session.commit()
        job_id = job.id

        state = await execute_job(session, job, settings)
        await session.commit()
        return {"reclaimed": reclaimed, "ran": job_id, "state": state}


async def redeliver(session: AsyncSession, job: CommandJob) -> bool:
    """Try the delivery again, without re-running the work.

    Delivery and completion are tracked apart precisely so this is possible: the
    answer already exists, and re-running the job to get it back to the user
    would repeat every side effect it had on the way.
    """
    if job.state != JobState.COMPLETED.value:
        return False
    return await job_service.deliver_result(session, job)
