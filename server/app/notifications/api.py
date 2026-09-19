"""Reminders over HTTP: the window the phone fires from, and the write path.

The device polls the window, stores the result, and fires from its own store
(ADR 0005) — nothing here is on the firing path. The writes exist because,
until the ambient pivot, nothing but the model could create a reminder, and a
capture bar that has to wait on a model is not a capture bar.
"""

from __future__ import annotations

from datetime import datetime

from fastapi import APIRouter, Depends, HTTPException, Query, Response, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.models import Reminder
from app.notifications.service import (
    cancel_reminder,
    create_reminder,
    get_reminder,
    parse_fire_at,
    update_reminder,
)
from app.notifications.window import MAX_HORIZON_DAYS, build_window

router = APIRouter(prefix="/reminders", tags=["reminders"])


class ReminderOut(BaseModel):
    id: str
    text: str
    rrule: str | None = None
    tz: str
    dtstart: datetime
    next_fire_at: datetime | None = None
    active: bool
    client_event_id: str | None = None


class ReminderCreate(BaseModel):
    text: str = Field(min_length=1, max_length=2000)
    # ISO 8601; naive is read in ``tz``.
    fire_at: str
    rrule: str | None = Field(default=None, max_length=500)
    tz: str = "Africa/Nairobi"
    # Client-generated; a retry with the same id is the same reminder (N6).
    event_id: str | None = Field(
        default=None, min_length=8, max_length=80, pattern=r"^[A-Za-z0-9_-]+$"
    )


class ReminderUpdate(BaseModel):
    text: str | None = Field(default=None, min_length=1, max_length=2000)
    fire_at: str | None = None
    rrule: str | None = Field(default=None, max_length=500)
    active: bool | None = None


def _out(r: Reminder) -> ReminderOut:
    return ReminderOut(
        id=r.id,
        text=r.text,
        rrule=r.rrule,
        tz=r.tz,
        dtstart=r.dtstart,
        next_fire_at=r.next_fire_at,
        active=r.active,
        client_event_id=r.client_event_id,
    )


def _fire_at(value: str, tz: str) -> datetime:
    try:
        return parse_fire_at(value, tz)
    except (ValueError, KeyError) as exc:
        raise HTTPException(
            status.HTTP_422_UNPROCESSABLE_ENTITY, f"fire_at is not an ISO 8601 datetime: {exc}"
        ) from exc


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


@router.get("", response_model=list[ReminderOut])
async def list_reminders(
    include_inactive: bool = False,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> list[ReminderOut]:
    stmt = select(Reminder).where(Reminder.user_id == user_id)
    if not include_inactive:
        stmt = stmt.where(Reminder.active.is_(True))
    stmt = stmt.order_by(Reminder.next_fire_at.asc().nulls_last(), Reminder.created_at.desc())
    rows = (await session.execute(stmt)).scalars().all()
    return [_out(r) for r in rows[:500]]


@router.post("", response_model=ReminderOut)
async def create(
    body: ReminderCreate,
    response: Response,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> ReminderOut:
    text = body.text.strip()
    if not text:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_ENTITY, "text is empty")
    reminder, created = await create_reminder(
        session,
        user_id,
        text=text,
        fire_at=_fire_at(body.fire_at, body.tz),
        rrule=body.rrule,
        tz=body.tz,
        client_event_id=body.event_id,
    )
    await session.commit()
    response.status_code = status.HTTP_201_CREATED if created else status.HTTP_200_OK
    return _out(reminder)


@router.patch("/{reminder_id}", response_model=ReminderOut)
async def update(
    reminder_id: str,
    body: ReminderUpdate,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> ReminderOut:
    reminder = await get_reminder(session, user_id, reminder_id)
    if reminder is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Reminder not found.")
    text = body.text.strip() if body.text is not None else None
    if text == "":
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_ENTITY, "text is empty")
    await update_reminder(
        session,
        reminder,
        text=text,
        fire_at=_fire_at(body.fire_at, reminder.tz) if body.fire_at is not None else None,
        rrule=body.rrule,
        active=body.active,
    )
    await session.commit()
    return _out(reminder)


@router.delete("/{reminder_id}", response_model=ReminderOut)
async def delete(
    reminder_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> ReminderOut:
    """Cancel. The row stays — its fires are history — but it never fires again."""
    reminder = await get_reminder(session, user_id, reminder_id)
    if reminder is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Reminder not found.")
    await cancel_reminder(session, reminder)
    await session.commit()
    return _out(reminder)
