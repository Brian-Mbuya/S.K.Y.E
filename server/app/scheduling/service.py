"""Reminder scheduling logic. No LLM anywhere in this module.

The ``reminders`` table is the source of truth. This scans active reminders,
fires anything due (idempotently, guarded by the reminder_fires unique
constraint), and advances ``next_fire_at`` from the RRULE in the user's timezone
so DST is handled correctly.
"""

from __future__ import annotations

import logging
from datetime import UTC, datetime, timedelta
from zoneinfo import ZoneInfo

from dateutil.rrule import rrulestr
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Device, Reminder, ReminderFire
from app.notifications.fcm import FCMSender

logger = logging.getLogger(__name__)


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


def _to_local_naive(dt_utc: datetime, tz: ZoneInfo) -> datetime:
    return _as_utc(dt_utc).astimezone(tz).replace(tzinfo=None)


def compute_next_fire(
    rrule: str | None, tz_name: str, dtstart_utc: datetime, after_utc: datetime
) -> datetime | None:
    """Next UTC fire strictly after ``after_utc``, or None (one-off / exhausted)."""
    if not rrule:
        return None
    tz = ZoneInfo(tz_name)
    rule = rrulestr(rrule, dtstart=_to_local_naive(dtstart_utc, tz))
    nxt_local = rule.after(_to_local_naive(after_utc, tz), inc=False)
    if nxt_local is None:
        return None
    # Attaching the tz to the naive local time resolves DST correctly.
    fire_utc: datetime = nxt_local.replace(tzinfo=tz).astimezone(UTC)
    return fire_utc


async def _notify(session: AsyncSession, fcm: FCMSender, reminder: Reminder) -> None:
    devices = (
        (
            await session.execute(
                select(Device).where(Device.user_id == reminder.user_id, Device.active.is_(True))
            )
        )
        .scalars()
        .all()
    )
    for device in devices:
        result = await fcm.send(
            device.fcm_token,
            title="Reminder",
            body=reminder.text,
            data={"reminder_id": reminder.id, "type": "reminder"},
        )
        if result.unregistered:
            device.active = False
            logger.info("deactivated unregistered device %s", device.id)


async def fire_reminder(
    session: AsyncSession, fcm: FCMSender, reminder: Reminder, occurrence: datetime
) -> bool:
    """Fire one occurrence. Idempotent: a repeat for the same occurrence is a no-op."""
    already = await session.scalar(
        select(ReminderFire.id).where(
            ReminderFire.reminder_id == reminder.id,
            ReminderFire.occurrence_utc == occurrence,
        )
    )
    if already is not None:
        return False
    session.add(ReminderFire(reminder_id=reminder.id, occurrence_utc=occurrence))
    await session.flush()
    await _notify(session, fcm, reminder)
    return True


async def run_due(
    session: AsyncSession,
    fcm: FCMSender,
    *,
    now: datetime | None = None,
    reconcile: bool = False,
    missed_window_minutes: int = 30,
) -> int:
    """Fire every due reminder and advance it. Returns the number fired now.

    On ``reconcile`` (startup), occurrences older than the missed-fire window are
    skipped (advanced without firing) rather than firing late.
    """
    now = now or datetime.now(UTC)
    window = timedelta(minutes=missed_window_minutes)
    candidates = (
        (
            await session.execute(
                select(Reminder).where(
                    Reminder.active.is_(True), Reminder.next_fire_at.is_not(None)
                )
            )
        )
        .scalars()
        .all()
    )

    fired = 0
    for reminder in candidates:
        assert reminder.next_fire_at is not None
        occurrence = reminder.next_fire_at
        occ_utc = _as_utc(occurrence)
        if occ_utc > now:
            continue

        stale = (now - occ_utc) > window
        if reconcile and stale:
            logger.info("skipping stale reminder %s due at %s", reminder.id, occ_utc.isoformat())
        elif await fire_reminder(session, fcm, reminder, occurrence):
            fired += 1

        nxt = compute_next_fire(reminder.rrule, reminder.tz, reminder.dtstart, occ_utc)
        reminder.next_fire_at = nxt
        if nxt is None:
            reminder.active = False

    await session.commit()
    return fired
