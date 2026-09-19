"""Today reads the stored brief. Nothing here calls a model."""

from __future__ import annotations

from datetime import UTC, datetime
from typing import Annotated, Any
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Depends, HTTPException, status
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.briefing.service import latest_brief
from app.db import get_session
from app.memory.recall import user_timezone

router = APIRouter(prefix="/brief", tags=["brief"])

UserId = Annotated[str, Depends(get_current_user_id)]
Db = Annotated[AsyncSession, Depends(get_session)]


@router.get("/today")
async def today(user_id: UserId, session: Db) -> dict[str, Any]:
    """The newest brief, and whether it is today's.

    A stale one is still returned: the night job may not have run yet (the
    Dell was off at five), and yesterday's true sentences beat an empty card.
    ``stale`` lets the screen say so.
    """
    row = await latest_brief(session, user_id)
    if row is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "No brief has been written yet.")
    zone = ZoneInfo(await user_timezone(session, user_id))
    return {
        "date": row.brief_date.isoformat(),
        "text": row.text,
        "model": row.model,
        "error": row.error,
        "generated_at": row.generated_at.isoformat() if row.generated_at else None,
        "stale": row.brief_date != datetime.now(UTC).astimezone(zone).date(),
        "inputs": row.inputs,
    }
