"""His days queued for the P4, and what it made of them (Brief v2, milestone 1, 2026-10-14).

``POST /learning/digests`` stores a finished day the phone queued through its outbox, idempotent on
``digest_id`` (``digest:YYYY-MM-DD``): a resend of the same day is the same row; a changed day is
stored again and read again, replacing what was made of it. It never calls a model: the Dell may
be minutes from being switched off; it moves the backlog run up to two minutes away instead.
``GET /learning/reflections?since=`` gives the phone what the backlog job
(``reflect.run_backlog``) has read since its last fetch, for it to keep.
"""

from __future__ import annotations

import re
from datetime import date, datetime
from typing import Annotated, Any

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.learning.reflect import Digest
from app.models import DayDigest
from app.scheduling.scheduler import nudge_reflection

router = APIRouter(prefix="/learning", tags=["learning"])

_ID = re.compile(r"^digest:(\d{4}-\d{2}-\d{2})$")


class DigestIn(BaseModel):
    digest_id: str = Field(max_length=40)
    digest: Digest


@router.post("/digests")
async def put_digest(
    body: DigestIn,
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> dict[str, Any]:
    """Keep one day for the P4. Idempotent; a changed day is read again."""
    m = _ID.match(body.digest_id)
    if m is None:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_ENTITY, "digest_id is digest:YYYY-MM-DD")
    payload = body.digest.model_dump()
    row = (
        await session.execute(
            select(DayDigest).where(
                DayDigest.user_id == user_id, DayDigest.digest_id == body.digest_id
            )
        )
    ).scalar_one_or_none()
    if row is None:
        session.add(
            DayDigest(
                user_id=user_id,
                digest_id=body.digest_id,
                day=date.fromisoformat(m.group(1)),
                payload=payload,
            )
        )
        await session.commit()
        nudge_reflection()
        return {"stored": True, "changed": True}
    if row.payload == payload:
        return {"stored": True, "changed": False}
    row.payload = payload
    row.processed_at = None
    row.attempts = 0
    row.error = None
    await session.commit()
    nudge_reflection()
    return {"stored": True, "changed": True}


@router.get("/reflections")
async def reflections(
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
    since: datetime | None = None,
    limit: int = 60,
) -> list[dict[str, Any]]:
    """The days read since ``since`` (all kept ones without it), oldest read first."""
    stmt = select(DayDigest).where(
        DayDigest.user_id == user_id, DayDigest.processed_at.is_not(None)
    )
    if since is not None:
        stmt = stmt.where(DayDigest.processed_at > since)
    rows = (
        (
            await session.execute(
                stmt.order_by(DayDigest.processed_at, DayDigest.day).limit(max(1, min(limit, 200)))
            )
        )
        .scalars()
        .all()
    )
    out = []
    for r in rows:
        result = r.result or {}
        assert r.processed_at is not None
        out.append(
            {
                "digest_id": r.digest_id,
                "day": r.day.isoformat(),
                "summary": str(result.get("summary") or ""),
                "proposals": list(result.get("proposals") or []),
                "processed_at": r.processed_at.isoformat(),
                "model": r.model or "",
            }
        )
    return out
