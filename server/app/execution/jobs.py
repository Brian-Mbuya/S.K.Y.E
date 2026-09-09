"""The durable job: creating it, claiming it, checkpointing it, finishing it.

Everything here is ordinary Postgres. There is no broker and no second runtime
(N8) — a queue for one user with a handful of concurrent jobs is a table, and
the worker is the scheduler that already runs the reminder tick.

Three rules the rest of the module exists to enforce:

* **The row comes first.** A job is committed before any material work begins,
  because "I've started that" is only true if something durable says so.
* **A checkpoint is the resume point, not a progress bar.** It holds the
  conversation as of the last completed step, so resuming continues rather than
  restarts.
* **A completed side effect is recorded, not remembered.** The unique key on
  ``job_side_effects`` is what makes "never do it twice" survive a crash.
"""

from __future__ import annotations

import logging
from datetime import UTC, datetime, timedelta
from enum import StrEnum
from typing import Any, cast

from sqlalchemy import CursorResult, select, update
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from app import progress as live_progress
from app.models import CommandJob, JobSideEffect, Message

logger = logging.getLogger(__name__)


class JobState(StrEnum):
    QUEUED = "QUEUED"
    PLANNING = "PLANNING"
    RUNNING = "RUNNING"
    WAITING_FOR_APPROVAL = "WAITING_FOR_APPROVAL"
    RETRYING = "RETRYING"
    COMPLETED = "COMPLETED"
    FAILED = "FAILED"
    CANCELLED = "CANCELLED"


#: States a worker may pick up.
RUNNABLE = (JobState.QUEUED, JobState.RETRYING)
#: States nothing will move out of on its own.
TERMINAL = (JobState.COMPLETED, JobState.FAILED, JobState.CANCELLED)

#: How long a worker's claim on a job is good for. A job whose lease has expired
#: is assumed orphaned by a crash and becomes runnable again — this is the only
#: mechanism that recovers work from a process that died mid-step.
LEASE_SECONDS = 300

#: Progress lines are bounded even though they are persisted. A pathological
#: job must not grow one row without limit.
_MAX_PROGRESS = 200


def _now() -> datetime:
    return datetime.now(UTC)


async def create_job(
    session: AsyncSession,
    *,
    user_id: str,
    conversation_id: str,
    request: str,
    lane: str,
    lane_reason: str,
    message_id: str | None = None,
    reasoning_role: str = "default",
    checkpoint: dict[str, Any] | None = None,
    plan: list[Any] | None = None,
    deadline_at: datetime | None = None,
) -> CommandJob:
    """Persist the job. The caller commits before telling the user anything."""
    job = CommandJob(
        user_id=user_id,
        conversation_id=conversation_id,
        message_id=message_id,
        request=request[:20000],
        state=JobState.QUEUED.value,
        lane=lane,
        lane_reason=lane_reason[:255],
        reasoning_role=reasoning_role,
        checkpoint=checkpoint or {},
        plan=plan or [],
        progress=[],
        completed_steps=[],
        deadline_at=deadline_at,
    )
    session.add(job)
    await session.flush()
    record_progress(job, "Queued")
    return job


def record_progress(job: CommandJob, label: str) -> None:
    """Note that a stage has begun.

    Persisted on the job because a job outlives every process that watches it,
    and mirrored into the in-memory board so the phone's existing poll shows it
    live. The board is a convenience; the row is the record.
    """
    entries = list(job.progress or [])
    if entries and entries[-1].get("label") == label:
        return
    if len(entries) >= _MAX_PROGRESS:
        return
    entries.append({"label": label, "at": _now().isoformat()})
    job.progress = entries
    live_progress.publish_label(job.id, label, owner=job.user_id)


async def claim_next(
    session: AsyncSession, *, lease_seconds: int = LEASE_SECONDS
) -> CommandJob | None:
    """Take the oldest runnable job, or return nothing.

    The guard on the UPDATE is what makes this safe without a broker: two
    workers may both read the same row, but only one can move it out of the
    state it was read in. The loser sees zero rows updated and moves on.
    """
    row = (
        await session.execute(
            select(CommandJob)
            .where(CommandJob.state.in_([s.value for s in RUNNABLE]))
            .order_by(CommandJob.created_at)
            .limit(1)
        )
    ).scalar_one_or_none()
    if row is None:
        return None

    observed = row.state
    now = _now()
    # Cast because `AsyncSession.execute` is typed as returning a generic
    # Result; an UPDATE always yields a CursorResult, and `rowcount` is the
    # whole point of the call.
    statement = (
        update(CommandJob)
        .where(CommandJob.id == row.id, CommandJob.state == observed)
        .values(
            state=JobState.RUNNING.value,
            attempts=CommandJob.attempts + 1,
            started_at=row.started_at or now,
            lease_expires_at=now + timedelta(seconds=lease_seconds),
        )
        .execution_options(synchronize_session=False)
    )
    claimed = cast("CursorResult[Any]", await session.execute(statement))
    if claimed.rowcount != 1:  # someone else took it
        return None
    await session.refresh(row)
    return row


async def renew_lease(
    session: AsyncSession, job: CommandJob, *, lease_seconds: int = LEASE_SECONDS
) -> None:
    job.lease_expires_at = _now() + timedelta(seconds=lease_seconds)
    await session.flush()


async def reclaim_expired(session: AsyncSession, *, lease_seconds: int = LEASE_SECONDS) -> int:
    """Return jobs orphaned by a crash to the queue.

    This is what "survives a restart" actually means. A worker that dies mid-step
    leaves its job in RUNNING for ever otherwise, and a job nobody will ever pick
    up again is indistinguishable from one that silently failed.

    A job that has already used its attempts is failed rather than looped: an
    orphan that keeps being reclaimed is a crash loop wearing a queue's clothes.
    """
    now = _now()
    stale = (
        (
            await session.execute(
                select(CommandJob).where(
                    CommandJob.state == JobState.RUNNING.value,
                    CommandJob.lease_expires_at.is_not(None),
                    CommandJob.lease_expires_at < now,
                )
            )
        )
        .scalars()
        .all()
    )
    for job in stale:
        if job.attempts >= job.max_attempts:
            job.state = JobState.FAILED.value
            job.failure_step = job.failure_step or "worker"
            job.failure_reason = (
                f"Interrupted {job.attempts} times without completing. "
                "The last completed step is kept, so this can be continued."
            )
            job.finished_at = now
            record_progress(job, "Stopped after repeated interruptions")
        else:
            job.state = JobState.RETRYING.value
            job.lease_expires_at = None
            record_progress(job, "Resuming after an interruption")
    if stale:
        await session.flush()
        logger.info("reclaimed %d orphaned command job(s)", len(stale))
    return len(stale)


async def checkpoint_job(
    session: AsyncSession,
    job: CommandJob,
    *,
    messages: list[Any],
    step: int,
    note: str,
) -> None:
    """Record the resume point after a completed step.

    ``messages`` is the conversation including every tool result so far, so a
    resume re-enters the loop with the work already done in front of it rather
    than doing it again.
    """
    job.checkpoint = {"messages": messages}
    job.current_step = step
    completed = list(job.completed_steps or [])
    completed.append({"step": step, "note": note, "at": _now().isoformat()})
    job.completed_steps = completed
    await session.flush()


async def wait_for_approval(
    session: AsyncSession, job: CommandJob, *, pending_action_id: str, summary: str
) -> None:
    job.state = JobState.WAITING_FOR_APPROVAL.value
    job.pending_action_id = pending_action_id
    job.lease_expires_at = None
    record_progress(job, f"Waiting for your approval: {summary}"[:200])
    await session.flush()


async def resume_after_approval(session: AsyncSession, job: CommandJob) -> None:
    """Put an approved job back in the queue.

    Deliberately not a fresh job. The checkpoint is intact, so the work already
    done stays done — reconstructing the intent from chat history is exactly the
    thing this replaces.
    """
    if job.state != JobState.WAITING_FOR_APPROVAL.value:
        return
    job.state = JobState.QUEUED.value
    job.pending_action_id = None
    record_progress(job, "Approved — continuing")
    await session.flush()


async def complete_job(session: AsyncSession, job: CommandJob, result: str) -> None:
    job.state = JobState.COMPLETED.value
    job.result = result
    job.finished_at = _now()
    job.lease_expires_at = None
    record_progress(job, "Done")
    live_progress.finish(job.id)
    await session.flush()


async def fail_job(session: AsyncSession, job: CommandJob, *, step: str, reason: str) -> None:
    """Stop, and say where.

    The state is kept rather than cleaned up: a failed job that still holds its
    checkpoint can be continued, and "which step failed" is the only part of a
    failure the user can act on.
    """
    if job.attempts < job.max_attempts:
        job.state = JobState.RETRYING.value
        job.lease_expires_at = None
        job.failure_step = step[:255]
        job.failure_reason = reason[:4000]
        record_progress(job, f"Step failed ({step}); retrying")
    else:
        job.state = JobState.FAILED.value
        job.failure_step = step[:255]
        job.failure_reason = reason[:4000]
        job.finished_at = _now()
        job.lease_expires_at = None
        record_progress(job, f"Failed at {step}")
        live_progress.finish(job.id)
    await session.flush()


async def cancel_job(session: AsyncSession, job: CommandJob) -> None:
    if job.state in [s.value for s in TERMINAL]:
        return
    job.state = JobState.CANCELLED.value
    job.finished_at = _now()
    job.lease_expires_at = None
    record_progress(job, "Cancelled")
    live_progress.finish(job.id)
    await session.flush()


async def deliver_result(session: AsyncSession, job: CommandJob) -> bool:
    """Put the answer back where it was asked for.

    Delivery is tracked apart from completion on purpose. Work that finished but
    could not be delivered is not failed work, and re-running it would repeat
    every side effect it already had — so a delivery failure is retried as a
    delivery, never as the job.
    """
    if job.delivered or job.result is None:
        return job.delivered
    job.delivery_attempts += 1
    try:
        session.add(
            Message(
                conversation_id=job.conversation_id,
                role="assistant",
                content=job.result,
                trust_context="trusted",
                status="complete",
            )
        )
        await session.flush()
    except Exception as exc:  # a delivery failure must not lose the result
        job.delivery_error = f"{type(exc).__name__}: {exc}"[:2000]
        logger.warning("job %s result could not be delivered: %s", job.id, exc)
        return False
    job.delivered = True
    job.delivery_error = None
    await session.flush()
    return True


async def remember_effect(
    session: AsyncSession,
    job: CommandJob,
    *,
    idempotency_key: str,
    tool: str,
    step: int,
    status: str,
    result: Any,
) -> None:
    """Write down that a consequential call happened.

    Best-effort on the write, strict on the constraint: if two attempts race,
    the second one's insert loses and the first one's record stands. Either way
    exactly one row describes the call.
    """
    effect = JobSideEffect(
        job_id=job.id,
        idempotency_key=idempotency_key[:128],
        tool=tool[:255],
        step=step,
        status=status,
        result=result
        if isinstance(result, dict | list | str | int | float | bool)
        else str(result),
    )
    session.add(effect)
    try:
        await session.flush()
    except IntegrityError:
        await session.rollback()
        logger.info("side effect %s already recorded for job %s", idempotency_key, job.id)


async def recall_effect(
    session: AsyncSession, job: CommandJob, *, idempotency_key: str
) -> JobSideEffect | None:
    """The recorded outcome of a call, if it already happened."""
    return (
        await session.execute(
            select(JobSideEffect).where(
                JobSideEffect.job_id == job.id,
                JobSideEffect.idempotency_key == idempotency_key[:128],
            )
        )
    ).scalar_one_or_none()


async def get_owned(session: AsyncSession, job_id: str, *, user_id: str) -> CommandJob | None:
    """A job, but only for the person whose job it is."""
    job = await session.get(CommandJob, job_id)
    if job is None or job.user_id != user_id:
        return None
    return job
