"""Self-knowledge endpoints.

Reads are open to the user. The two writes are deliberately not: capabilities
are synced from the registry by an operator action, and deployments are recorded
by whatever performed the deploy. Neither is something the assistant may do to
itself.
"""

from __future__ import annotations

import json
from datetime import UTC, datetime
from typing import Annotated, Any

from fastapi import APIRouter, Body, Depends, HTTPException, Request
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.config import Settings, get_settings
from app.db import get_session
from app.models import Deployment, Preference
from app.self_knowledge.availability import Observation, current, probe, record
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
async def state(request: Request, user_id: UserId, session: Db, settings: Config) -> dict[str, Any]:
    """What Jarvis is right now. Counted from rows, never from the model.

    ``served_routes`` is what the phone checks itself against (v5): the tool
    registry describes what a model could call, and nothing calls a model on
    the phone's behalf any more, so the routes are the honest answer to "is
    this Dell running a build the app can use?".
    """
    report = await self_state(session, app_version=settings.app_version)
    # Read off the OpenAPI document rather than ``app.routes``: FastAPI keeps
    # included routers as lazy wrappers whose shape changes between versions,
    # and the schema is the one enumeration of mounted paths that does not.
    report["served_routes"] = sorted(request.app.openapi().get("paths", {}))
    return report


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


class StateReport(BaseModel):
    """A capability state observed by the phone.

    The device is the only thing that can see a revoked Android permission, so
    it reports; the server records. A report for a capability that does not
    exist is ignored rather than creating one by the back door.
    """

    name: str
    status: str
    reason: str = ""


@router.post("/capabilities/probe")
async def probe_capabilities(user_id: UserId, session: Db, settings: Config) -> dict[str, Any]:
    """Observe what the server can see about its own capabilities, and record it."""
    observations = await probe(session, settings)
    written = await record(session, observations, observed_by="server")
    await session.commit()
    return {
        "observed": written,
        "states": [{"name": o.name, "status": o.status, "reason": o.reason} for o in observations],
    }


@router.post("/capabilities/state")
async def report_state(payload: list[StateReport], user_id: UserId, session: Db) -> dict[str, int]:
    """Record capability states observed on the device (permissions, connectivity)."""
    written = await record(
        session,
        [Observation(name=r.name, status=r.status, reason=r.reason) for r in payload],
        observed_by="device",
    )
    await session.commit()
    return {"recorded": written}


@router.get("/capabilities")
async def capabilities(user_id: UserId, session: Db) -> dict[str, Any]:
    """Registered capabilities and their last observed runtime state."""
    states = await current(session)
    return {
        "states": {
            name: {
                "status": state.status,
                "reason": state.reason,
                "observed_by": state.observed_by,
                "observed_at": state.observed_at.isoformat(),
            }
            for name, state in states.items()
        }
    }


# --- the phone's mind, for whoever is being Jarvis's brain (2026-09-23) -------------

PHONE_STATE_KEY = "phone.brain"
PHONE_STATE_MAX_BYTES = 512 * 1024


@router.put("/phone")
async def put_phone_state(
    user_id: UserId,
    session: Db,
    snapshot: Annotated[dict[str, Any], Body()],
) -> dict[str, Any]:
    """The phone's latest brain snapshot: what it believes, and why.

    The phone decides on its own now; the Dell only ever saw its readings, so
    when a card was wrong ("bedtime was 198 min ago" at 09:06) nobody off the
    phone could see the context that produced it. The phone now sends that
    context — place, classes, plan, interventions, money, watch — once an hour
    and on open. One row, replaced; nothing here decides anything.
    """
    raw = json.dumps(snapshot, default=str)
    if len(raw.encode("utf-8")) > PHONE_STATE_MAX_BYTES:
        raise HTTPException(status_code=413, detail="snapshot too large")
    value = {"received_at": datetime.now(UTC).isoformat(), "snapshot": snapshot}
    row = (
        await session.execute(
            select(Preference).where(
                Preference.user_id == user_id, Preference.key == PHONE_STATE_KEY
            )
        )
    ).scalar_one_or_none()
    if row is None:
        session.add(Preference(user_id=user_id, key=PHONE_STATE_KEY, value=value))
    else:
        row.value = value
    await session.commit()
    return {"stored": True, "bytes": len(raw)}


@router.get("/phone")
async def get_phone_state(user_id: UserId, session: Db) -> dict[str, Any]:
    """The last snapshot the phone sent, with when it arrived. Empty if none yet."""
    row = (
        await session.execute(
            select(Preference).where(
                Preference.user_id == user_id, Preference.key == PHONE_STATE_KEY
            )
        )
    ).scalar_one_or_none()
    return dict(row.value) if row is not None and isinstance(row.value, dict) else {}
