"""The reminder window: concrete notification instants for the device to cache.

This is the server half of ADR 0005. Recurrence expansion, timezone arithmetic
and copy all happen here; the phone receives a flat list of instants, stores
them in Room, and fires them with `AlarmManager` whether or not this server is
reachable — which it frequently is not.

Two properties matter more than anything else in this module:

* **Deterministic ids.** Re-generating the window for an unchanged semester must
  produce identical `id` and `alarm_id` values, so a sync cancels and reschedules
  nothing. Stale alarms and duplicate alarms are both device-visible bugs.
* **No LLM.** Nothing here calls a model. It is SQL, arithmetic, and strings.
"""

from __future__ import annotations

import hashlib
from dataclasses import dataclass
from datetime import UTC, date, datetime, time, timedelta
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from dateutil.rrule import rrulestr
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Assessment, Course, Profile, Reminder, TimetableEvent

MAX_HORIZON_DAYS = 60

# Channels the device registers. Importance lives on the device; the server only
# says which channel an event belongs to.
CHANNEL_CLASSES = "classes"
CHANNEL_DEADLINES = "deadlines"
CHANNEL_REMINDERS = "reminders"
CHANNEL_DAILY_BRIEF = "daily_brief"

# How long before a class starts the reminder fires. An hour: ten minutes was
# a reminder nobody can act on (Brian, 2026-09-20).
CLASS_LEAD_MINUTES = 60
# Days before an assessment that a countdown fires, and the local time it fires.
DEADLINE_OFFSET_DAYS = (7, 3, 1, 0)
DEADLINE_LOCAL_TIME = time(8, 0)
# When the daily brief fires, local time.
DAILY_BRIEF_LOCAL_TIME = time(6, 30)


@dataclass(frozen=True)
class ReminderEvent:
    """One notification, at one instant. No rules, no recurrence."""

    id: str
    alarm_id: int
    kind: str
    channel: str
    fire_at: datetime
    title: str
    body: str
    exact: bool
    source_type: str
    source_id: str
    deep_link: str
    # The phone's own event id for a reminder it typed: how it swaps its local row for this one
    # (device audit D2: matching by words let two alarms ring for one reminder).
    client_event_id: str | None = None

    def as_dict(self) -> dict[str, object]:
        return {
            "id": self.id,
            "alarm_id": self.alarm_id,
            "kind": self.kind,
            "channel": self.channel,
            "fire_at": self.fire_at.astimezone(UTC).isoformat(),
            "title": self.title,
            "body": self.body,
            "exact": self.exact,
            "source": {"type": self.source_type, "id": self.source_id},
            "deep_link": self.deep_link,
            "client_event_id": self.client_event_id,
        }


def _alarm_id(event_id: str) -> int:
    """A stable positive 31-bit int for `AlarmManager`'s request code.

    Derived from the event id so the same logical reminder always claims the
    same slot: rescheduling replaces rather than duplicates.
    """
    digest = hashlib.sha256(event_id.encode()).digest()
    return int.from_bytes(digest[:4], "big") & 0x7FFFFFFF


def _event(
    *,
    kind: str,
    channel: str,
    fire_at: datetime,
    title: str,
    body: str,
    exact: bool,
    source_type: str,
    source_id: str,
    deep_link: str,
    client_event_id: str | None = None,
) -> ReminderEvent:
    fire_utc = fire_at.astimezone(UTC)
    # Second precision: the id must not change because of a microsecond.
    event_id = f"{kind}:{source_id}:{fire_utc.replace(microsecond=0).isoformat()}"
    return ReminderEvent(
        id=event_id,
        alarm_id=_alarm_id(event_id),
        kind=kind,
        channel=channel,
        fire_at=fire_utc,
        title=title,
        body=body,
        exact=exact,
        source_type=source_type,
        source_id=source_id,
        deep_link=deep_link,
        client_event_id=client_event_id,
    )


def _zone(name: str | None, fallback: ZoneInfo) -> ZoneInfo:
    if not name:
        return fallback
    try:
        return ZoneInfo(name)
    except ZoneInfoNotFoundError:
        return fallback


async def _profile_zone(session: AsyncSession, user_id: str) -> ZoneInfo:
    tz_name = (
        await session.execute(select(Profile.tz).where(Profile.user_id == user_id))
    ).scalar_one_or_none()
    return _zone(tz_name, ZoneInfo("UTC"))


def _local_dates(start_utc: datetime, end_utc: datetime, tz: ZoneInfo) -> list[date]:
    """Every local calendar date the window touches, inclusive."""
    first = start_utc.astimezone(tz).date()
    last = end_utc.astimezone(tz).date()
    return [first + timedelta(days=offset) for offset in range((last - first).days + 1)]


def _at(day: date, at: time, tz: ZoneInfo) -> datetime:
    """A local wall-clock instant. Attaching the zone to a naive datetime is what
    makes this DST-correct — Kenya has no DST, but the arithmetic must be right
    anyway, because the timezone is data and can change."""
    return datetime.combine(day, at, tzinfo=tz)


async def _class_events(
    session: AsyncSession, user_id: str, start: datetime, end: datetime
) -> list[ReminderEvent]:
    rows = (
        await session.execute(
            select(TimetableEvent, Course)
            .join(Course, Course.id == TimetableEvent.course_id)
            .where(
                TimetableEvent.user_id == user_id,
                # A removed class must stop reminding. Soft-deleted rows are
                # still in the table, so every read that feeds the device has
                # to exclude them.
                TimetableEvent.deleted_at.is_(None),
                Course.deleted_at.is_(None),
            )
        )
    ).all()

    events: list[ReminderEvent] = []
    for entry, course in rows:
        tz = _zone(entry.tz, ZoneInfo("UTC"))
        for day in _local_dates(start, end, tz):
            if day.weekday() != entry.weekday:
                continue
            starts_at = _at(day, entry.start_time, tz)
            fire_at = starts_at - timedelta(minutes=CLASS_LEAD_MINUTES)
            if not start <= fire_at <= end:
                continue
            venue = f" · {entry.venue}" if entry.venue else ""
            events.append(
                _event(
                    kind="class_start",
                    channel=CHANNEL_CLASSES,
                    fire_at=fire_at,
                    title=f"{course.code} at {entry.start_time.isoformat(timespec='minutes')}",
                    body=f"In an hour · {course.title}{venue}",
                    exact=True,
                    source_type="timetable_event",
                    source_id=entry.id,
                    deep_link="jarvis://timetable",
                )
            )
    return events


def _deadline_body(days_left: int, course: Course, assessment: Assessment) -> tuple[str, str]:
    if days_left == 0:
        headline = f"{assessment.kind} due today"
    elif days_left == 1:
        headline = f"{assessment.kind} due tomorrow"
    else:
        headline = f"{assessment.kind} due in {days_left} days"
    # Weight is optional: say nothing rather than "worth None%".
    worth = f" · worth {assessment.weight:g}%" if assessment.weight is not None else ""
    return f"{course.code}: {headline}", f"{course.title}{worth}"


async def _deadline_events(
    session: AsyncSession, user_id: str, start: datetime, end: datetime, tz: ZoneInfo
) -> list[ReminderEvent]:
    # Reach back past the window so a deadline further out still emits its
    # earlier countdowns, and forward so today's window covers them.
    horizon = end.astimezone(tz).date() + timedelta(days=max(DEADLINE_OFFSET_DAYS))
    rows = (
        await session.execute(
            select(Assessment, Course)
            .join(Course, Course.id == Assessment.course_id)
            .where(
                Assessment.user_id == user_id,
                Assessment.assessment_date >= start.astimezone(tz).date(),
                Assessment.assessment_date <= horizon,
                Assessment.deleted_at.is_(None),
                Course.deleted_at.is_(None),
            )
            .order_by(Assessment.assessment_date)
        )
    ).all()

    events: list[ReminderEvent] = []
    for assessment, course in rows:
        for days_left in DEADLINE_OFFSET_DAYS:
            fire_day = assessment.assessment_date - timedelta(days=days_left)
            fire_at = _at(fire_day, DEADLINE_LOCAL_TIME, tz)
            if not start <= fire_at <= end:
                continue
            title, body = _deadline_body(days_left, course, assessment)
            events.append(
                _event(
                    kind="deadline",
                    channel=CHANNEL_DEADLINES,
                    fire_at=fire_at,
                    title=title,
                    body=body,
                    exact=False,
                    source_type="assessment",
                    source_id=assessment.id,
                    deep_link=f"jarvis://assessment/{assessment.id}",
                )
            )
    return events


async def _reminder_events(
    session: AsyncSession, user_id: str, start: datetime, end: datetime, tz: ZoneInfo
) -> list[ReminderEvent]:
    """User-set reminders, expanded from their RRULE into concrete instants."""
    reminders = (
        await session.scalars(
            select(Reminder).where(Reminder.user_id == user_id, Reminder.active.is_(True))
        )
    ).all()

    events: list[ReminderEvent] = []
    for reminder in reminders:
        zone = _zone(reminder.tz, tz)
        dtstart_local = reminder.dtstart.astimezone(zone).replace(tzinfo=None)
        if reminder.rrule:
            rule = rrulestr(reminder.rrule, dtstart=dtstart_local)
            occurrences = rule.between(
                start.astimezone(zone).replace(tzinfo=None),
                end.astimezone(zone).replace(tzinfo=None),
                inc=True,
            )
            fire_times = [naive.replace(tzinfo=zone) for naive in occurrences]
        else:
            fire_times = [dtstart_local.replace(tzinfo=zone)]

        for fire_at in fire_times:
            if not start <= fire_at <= end:
                continue
            events.append(
                _event(
                    kind="reminder",
                    channel=CHANNEL_REMINDERS,
                    fire_at=fire_at,
                    # His own words are the title: "Reminder" told him nothing.
                    title=reminder.text[:80],
                    body=reminder.text if len(reminder.text) > 80 else "Reminder",
                    exact=True,
                    source_type="reminder",
                    source_id=reminder.id,
                    deep_link="jarvis://today",
                    client_event_id=reminder.client_event_id,
                )
            )
    return events


def _daily_brief_events(start: datetime, end: datetime, tz: ZoneInfo) -> list[ReminderEvent]:
    events: list[ReminderEvent] = []
    for day in _local_dates(start, end, tz):
        fire_at = _at(day, DAILY_BRIEF_LOCAL_TIME, tz)
        if not start <= fire_at <= end:
            continue
        events.append(
            _event(
                kind="daily_brief",
                channel=CHANNEL_DAILY_BRIEF,
                fire_at=fire_at,
                title="Today",
                body="Your classes, deadlines and focus for the day.",
                exact=False,
                # The brief is one per local day, so the date is its identity.
                source_type="daily_brief",
                source_id=day.isoformat(),
                deep_link="jarvis://today",
            )
        )
    return events


async def build_window(
    session: AsyncSession,
    user_id: str,
    *,
    days: int = 14,
    now: datetime | None = None,
) -> dict[str, object]:
    """Every reminder instant in the next ``days``, ready for the device to cache.

    The device replaces its whole stored window with this result, so the list is
    the complete truth for the horizon — an event that disappears here must have
    its alarm cancelled on the phone.
    """
    if not 1 <= days <= MAX_HORIZON_DAYS:
        raise ValueError(f"days must be between 1 and {MAX_HORIZON_DAYS}")

    start = (now or datetime.now(UTC)).astimezone(UTC)
    if (now or start).tzinfo is None:
        raise ValueError("now must be timezone-aware")
    end = start + timedelta(days=days)
    tz = await _profile_zone(session, user_id)

    # No daily brief since v5: there is no brief, and a 06:30 "Today" with
    # nothing behind it was a reminder about nothing.
    events = [
        *await _class_events(session, user_id, start, end),
        *await _deadline_events(session, user_id, start, end, tz),
        *await _reminder_events(session, user_id, start, end, tz),
    ]
    # Deduplicate defensively: two sources must never claim one alarm slot.
    unique = {event.id: event for event in events}
    ordered = sorted(unique.values(), key=lambda event: (event.fire_at, event.id))

    return {
        "generated_at": start.isoformat(),
        "horizon_days": days,
        "timezone": str(tz),
        "events": [event.as_dict() for event in ordered],
    }
