"""Reading and steering durable jobs.

Every route is owner-scoped through the same dependency the rest of the app
uses, and a job that belongs to somebody else is *not found* rather than
forbidden — the difference leaks whether the id exists.
"""

from __future__ import annotations

from datetime import datetime

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.execution import jobs as job_service
from app.execution.jobs import JobState
from app.execution.runner import redeliver
from app.models import CommandJob

router = APIRouter(tags=["jobs"])


class JobProgressStep(BaseModel):
    label: str
    at: str | None = None


class JobOut(BaseModel):
    id: str
    state: str
    lane: str
    lane_reason: str
    request: str
    conversation_id: str
    reasoning_role: str
    current_step: int
    attempts: int
    progress: list[JobProgressStep]
    result: str | None
    delivered: bool
    delivery_error: str | None
    failure_step: str | None
    failure_reason: str | None
    pending_action_id: str | None
    created_at: datetime | None
    finished_at: datetime | None


def _out(job: CommandJob) -> JobOut:
    return JobOut(
        id=job.id,
        state=job.state,
        lane=job.lane,
        lane_reason=job.lane_reason,
        request=job.request,
        conversation_id=job.conversation_id,
        reasoning_role=job.reasoning_role,
        current_step=job.current_step,
        attempts=job.attempts,
        progress=[
            JobProgressStep(label=str(entry.get("label", "")), at=entry.get("at"))
            for entry in (job.progress or [])
            if isinstance(entry, dict)
        ],
        result=job.result,
        delivered=job.delivered,
        delivery_error=job.delivery_error,
        failure_step=job.failure_step,
        failure_reason=job.failure_reason,
        pending_action_id=job.pending_action_id,
        created_at=job.created_at,
        finished_at=job.finished_at,
    )


@router.get("/jobs", response_model=list[JobOut])
async def list_jobs(
    active_only: bool = False,
    limit: int = 30,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> list[JobOut]:
    statement = select(CommandJob).where(CommandJob.user_id == user_id)
    if active_only:
        statement = statement.where(
            CommandJob.state.not_in([state.value for state in job_service.TERMINAL])
        )
    statement = statement.order_by(CommandJob.created_at.desc()).limit(min(limit, 100))
    rows = (await session.execute(statement)).scalars().all()
    return [_out(job) for job in rows]


@router.get("/jobs/{job_id}", response_model=JobOut)
async def get_job(
    job_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> JobOut:
    """One job, including the progress that survived every restart since."""
    job = await job_service.get_owned(session, job_id, user_id=user_id)
    if job is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Job not found.")
    return _out(job)


@router.post("/jobs/{job_id}/redeliver", response_model=JobOut)
async def redeliver_job(
    job_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> JobOut:
    """Post a finished job's answer into its conversation again.

    Only the delivery is retried. The work is not re-run, because it already
    happened and doing it twice would repeat everything it did the first time.
    """
    job = await job_service.get_owned(session, job_id, user_id=user_id)
    if job is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Job not found.")
    if job.state != JobState.COMPLETED.value:
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail=f"Job is {job.state}; there is no result to deliver yet.",
        )
    await redeliver(session, job)
    await session.commit()
    return _out(job)


@router.post("/jobs/{job_id}/cancel", response_model=JobOut)
async def cancel(
    job_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> JobOut:
    """Stop a job. Anything it already did stays done — and stays recorded."""
    job = await job_service.get_owned(session, job_id, user_id=user_id)
    if job is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Job not found.")
    await job_service.cancel_job(session, job)
    await session.commit()
    return _out(job)
