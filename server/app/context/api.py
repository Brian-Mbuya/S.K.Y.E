"""Context endpoints.

The batch ingest is the only write path from the phone, and it is idempotent on
``event_id`` (N6) because the device drains an outbox over a link that drops.
"""

from __future__ import annotations

from typing import Annotated, Any

from fastapi import APIRouter, Depends, Header, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.context.policy import SOURCES
from app.context.service import (
    current_context,
    ingest,
    purge_expired,
    revoke,
    set_consent,
)
from app.db import get_session
from app.models import SensorConsent

router = APIRouter(prefix="/context", tags=["context"])

UserId = Annotated[str, Depends(get_current_user_id)]
Db = Annotated[AsyncSession, Depends(get_session)]


class EventIn(BaseModel):
    event_id: str
    source: str
    type: str = "observation"
    occurred_at: str
    privacy_class: str = "behavioural"
    features: dict[str, Any] = Field(default_factory=dict)
    package: str | None = None
    schema_version: int = 1


class BatchIn(BaseModel):
    device_id: str = "phone"
    schema_version: int = 1
    events: list[EventIn] = Field(default_factory=list)


class ConsentIn(BaseModel):
    source: str
    enabled: bool
    purpose: str = ""
    server_retention_days: int = 90
    on_device_retention_hours: int = 24
    package_allowlist: list[str] = Field(default_factory=list)


@router.post("/events:batch")
async def ingest_batch(
    payload: BatchIn,
    user_id: UserId,
    session: Db,
    idempotency_key: Annotated[str | None, Header(alias="Idempotency-Key")] = None,
) -> dict[str, Any]:
    """Accept a batch of normalised observations. Duplicates are a no-op.

    The duplicate check reads before it writes, so two drains of the same
    outbox arriving together (the phone's worker and its screen both flush on
    a reconnect) can both miss each other and collide on the unique key. That
    was a 500 — and a 500 stops the phone's queue. The loser now rolls back
    and reads again, and the second read sees the winner's rows as the
    duplicates they are.
    """
    events = [e.model_dump() for e in payload.events]
    for attempt in range(2):
        try:
            result = await ingest(session, user_id, device_id=payload.device_id, events=events)
            await session.commit()
            return result.as_dict()
        except IntegrityError:
            await session.rollback()
            if attempt:
                raise
    raise AssertionError("unreachable")  # pragma: no cover


@router.get("/now")
async def now(user_id: UserId, session: Db) -> dict[str, Any]:
    """The current situation, rebuilt from events. `known: false` means nothing is known."""
    return await current_context(session, user_id)


@router.get("/consent")
async def list_consent(user_id: UserId, session: Db) -> dict[str, Any]:
    """What Jarvis is allowed to observe. A source absent here is not permitted."""
    rows = (
        (await session.execute(select(SensorConsent).where(SensorConsent.user_id == user_id)))
        .scalars()
        .all()
    )
    granted = {
        row.source: {
            "enabled": row.enabled,
            "purpose": row.purpose,
            "upload_mode": row.upload_mode,
            "server_retention_days": row.server_retention_days,
            "on_device_retention_hours": row.on_device_retention_hours,
            "packages": list(row.package_allowlist or []),
            "revoked_at": row.revoked_at.isoformat() if row.revoked_at else None,
        }
        for row in rows
    }
    return {
        "sources": list(SOURCES),
        "granted": granted,
        # Named explicitly so the screen can say it: there is no mode that
        # uploads raw content.
        "upload_modes": ["features_only", "none"],
    }


@router.put("/consent", status_code=status.HTTP_200_OK)
async def put_consent(payload: ConsentIn, user_id: UserId, session: Db) -> dict[str, Any]:
    row = await set_consent(
        session,
        user_id,
        source=payload.source,
        enabled=payload.enabled,
        purpose=payload.purpose,
        server_retention_days=payload.server_retention_days,
        on_device_retention_hours=payload.on_device_retention_hours,
        package_allowlist=payload.package_allowlist,
    )
    await session.commit()
    return {"source": row.source, "enabled": row.enabled, "upload_mode": row.upload_mode}


@router.delete("/consent/{source}")
async def delete_consent(source: str, user_id: UserId, session: Db) -> dict[str, Any]:
    """Revoke a source and destroy what was derived from it. The count is the proof."""
    result = await revoke(session, user_id, source=source)
    await session.commit()
    return {
        "source": result.source,
        "events_purged": result.events_purged,
        "snapshots_rebuilt": result.snapshots_rebuilt,
    }


@router.post("/purge")
async def purge(user_id: UserId, session: Db) -> dict[str, int]:
    """Delete events past the retention in force when they were written."""
    removed = await purge_expired(session, user_id)
    await session.commit()
    return {"purged": removed}
