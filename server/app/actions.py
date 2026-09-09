"""The SENSITIVE-action confirmation loop: approve / reject a pending action.

Approving re-evaluates the policy (the trust context may have changed since the
action was parked) before executing, executes at most once, and only ever acts
on the owning user's own actions.
"""

from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Any

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.config import Settings, get_settings
from app.db import get_session
from app.execution.jobs import JobState, resume_after_approval
from app.memory.embeddings import get_embedder
from app.models import CommandJob, PendingAction
from app.permissions.policy import TrustContext
from app.tools.executor import execute_approved
from app.tools.registry import ToolContext

router = APIRouter()


class PendingActionOut(BaseModel):
    id: str
    tool: str
    summary: str
    status: str
    created_at: datetime
    expires_at: datetime | None = None


@dataclass
class ApprovalResult:
    status: str  # approved | failed | already_processed | not_found | expired | denied | rejected
    content: Any = None


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


def _allowlist(settings: Settings) -> frozenset[str]:
    return frozenset(n.strip() for n in settings.jarvis_restricted_tools.split(",") if n.strip())


async def approve_pending(
    session: AsyncSession,
    action_id: str,
    *,
    user_id: str,
    settings: Settings,
    now: datetime | None = None,
) -> ApprovalResult:
    now = now or datetime.now(UTC)
    pending = await session.get(PendingAction, action_id)
    if pending is None or pending.user_id != user_id:
        return ApprovalResult("not_found")
    if pending.status != "pending":
        return ApprovalResult("already_processed", content=pending.status)
    if pending.expires_at is not None and _as_utc(pending.expires_at) < now:
        pending.status = "expired"
        await session.commit()
        return ApprovalResult("expired")

    ctx = ToolContext(session=session, user_id=user_id, embedder=get_embedder(settings))
    result = await execute_approved(
        pending.tool,
        pending.args,
        trust_context=TrustContext(untrusted=False),
        ctx=ctx,
        restricted_allowlist=_allowlist(settings),
    )
    if result.status == "denied":
        pending.status = "denied"
        await session.commit()
        return ApprovalResult("denied")
    if not result.ok:
        pending.status = "failed"
        await session.commit()
        return ApprovalResult("failed", content=result.content)

    pending.status = "approved"
    await _resume_waiting_job(session, action_id, result.content)
    await session.commit()
    return ApprovalResult("approved", content=result.content)


async def _resume_waiting_job(session: AsyncSession, action_id: str, outcome: Any) -> None:
    """Put a durable job that was waiting on this action back in the queue.

    The same job, from the same checkpoint. Everything it had already done stays
    done — the alternative, reconstructing what the user wanted from the chat
    history after an approval, is precisely the thing the job row exists to
    replace.

    The approved action has *already run* here, so its outcome is handed to the
    resumed job as a fact rather than as work still to do.
    """
    job = (
        await session.execute(
            select(CommandJob).where(
                CommandJob.pending_action_id == action_id,
                CommandJob.state == JobState.WAITING_FOR_APPROVAL.value,
            )
        )
    ).scalar_one_or_none()
    if job is None:
        return
    checkpoint = dict(job.checkpoint or {})
    messages = list(checkpoint.get("messages") or [])
    messages.append(
        {
            "role": "user",
            "content": (
                "The action you asked me to approve has been approved and carried out. "
                f"Its result: {outcome!r}. Do not run it again — continue from here."
            ),
        }
    )
    checkpoint["messages"] = messages
    job.checkpoint = checkpoint
    await resume_after_approval(session, job)


async def reject_pending(session: AsyncSession, action_id: str, *, user_id: str) -> ApprovalResult:
    pending = await session.get(PendingAction, action_id)
    if pending is None or pending.user_id != user_id:
        return ApprovalResult("not_found")
    if pending.status == "pending":
        pending.status = "rejected"
        await session.commit()
    return ApprovalResult("rejected")


@router.get("/actions/pending", response_model=list[PendingActionOut])
async def list_pending(
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> list[PendingActionOut]:
    rows = (
        (
            await session.execute(
                select(PendingAction)
                .where(PendingAction.user_id == user_id, PendingAction.status == "pending")
                .order_by(PendingAction.created_at.desc())
                .limit(50)
            )
        )
        .scalars()
        .all()
    )
    return [
        PendingActionOut(
            id=p.id,
            tool=p.tool,
            summary=p.summary,
            status=p.status,
            created_at=p.created_at,
            expires_at=p.expires_at,
        )
        for p in rows
    ]


@router.post("/actions/{action_id}/approve")
async def approve(
    action_id: str,
    user_id: str = Depends(get_current_user_id),
    settings: Settings = Depends(get_settings),
    session: AsyncSession = Depends(get_session),
) -> dict[str, Any]:
    result = await approve_pending(session, action_id, user_id=user_id, settings=settings)
    if result.status == "not_found":
        raise HTTPException(status_code=404, detail="Action not found")
    if result.status == "expired":
        raise HTTPException(status_code=410, detail="Action expired")
    if result.status == "denied":
        raise HTTPException(status_code=403, detail="Policy denied the action at approval time")
    if result.status == "failed":
        raise HTTPException(status_code=502, detail=f"Action failed: {result.content}")
    return {"status": result.status, "result": result.content}


@router.post("/actions/{action_id}/reject")
async def reject(
    action_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> dict[str, Any]:
    result = await reject_pending(session, action_id, user_id=user_id)
    if result.status == "not_found":
        raise HTTPException(status_code=404, detail="Action not found")
    return {"status": result.status}
