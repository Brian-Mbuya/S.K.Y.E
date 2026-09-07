"""Reminder-window endpoint.

The device polls this, stores the result, and fires from its own store. See
ADR 0005 — nothing here is on the firing path.
"""

from fastapi import APIRouter, Depends, HTTPException, Query
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.notifications.window import MAX_HORIZON_DAYS, build_window

router = APIRouter(prefix="/reminders", tags=["reminders"])


@router.get("/window")
async def reminder_window(
    days: int = Query(14, ge=1, le=MAX_HORIZON_DAYS),
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> dict[str, object]:
    try:
        return await build_window(session, user_id, days=days)
    except ValueError as exc:
        raise HTTPException(422, str(exc)) from exc
