"""Battery rules (ambient pivot 3a): the first signal that needs no place and no plan.

Every candidate here is arithmetic over gauges the phone publishes on the
`device` source. No model, no GPU, and — the property these defend — nothing
is said about a battery that is charging or that has not been reported.
"""

from __future__ import annotations

from datetime import UTC, date, datetime, time, timedelta
from zoneinfo import ZoneInfo

from sqlalchemy.ext.asyncio import AsyncSession

from app.learning.candidates import (
    CHARGE_BELOW_PCT,
    DRAIN_BASELINE_READINGS,
    UNPLUG_AFTER_MINUTES,
    propose,
)
from app.learning.gates import ACTIONS
from app.learning.tick import HEADLINES
from app.models import ContextEvent, Course, TimetableEvent

NAIROBI = ZoneInfo("Africa/Nairobi")
DAY = date(2026, 9, 9)  # a Wednesday
NOW = datetime(2026, 9, 9, 16, 0, tzinfo=NAIROBI).astimezone(UTC)
FRESH = {"_fresh": True, "_age_minutes": 1.0}


def _device(**gauges: object) -> dict[str, object]:
    return {**FRESH, **gauges}


async def _class(session: AsyncSession, start: time, end: time, code: str = "COSC 464") -> None:
    course = Course(user_id="brian", code=code, title="Cryptography", semester="2026S1")
    session.add(course)
    await session.flush()
    session.add(
        TimetableEvent(
            user_id="brian",
            course_id=course.id,
            weekday=DAY.weekday(),
            start_time=start,
            end_time=end,
            venue="LT3",
        )
    )
    await session.commit()


async def _drain_history(session: AsyncSession, rates: list[float], *, days_ago: int = 3) -> None:
    for index, rate in enumerate(rates):
        session.add(
            ContextEvent(
                user_id="brian",
                event_id=f"drain-{days_ago}-{index}",
                source="device",
                type="battery",
                occurred_at=NOW - timedelta(days=days_ago, minutes=index * 30),
                features={"battery_pct": 60, "charging": False, "drain_pct_per_hour": rate},
            )
        )
    await session.commit()


def test_the_actions_exist_with_fixed_wording() -> None:
    for action in ("CHARGE_NOW", "UNUSUAL_DRAIN", "UNPLUG"):
        assert action in ACTIONS
        assert HEADLINES[action], "no model writes the copy; the line must already exist"


async def test_no_battery_reading_means_no_battery_opinion(db_session: AsyncSession) -> None:
    assert await propose(db_session, "brian", context=_device(charging=False), now=NOW) == []


async def test_low_and_not_charging_asks_for_a_charger(db_session: AsyncSession) -> None:
    out = await propose(
        db_session, "brian", context=_device(battery_pct=12, charging=False), now=NOW
    )
    charge = [c for c in out if c.action == "CHARGE_NOW"]
    assert len(charge) == 1
    assert charge[0].reasons[0] == "12% and not charging"
    assert 0.6 < charge[0].confidence <= 0.98
    # Lower is more urgent.
    lower = await propose(
        db_session, "brian", context=_device(battery_pct=4, charging=False), now=NOW
    )
    assert lower[0].confidence > charge[0].confidence


async def test_charging_is_the_fix_so_nothing_is_said(db_session: AsyncSession) -> None:
    out = await propose(db_session, "brian", context=_device(battery_pct=5, charging=True), now=NOW)
    assert not [c for c in out if c.action == "CHARGE_NOW"]


async def test_the_threshold_is_inclusive_and_stale_context_is_ignored(
    db_session: AsyncSession,
) -> None:
    at = await propose(
        db_session, "brian", context=_device(battery_pct=CHARGE_BELOW_PCT, charging=False), now=NOW
    )
    assert [c.action for c in at] == ["CHARGE_NOW"]
    above = await propose(
        db_session,
        "brian",
        context=_device(battery_pct=CHARGE_BELOW_PCT + 1, charging=False),
        now=NOW,
    )
    assert above == []
    stale = await propose(
        db_session,
        "brian",
        context={"battery_pct": 3, "charging": False, "_fresh": False},
        now=NOW,
    )
    assert stale == [], "a reading from hours ago is not where the battery is now"


async def test_a_class_running_past_the_projected_empty_escalates(
    db_session: AsyncSession,
) -> None:
    # 10 % draining at 5 %/hr: empty at 18:00. A class 17:00-19:00 runs past it.
    await _class(db_session, time(17, 0), time(19, 0))
    out = await propose(
        db_session,
        "brian",
        context=_device(battery_pct=10, charging=False, drain_pct_per_hour=5, place="CAMPUS"),
        now=NOW,
    )
    charge = next(c for c in out if c.action == "CHARGE_NOW")
    assert any("runs until 19:00" in r and "18:00" in r for r in charge.reasons), charge.reasons
    assert "at campus, not the hostel" in charge.reasons
    quiet = await propose(
        db_session,
        "brian",
        context=_device(battery_pct=10, charging=False, drain_pct_per_hour=5, place="HOSTEL"),
        now=NOW,
    )
    hostel = next(c for c in quiet if c.action == "CHARGE_NOW")
    assert not any("hostel" in r for r in hostel.reasons)
    assert hostel.confidence < charge.confidence or hostel.confidence == charge.confidence


async def test_unusual_drain_needs_a_week_to_compare_against(db_session: AsyncSession) -> None:
    fast = _device(battery_pct=50, charging=False, drain_pct_per_hour=14)
    assert not [
        c
        for c in await propose(db_session, "brian", context=fast, now=NOW)
        if c.action == "UNUSUAL_DRAIN"
    ], "no baseline, no opinion"

    await _drain_history(db_session, [5, 6, 7, 6, 5, 6, 7])
    out = await propose(db_session, "brian", context=fast, now=NOW)
    drain = next(c for c in out if c.action == "UNUSUAL_DRAIN")
    assert drain.reasons == ["14%/hr today against your 6%/hr usual"]
    assert 0.6 <= drain.confidence <= 0.9

    usual = _device(battery_pct=50, charging=False, drain_pct_per_hour=9)
    assert not [
        c
        for c in await propose(db_session, "brian", context=usual, now=NOW)
        if c.action == "UNUSUAL_DRAIN"
    ], "9 against 6 is a busy day, not an anomaly"


async def test_todays_readings_do_not_judge_today(db_session: AsyncSession) -> None:
    """A baseline that includes the day being judged judges nothing."""
    await _drain_history(db_session, [14.0] * DRAIN_BASELINE_READINGS, days_ago=0)
    fast = _device(battery_pct=50, charging=False, drain_pct_per_hour=14)
    out = await propose(db_session, "brian", context=fast, now=NOW)
    assert not [c for c in out if c.action == "UNUSUAL_DRAIN"]


async def test_full_and_still_plugged_in_for_an_hour_says_unplug(
    db_session: AsyncSession,
) -> None:
    soon = _device(battery_pct=100, charging=True, plugged_full_minutes=UNPLUG_AFTER_MINUTES - 1)
    assert not [c for c in await propose(db_session, "brian", context=soon, now=NOW)]
    long = _device(battery_pct=100, charging=True, plugged_full_minutes=UNPLUG_AFTER_MINUTES)
    out = await propose(db_session, "brian", context=long, now=NOW)
    assert [c.action for c in out] == ["UNPLUG"]
    assert out[0].reasons == ["at 100% and plugged in for 60 min"]


async def test_a_dying_phone_is_not_silenced_by_a_cooldown(db_session: AsyncSession) -> None:
    """3 % at 24 %/hr, half an hour after a money warning: said anyway.

    This is the case that went unmentioned on 2026-09-20 — the global
    cooldown a FINANCIAL_WARNING had set was applied to a phone with twelve
    minutes left. Urgency is set by the rule, and the gates let it past
    everything except an explicit stop.
    """
    from app.learning.policy import PolicyConfig, decide
    from app.models import Recommendation

    db_session.add(
        Recommendation(
            user_id="brian",
            policy_version="rules-v2",
            decided_at=NOW - timedelta(minutes=30),
            context={},
            candidates=[],
            action="FINANCIAL_WARNING",
            propensity=1.0,
            reasons=["balance under the floor"],
            delivered=True,
        )
    )
    await db_session.flush()
    proposals = await propose(
        db_session,
        "brian",
        context=_device(battery_pct=3, charging=False, drain_pct_per_hour=24.0),
        now=NOW,
    )
    assert [c.action for c in proposals] == ["CHARGE_NOW"]
    assert proposals[0].urgent is True
    assert proposals[0].reasons[0] == "3% and not charging — about 7 min left"

    decision = await decide(
        db_session,
        "brian",
        candidates=proposals,
        context=_device(battery_pct=3, charging=False),
        local_now=NOW.astimezone(NAIROBI).replace(tzinfo=None),
        now=NOW,
        policy=PolicyConfig(holdout_rate=0.0),
    )
    assert decision.action == "CHARGE_NOW"

    # But not again ten minutes later: urgent is not a siren.
    later = NOW + timedelta(minutes=10)
    again = await decide(
        db_session,
        "brian",
        candidates=await propose(
            db_session, "brian", context=_device(battery_pct=2, charging=False), now=later
        ),
        context=_device(battery_pct=2, charging=False),
        local_now=later.astimezone(NAIROBI).replace(tzinfo=None),
        now=later,
        policy=PolicyConfig(holdout_rate=0.0),
    )
    assert again.action == "DO_NOTHING"
    assert again.suppressed_by == "repeat_cooldown"


async def test_an_ordinary_low_battery_still_waits_its_turn(db_session: AsyncSession) -> None:
    """18 % is worth a word, not an interruption of the cooldown."""
    proposals = await propose(
        db_session, "brian", context=_device(battery_pct=18, charging=False), now=NOW
    )
    assert [c.action for c in proposals] == ["CHARGE_NOW"]
    assert proposals[0].urgent is False
