"""Self-knowledge endpoints.

Reads are open to the user. The two writes are deliberately not: capabilities
are synced from the registry by an operator action, and deployments are recorded
by whatever performed the deploy. Neither is something the assistant may do to
itself.
"""

from __future__ import annotations

from typing import Annotated, Any

from fastapi import APIRouter, Depends
from pydantic import BaseModel
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.config import Settings, get_settings
from app.db import get_session
from app.models import Deployment
from app.self_knowledge.service import self_state, sync_capabilities

router = APIRouter(prefix="/self", tags=["self"])

UserId = Annotated[str, Depends(get_current_user_id)]
Db = Annotated[AsyncSession, Depends(get_session)]
Config = Annotated[Settings, Depends(get_settings)]


class DeploymentIn(BaseModel):
    git_sha: str
    app_version: str = ""
    artifact_digest: str | None = None
    health: str = "unknown"
    rollback_target: str | None = None
    notes: str | None = None


@router.get("/state")
async def state(user_id: UserId, session: Db, settings: Config) -> dict[str, Any]:
    """What Jarvis is right now. Counted from rows, never from the model."""
    return await self_state(session, app_version=settings.app_version)


@router.post("/capabilities/sync")
async def sync(user_id: UserId, session: Db) -> dict[str, int]:
    """Re-derive the capability list from the live tool registry."""
    result = await sync_capabilities(session)
    await session.commit()
    return result


@router.post("/deployments", status_code=201)
async def record_deployment(payload: DeploymentIn, user_id: UserId, session: Db) -> dict[str, str]:
    """Record a release, and the SHA to go back to if it misbehaves."""
    row = Deployment(
        git_sha=payload.git_sha,
        app_version=payload.app_version,
        artifact_digest=payload.artifact_digest,
        health=payload.health,
        rollback_target=payload.rollback_target,
        notes=payload.notes,
    )
    session.add(row)
    await session.commit()
    return {"id": row.id, "git_sha": row.git_sha}
