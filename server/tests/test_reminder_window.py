"""The reminder window (ADR 0005).

These tests exist because the device fires from this data with the server
switched off. If the window is wrong, the reminder is wrong, and nobody finds
out until a class has already started.
"""

from datetime import UTC, date, datetime, time, timedelta
from zoneinfo import ZoneInfo

import pytest
import pytest_asyncio
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine

from app.db import Base
from app.models import Assessment, Course, Profile, Reminder, TimetableEvent
from app.notifications.window import (
    CHANNEL_CLASSES,
    CHANNEL_DAILY_BRIEF,
    CHANNEL_DEADLINES,
    CHANNEL_REMINDERS,
    CLASS_LEAD_MINUTES,
    build_window,
)

USER = "brian"
NAIROBI = ZoneInfo("Africa/Nairobi")
# A Monday, 05:00 UTC = 08:00 EAT.
MONDAY = datetime(2026, 9, 7, 5, 0, tzinfo=UTC)


@pytest_asyncio.fixture
async def session() -> AsyncSession:
    engine = create_async_engine("sqlite+aiosqlite:///:memory:")
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    factory = async_sessionmaker(engine, expire_on_commit=False)
    async with factory() as db:
        db.add(Profile(user_id=USER, tz="Africa/Nairobi"))
        await db.commit()
        yield db
    await engine.dispose()


async def _course(session: AsyncSession, code: str = "CS401") -> Course:
    course = Course(user_id=USER, code=code, title="Compiler Design", semester="2026.1")
    session.add(course)
    await session.commit()
    return course


def _by_kind(window: dict, kind: str) -> list[dict]:
    return [event for event in window["events"] if event["kind"] == kind]


# --- classes ---------------------------------------------------------------


async def test_class_reminder_fires_before_the_class_in_the_events_own_zone(
    session: AsyncSession,
) -> None:
    course = await _course(session)
    session.add(
        TimetableEvent(
            user_id=USER,
            course_id=course.id,
            weekday=2,  # Wednesday
            start_time=time(14, 0),
            end_time=time(16, 0),
            venue="LR 3",
            tz="Africa/Nairobi",
        )
    )
    await session.commit()

    window = await build_window(session, USER, days=14, now=MONDAY)
    classes = _by_kind(window, "class_start")

    # Two Wednesdays fall inside a 14-day window.
    assert len(classes) == 2
    first = classes[0]
    assert first["channel"] == CHANNEL_CLASSES
    assert first["exact"] is True
    # 14:00 EAT on Wed 9 Sep, minus the lead, expressed in UTC.
    expected = datetime(2026, 9, 9, 14, 0, tzinfo=NAIROBI) - timedelta(minutes=CLASS_LEAD_MINUTES)
    assert first["fire_at"] == expected.astimezone(UTC).isoformat()
    assert "CS401" in first["title"]
    assert "LR 3" in first["body"]


async def test_a_class_in_another_zone_uses_that_zone(session: AsyncSession) -> None:
    """`timetable_event.tz` is per-event on purpose. A profile in Nairobi and a
    class recorded in London must not silently shift by three hours."""
    course = await _course(session)
    session.add(
        TimetableEvent(
            user_id=USER,
            course_id=course.id,
            weekday=1,
            start_time=time(9, 0),
            end_time=time(10, 0),
            tz="Europe/London",
        )
    )
    await session.commit()

    window = await build_window(session, USER, days=8, now=MONDAY)
    first = _by_kind(window, "class_start")[0]

    expected = datetime(2026, 9, 8, 9, 0, tzinfo=ZoneInfo("Europe/London")) - timedelta(
        minutes=CLASS_LEAD_MINUTES
    )
    assert first["fire_at"] == expected.astimezone(UTC).isoformat()


async def test_a_class_already_past_today_is_not_scheduled(session: AsyncSession) -> None:
    course = await _course(session)
    session.add(
        TimetableEvent(
            user_id=USER,
            course_id=course.id,
            weekday=0,  # today
            start_time=time(7, 0),  # 07:00 EAT — already gone at 08:00 EAT
            end_time=time(9, 0),
            tz="Africa/Nairobi",
        )
    )
    await session.commit()

    window = await build_window(session, USER, days=6, now=MONDAY)

    # Nothing in the past, and next Monday is outside a 6-day horizon.
    assert _by_kind(window, "class_start") == []
    assert all(event["fire_at"] >= MONDAY.isoformat() for event in window["events"])


# --- deadlines -------------------------------------------------------------


async def test_deadline_emits_a_countdown_not_a_single_alert(session: AsyncSession) -> None:
    course = await _course(session)
    session.add(
        Assessment(
            user_id=USER,
            course_id=course.id,
            kind="CAT 1",
            weight=30,
            assessment_date=date(2026, 9, 11),  # four days out
        )
    )
    await session.commit()

    window = await build_window(session, USER, days=14, now=MONDAY)
    deadlines = _by_kind(window, "deadline")

    # The 7-day notice is already in the past; 3, 1 and 0 remain.
    assert len(deadlines) == 3
    assert {event["channel"] for event in deadlines} == {CHANNEL_DEADLINES}
    assert all(event["exact"] is False for event in deadlines)
    bodies = [event["title"] for event in deadlines]
    assert any("3 days" in title for title in bodies)
    assert any("tomorrow" in title for title in bodies)
    assert any("today" in title for title in bodies)


async def test_deadline_weight_is_shown_so_the_nudge_is_proportionate(
    session: AsyncSession,
) -> None:
    course = await _course(session)
    session.add(
        Assessment(
            user_id=USER,
            course_id=course.id,
            kind="Assignment",
            weight=5,
            assessment_date=date(2026, 9, 8),
        )
    )
    await session.commit()

    window = await build_window(session, USER, days=3, now=MONDAY)
    assert "5%" in _by_kind(window, "deadline")[0]["body"]


# --- user reminders --------------------------------------------------------


async def test_recurring_reminder_expands_to_instants(session: AsyncSession) -> None:
    session.add(
        Reminder(
            user_id=USER,
            text="Submit the lab report",
            rrule="FREQ=DAILY",
            tz="Africa/Nairobi",
            dtstart=datetime(2026, 9, 7, 14, 0, tzinfo=UTC),  # 17:00 EAT
            active=True,
        )
    )
    await session.commit()

    window = await build_window(session, USER, days=3, now=MONDAY)
    reminders = _by_kind(window, "reminder")

    assert len(reminders) == 3
    assert reminders[0]["channel"] == CHANNEL_REMINDERS
    assert reminders[0]["exact"] is True
    assert reminders[0]["body"] == "Submit the lab report"
    # Instants, not rules: consecutive fires are exactly a day apart.
    fires = [datetime.fromisoformat(event["fire_at"]) for event in reminders]
    assert fires[1] - fires[0] == timedelta(days=1)


async def test_an_inactive_reminder_is_not_scheduled(session: AsyncSession) -> None:
    session.add(
        Reminder(
            user_id=USER,
            text="Cancelled",
            rrule="FREQ=DAILY",
            tz="Africa/Nairobi",
            dtstart=datetime(2026, 9, 7, 14, 0, tzinfo=UTC),
            active=False,
        )
    )
    await session.commit()

    window = await build_window(session, USER, days=3, now=MONDAY)
    assert _by_kind(window, "reminder") == []


# --- daily brief -----------------------------------------------------------


async def test_daily_brief_is_one_per_local_day(session: AsyncSession) -> None:
    window = await build_window(session, USER, days=5, now=MONDAY)
    briefs = _by_kind(window, "daily_brief")

    assert [event["channel"] for event in briefs] == [CHANNEL_DAILY_BRIEF] * len(briefs)
    # 06:30 EAT has passed on day one (it is 08:00), so the first brief is
    # tomorrow: five days of horizon, five remaining briefs.
    assert len(briefs) == 5
    assert len({event["fire_at"][:10] for event in briefs}) == len(briefs)


# --- window contract -------------------------------------------------------


async def test_regenerating_an_unchanged_window_produces_identical_ids(
    session: AsyncSession,
) -> None:
    """The device cancels and reschedules by id. If ids churn, every sync
    rewrites every alarm — which is how duplicates and gaps appear."""
    course = await _course(session)
    session.add(
        TimetableEvent(
            user_id=USER,
            course_id=course.id,
            weekday=2,
            start_time=time(14, 0),
            end_time=time(16, 0),
            tz="Africa/Nairobi",
        )
    )
    await session.commit()

    first = await build_window(session, USER, days=14, now=MONDAY)
    # A later sync, same day, same data.
    second = await build_window(session, USER, days=14, now=MONDAY + timedelta(minutes=37))

    # Nothing falls inside the 37-minute gap, so the class alarms must match
    # exactly — not merely overlap.
    assert {e["id"] for e in _by_kind(first, "class_start")} == {
        e["id"] for e in _by_kind(second, "class_start")
    }

    alarms_first = {e["id"]: e["alarm_id"] for e in first["events"]}
    alarms_second = {e["id"]: e["alarm_id"] for e in second["events"]}
    common = set(alarms_first) & set(alarms_second)
    assert len(common) >= len(alarms_first) - 1
    assert all(alarms_first[key] == alarms_second[key] for key in common)


async def test_alarm_ids_are_positive_and_unique(session: AsyncSession) -> None:
    """`AlarmManager` request codes are ints. Two events sharing one would mean
    the second silently replaces the first."""
    course = await _course(session)
    session.add_all(
        [
            TimetableEvent(
                user_id=USER,
                course_id=course.id,
                weekday=weekday,
                start_time=time(8 + weekday, 0),
                end_time=time(10 + weekday, 0),
                tz="Africa/Nairobi",
            )
            for weekday in range(5)
        ]
    )
    session.add(
        Assessment(
            user_id=USER,
            course_id=course.id,
            kind="CAT 1",
            weight=30,
            assessment_date=date(2026, 9, 14),
        )
    )
    await session.commit()

    events = (await build_window(session, USER, days=21, now=MONDAY))["events"]
    alarm_ids = [event["alarm_id"] for event in events]

    assert len(events) > 20
    assert len(set(alarm_ids)) == len(alarm_ids)
    assert all(0 < alarm_id <= 0x7FFFFFFF for alarm_id in alarm_ids)


async def test_events_are_sorted_and_inside_the_horizon(session: AsyncSession) -> None:
    course = await _course(session)
    session.add(
        TimetableEvent(
            user_id=USER,
            course_id=course.id,
            weekday=3,
            start_time=time(11, 0),
            end_time=time(13, 0),
            tz="Africa/Nairobi",
        )
    )
    await session.commit()

    window = await build_window(session, USER, days=10, now=MONDAY)
    fires = [datetime.fromisoformat(event["fire_at"]) for event in window["events"]]

    assert fires == sorted(fires)
    assert all(MONDAY <= fire <= MONDAY + timedelta(days=10) for fire in fires)
    assert window["horizon_days"] == 10
    assert window["timezone"] == "Africa/Nairobi"


async def test_another_users_data_never_enters_the_window(session: AsyncSession) -> None:
    intruder = Course(user_id="someone-else", code="XX999", title="Not yours", semester="2026.1")
    session.add(intruder)
    await session.commit()
    session.add(
        TimetableEvent(
            user_id="someone-else",
            course_id=intruder.id,
            weekday=2,
            start_time=time(14, 0),
            end_time=time(16, 0),
            tz="Africa/Nairobi",
        )
    )
    session.add(
        Reminder(
            user_id="someone-else",
            text="Not yours either",
            rrule="FREQ=DAILY",
            tz="Africa/Nairobi",
            dtstart=datetime(2026, 9, 7, 14, 0, tzinfo=UTC),
            active=True,
        )
    )
    await session.commit()

    window = await build_window(session, USER, days=14, now=MONDAY)

    assert _by_kind(window, "class_start") == []
    assert _by_kind(window, "reminder") == []


@pytest.mark.parametrize("days", [0, -1, 61])
async def test_the_horizon_is_bounded(session: AsyncSession, days: int) -> None:
    with pytest.raises(ValueError):
        await build_window(session, USER, days=days, now=MONDAY)


async def test_endpoint_requires_a_token(client) -> None:
    assert client.get("/reminders/window").status_code in (401, 403)
