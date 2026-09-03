"""The SENSITIVE-action confirmation loop: approve / reject a pending action.

Approving re-evaluates the policy (the trust context may have changed since the
action was parked) before executing, executes at most once, and only ever acts
on the owning user's own actions.
"""

from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Any

from fastapi import APIRouter, Depends, HTTPException
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.config import Settings, get_settings
from app.db import get_session
from app.memory.embeddings import get_embedder
from app.models import PendingAction
from app.permissions.policy import TrustContext
from app.tools.executor import execute_approved
from app.tools.registry import ToolContext

router = APIRouter()


@dataclass
class ApprovalResult:
    status: str  # approved | already_processed | not_found | expired | denied | rejected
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

    pending.status = "approved"
    await session.commit()
    return ApprovalResult("approved", content=result.content)


async def reject_pending(session: AsyncSession, action_id: str, *, user_id: str) -> ApprovalResult:
    pending = await session.get(PendingAction, action_id)
    if pending is None or pending.user_id != user_id:
        return ApprovalResult("not_found")
    if pending.status == "pending":
        pending.status = "rejected"
        await session.commit()
    return ApprovalResult("rejected")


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
