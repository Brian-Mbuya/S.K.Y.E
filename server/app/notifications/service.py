"""Creating and changing reminders: one path for the phone and for the tools.

Nothing here is on the firing path (ADR 0005). ``next_fire_at`` in UTC is the
source of truth the scheduler scans; a cancelled reminder is inactive with no
next fire, never deleted — its fires are history.
"""

from __future__ import annotations

from datetime import UTC, datetime
from zoneinfo import ZoneInfo

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Reminder


def parse_fire_at(fire_at: str, tz_name: str) -> datetime:
    """An ISO 8601 instant; a naive one is read in ``tz_name``. Returned in UTC."""
    dt = datetime.fromisoformat(fire_at)
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=ZoneInfo(tz_name))
    return dt.astimezone(UTC)


async def create_reminder(
    session: AsyncSession,
    user_id: str,
    *,
    text: str,
    fire_at: datetime,
    rrule: str | None = None,
    tz: str = "Africa/Nairobi",
    client_event_id: str | None = None,
) -> tuple[Reminder, bool]:
    """The reminder and whether this call created it.

    With a ``client_event_id`` a repeat of the same capture returns the row it
    made the first time — the outbox retries, and a retry must not fire twice.
    """
    if client_event_id:
        existing = (
            await session.execute(
                select(Reminder).where(
                    Reminder.user_id == user_id, Reminder.client_event_id == client_event_id
                )
            )
        ).scalar_one_or_none()
        if existing is not None:
            return existing, False
    fire_utc = fire_at.astimezone(UTC)
    reminder = Reminder(
        user_id=user_id,
        client_event_id=client_event_id,
        text=text,
        rrule=rrule or None,
        tz=tz,
        dtstart=fire_utc,
        next_fire_at=fire_utc,
        active=True,
    )
    session.add(reminder)
    await session.flush()
    return reminder, True


async def get_reminder(session: AsyncSession, user_id: str, reminder_id: str) -> Reminder | None:
    reminder = await session.get(Reminder, reminder_id)
    if reminder is None or reminder.user_id != user_id:
        return None
    return reminder


async def update_reminder(
    session: AsyncSession,
    reminder: Reminder,
    *,
    text: str | None = None,
    fire_at: datetime | None = None,
    rrule: str | None = None,
    active: bool | None = None,
) -> Reminder:
    if text is not None:
        reminder.text = text
    if rrule is not None:
        reminder.rrule = rrule or None
    if fire_at is not None:
        fire_utc = fire_at.astimezone(UTC)
        reminder.dtstart = fire_utc
        reminder.next_fire_at = fire_utc
        reminder.active = True
    if active is not None:
        reminder.active = active
        if not active:
            reminder.next_fire_at = None
        elif reminder.next_fire_at is None:
            reminder.next_fire_at = reminder.dtstart
    await session.flush()
    return reminder


async def cancel_reminder(session: AsyncSession, reminder: Reminder) -> Reminder:
    return await update_reminder(session, reminder, active=False)
