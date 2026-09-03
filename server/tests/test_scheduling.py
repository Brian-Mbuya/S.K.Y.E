"""Scheduling: recurrence math (incl. DST), idempotent firing, reconcile."""

from datetime import UTC, datetime, timedelta
from zoneinfo import ZoneInfo

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Device, Reminder, ReminderFire
from app.notifications.fcm import SendResult
from app.scheduling.service import compute_next_fire, fire_reminder, run_due


class _FakeFCM:
    def __init__(self) -> None:
        self.sent: list[tuple[str, str]] = []

    async def send(self, token: str, *, title: str, body: str, data: dict[str, str]) -> SendResult:
        self.sent.append((token, body))
        return SendResult(ok=True)


class _UnregisteredFCM:
    async def send(self, token: str, *, title: str, body: str, data: dict[str, str]) -> SendResult:
        return SendResult(ok=False, unregistered=True)


def _utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


# --- recurrence math (pure) ----------------------------------------------------


def test_compute_next_fire_daily() -> None:
    start = datetime(2026, 1, 1, 6, 0, tzinfo=UTC)
    assert compute_next_fire("FREQ=DAILY", "UTC", start, start) == datetime(
        2026, 1, 2, 6, 0, tzinfo=UTC
    )


def test_compute_next_fire_one_off_is_none() -> None:
    start = datetime(2026, 1, 1, 6, 0, tzinfo=UTC)
    assert compute_next_fire(None, "UTC", start, start) is None


def test_compute_next_fire_survives_dst_spring_forward() -> None:
    tz = "America/New_York"
    # 6am daily, anchored the day before US spring-forward (2026-03-08).
    dtstart = datetime(2026, 3, 7, 6, 0, tzinfo=ZoneInfo(tz)).astimezone(UTC)
    # Ask for the next fire after the 03-07 06:00 occurrence.
    nxt = compute_next_fire("FREQ=DAILY", tz, dtstart, datetime(2026, 3, 7, 12, 0, tzinfo=UTC))
    assert nxt is not None
    local = nxt.astimezone(ZoneInfo(tz))
    assert (local.year, local.month, local.day, local.hour) == (2026, 3, 8, 6)  # still 6am local
    assert nxt == datetime(2026, 3, 8, 10, 0, tzinfo=UTC)  # 11:00 UTC (EST) -> 10:00 UTC (EDT)


# --- firing (DB) ---------------------------------------------------------------


async def test_fire_reminder_is_idempotent(db_session: AsyncSession) -> None:
    now = datetime(2026, 1, 1, 6, 0, tzinfo=UTC)
    reminder = Reminder(user_id="brian", text="Stand up", tz="UTC", dtstart=now, next_fire_at=now)
    db_session.add(reminder)
    db_session.add(Device(user_id="brian", fcm_token="tok-idem", active=True))
    await db_session.flush()

    fcm = _FakeFCM()
    first = await fire_reminder(db_session, fcm, reminder, now)
    second = await fire_reminder(db_session, fcm, reminder, now)

    assert first is True
    assert second is False  # double-fire is a no-op
    fires = (await db_session.execute(select(ReminderFire))).scalars().all()
    assert len(fires) == 1
    assert len(fcm.sent) == 1  # only fired (and notified) once


async def test_run_due_fires_and_advances_recurring(db_session: AsyncSession) -> None:
    now = datetime(2026, 1, 1, 6, 0, tzinfo=UTC)
    reminder = Reminder(
        user_id="brian", text="daily", rrule="FREQ=DAILY", tz="UTC", dtstart=now, next_fire_at=now
    )
    db_session.add(reminder)
    await db_session.flush()

    fired = await run_due(db_session, _FakeFCM(), now=now)
    assert fired == 1
    await db_session.refresh(reminder)
    assert reminder.active is True
    assert _utc(reminder.next_fire_at) == datetime(2026, 1, 2, 6, 0, tzinfo=UTC)


async def test_run_due_one_off_deactivates(db_session: AsyncSession) -> None:
    now = datetime(2026, 1, 1, 6, 0, tzinfo=UTC)
    reminder = Reminder(user_id="brian", text="once", tz="UTC", dtstart=now, next_fire_at=now)
    db_session.add(reminder)
    await db_session.flush()

    fired = await run_due(db_session, _FakeFCM(), now=now)
    assert fired == 1
    await db_session.refresh(reminder)
    assert reminder.active is False
    assert reminder.next_fire_at is None


async def test_reconcile_fires_recent_skips_stale(db_session: AsyncSession) -> None:
    now = datetime(2026, 1, 1, 12, 0, tzinfo=UTC)
    recent = Reminder(
        user_id="brian",
        text="recent",
        tz="UTC",
        dtstart=now - timedelta(minutes=5),
        next_fire_at=now - timedelta(minutes=5),
    )
    stale = Reminder(
        user_id="brian",
        text="stale",
        tz="UTC",
        dtstart=now - timedelta(hours=3),
        next_fire_at=now - timedelta(hours=3),
    )
    db_session.add_all([recent, stale])
    await db_session.flush()

    fired = await run_due(db_session, _FakeFCM(), now=now, reconcile=True, missed_window_minutes=30)
    assert fired == 1  # only the recent one
    fires = (await db_session.execute(select(ReminderFire))).scalars().all()
    assert len(fires) == 1
    assert fires[0].reminder_id == recent.id


async def test_unregistered_token_deactivates_device(db_session: AsyncSession) -> None:
    now = datetime(2026, 1, 1, 6, 0, tzinfo=UTC)
    reminder = Reminder(user_id="brian", text="x", tz="UTC", dtstart=now, next_fire_at=now)
    device = Device(user_id="brian", fcm_token="dead-token", active=True)
    db_session.add_all([reminder, device])
    await db_session.flush()

    await run_due(db_session, _UnregisteredFCM(), now=now)
    await db_session.refresh(device)
    assert device.active is False
