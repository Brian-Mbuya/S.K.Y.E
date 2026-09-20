"""The seam: commitments and signals in, candidate actions out, silence by default.

v5 has two sources of truth — what Brian told Jarvis (the timetable) and what
the phone observed (place, screen, money). What this suite defends is that
every candidate points at a row one of those already wrote, that stale context
produces nothing at all, and that the usual answer is still an empty list. The
battery rules have their own suite (``test_device_care``).
"""

from __future__ import annotations

from datetime import UTC, date, datetime, time, timedelta
from pathlib import Path
from zoneinfo import ZoneInfo

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.learning.candidates import (
    BALANCE_FLOOR_KES,
    SCREEN_BREAK_MINUTES,
    SPEND_BASELINE_MIN_WEEKS,
    evaluate,
    known_sockets,
    propose,
)
from app.learning.gates import DO_NOTHING
from app.learning.policy import PolicyConfig
from app.models import ContextEvent, Course, Recommendation, TimetableEvent

# This suite is about the seam, not the holdout; a strong candidate withheld
# by design would make an assertion about delivery a coin toss.
NO_HOLDOUT = PolicyConfig(holdout_rate=0.0)

NAIROBI = ZoneInfo("Africa/Nairobi")
# Wednesday 2026-09-09, 12:00 in Nairobi — inside waking hours, mid-week.
DAY = date(2026, 9, 9)
NOW = datetime(2026, 9, 9, 12, 0, tzinfo=NAIROBI).astimezone(UTC)

FRESH = {"_fresh": True, "_age_minutes": 2.0}


async def _class_at(session: AsyncSession, at: time, code: str = "COSC 473") -> None:
    course = Course(user_id="brian", code=code, title=code, semester="2026S1")
    session.add(course)
    await session.flush()
    session.add(
        TimetableEvent(
            user_id="brian",
            course_id=course.id,
            weekday=DAY.weekday(),
            start_time=at,
            end_time=time(at.hour + 1, at.minute),
            tz="Africa/Nairobi",
        )
    )
    await session.flush()


def _event(event_id: str, source: str, at: datetime, features: dict[str, object]) -> ContextEvent:
    return ContextEvent(
        user_id="brian",
        event_id=event_id,
        source=source,
        type=source,
        occurred_at=at,
        features=features,
    )


async def _spent(session: AsyncSession, weeks_ago: int, amounts: list[float]) -> None:
    for index, amount in enumerate(amounts):
        session.add(
            _event(
                f"mpesa-{weeks_ago}-{index}",
                "finance",
                NOW - timedelta(weeks=weeks_ago, days=1, hours=index),
                {"amount_kes": amount, "direction": "out", "kind": "send"},
            )
        )
    await session.flush()


# --- the default is nothing -------------------------------------------------------


async def test_an_empty_day_proposes_nothing(db_session: AsyncSession) -> None:
    assert await propose(db_session, "brian", context=FRESH, now=NOW) == []


async def test_stale_context_produces_no_context_derived_candidate(
    db_session: AsyncSession,
) -> None:
    """A six-hour-old "at the hostel" is not evidence about where he is standing."""
    await _class_at(db_session, time(12, 30))
    stale = {"_fresh": False, "_age_minutes": 360.0, "place": "HOSTEL", "screen_on_minutes": 300}

    assert await propose(db_session, "brian", context=stale, now=NOW) == []


async def test_context_with_no_freshness_marker_is_treated_as_stale(
    db_session: AsyncSession,
) -> None:
    await _class_at(db_session, time(12, 30))

    assert await propose(db_session, "brian", context={"place": "HOSTEL"}, now=NOW) == []


# --- leaving for a class ----------------------------------------------------------


async def test_being_elsewhere_before_a_class_proposes_leaving(
    db_session: AsyncSession,
) -> None:
    await _class_at(db_session, time(12, 30))

    proposals = await propose(db_session, "brian", context=FRESH | {"place": "HOSTEL"}, now=NOW)

    assert [c.action for c in proposals] == ["LEAVE_FOR_CLASS"]
    assert "COSC 473 starts in 30 min" in proposals[0].reasons


async def test_already_on_campus_needs_no_departure_nudge(db_session: AsyncSession) -> None:
    await _class_at(db_session, time(12, 30))

    assert await propose(db_session, "brian", context=FRESH | {"place": "CAMPUS"}, now=NOW) == []


async def test_an_unknown_place_is_not_evidence_of_being_away(
    db_session: AsyncSession,
) -> None:
    """UNKNOWN means the phone does not know, which is not "elsewhere"."""
    await _class_at(db_session, time(12, 30))

    assert await propose(db_session, "brian", context=FRESH | {"place": "UNKNOWN"}, now=NOW) == []


async def test_a_class_beyond_the_lead_window_is_not_urgent(db_session: AsyncSession) -> None:
    await _class_at(db_session, time(15, 0))

    assert await propose(db_session, "brian", context=FRESH | {"place": "TOWN"}, now=NOW) == []


# --- the screen (v5 3c) -----------------------------------------------------------


async def test_two_hours_on_the_screen_suggests_a_break(db_session: AsyncSession) -> None:
    context = FRESH | {"screen_on": True, "screen_on_minutes": SCREEN_BREAK_MINUTES + 15}

    proposals = await propose(db_session, "brian", context=context, now=NOW)

    assert [c.action for c in proposals] == ["TAKE_A_BREAK"]
    assert proposals[0].reasons == ["screen on for 2.2 h without a break"]


async def test_a_long_session_that_just_ended_is_not_worth_mentioning(
    db_session: AsyncSession,
) -> None:
    """The screen is off: the break is happening, and saying so would be noise."""
    context = FRESH | {"screen_on": False, "screen_on_minutes": 200}

    assert await propose(db_session, "brian", context=context, now=NOW) == []


async def test_an_ordinary_session_is_nobodys_business(db_session: AsyncSession) -> None:
    context = FRESH | {"screen_on": True, "screen_on_minutes": SCREEN_BREAK_MINUTES - 1}

    assert await propose(db_session, "brian", context=context, now=NOW) == []


# --- money (v5 3d) ----------------------------------------------------------------


async def test_a_balance_under_the_floor_is_worth_a_word(db_session: AsyncSession) -> None:
    db_session.add(
        _event(
            "m1",
            "finance",
            NOW - timedelta(hours=2),
            {
                "amount_kes": 90.0,
                "direction": "out",
                "kind": "send",
                "balance_kes": BALANCE_FLOOR_KES - 50,
            },
        )
    )
    await db_session.flush()

    proposals = await propose(db_session, "brian", context=FRESH, now=NOW)

    assert [c.action for c in proposals] == ["FINANCIAL_WARNING"]
    assert proposals[0].reasons == ["M-Pesa balance is KSh 150, under KSh 200"]


async def test_fuliza_means_the_balance_is_gone_whatever_it_said_before(
    db_session: AsyncSession,
) -> None:
    """The real 2026-09-20 case: KSh 195 at 14:10, then a Fuliza draw at 16:28.

    A Fuliza message carries no balance line. Read naively, the freshest
    balance is still 195; in fact it is zero and KSh 36.97 is owed.
    """
    db_session.add_all(
        [
            _event(
                "m1",
                "finance",
                NOW - timedelta(hours=3),
                {"amount_kes": 30.0, "direction": "out", "kind": "airtime", "balance_kes": 195.4},
            ),
            _event(
                "m2",
                "finance",
                NOW - timedelta(hours=1),
                {
                    "amount_kes": 36.6,
                    "direction": "out",
                    "kind": "fuliza",
                    "fee_kes": 0.37,
                    "fuliza_outstanding_kes": 36.97,
                    "fuliza_due": "2026-10-20",
                },
            ),
        ]
    )
    await db_session.flush()

    proposals = await propose(db_session, "brian", context=FRESH | {"balance_kes": 195.4}, now=NOW)

    assert [c.action for c in proposals] == ["FINANCIAL_WARNING"]
    assert proposals[0].reasons == ["M-Pesa KSh 0 with Fuliza KSh 37 outstanding, due 2026-10-20"]


async def test_spend_is_judged_against_his_own_weeks_not_a_number_someone_chose(
    db_session: AsyncSession,
) -> None:
    for weeks_ago in range(1, SPEND_BASELINE_MIN_WEEKS + 1):
        await _spent(db_session, weeks_ago, [400.0, 600.0])  # KSh 1,000 a week
    await _spent(db_session, 0, [900.0, 700.0])  # KSh 1,600 this week

    proposals = await propose(db_session, "brian", context=FRESH, now=NOW)

    assert [c.action for c in proposals] == ["FINANCIAL_WARNING"]
    assert proposals[0].reasons == ["KSh 1,600 out this week against your usual KSh 1,000"]
    assert proposals[0].confidence >= 0.8, "money clears the sensitive floor or says nothing"


async def test_too_few_weeks_means_no_usual_to_compare_against(
    db_session: AsyncSession,
) -> None:
    for weeks_ago in range(1, SPEND_BASELINE_MIN_WEEKS):
        await _spent(db_session, weeks_ago, [1000.0])
    await _spent(db_session, 0, [5000.0])

    assert await propose(db_session, "brian", context=FRESH, now=NOW) == []


async def test_money_coming_in_is_not_spend(db_session: AsyncSession) -> None:
    for weeks_ago in range(1, SPEND_BASELINE_MIN_WEEKS + 1):
        await _spent(db_session, weeks_ago, [1000.0])
    db_session.add(
        _event(
            "salary",
            "finance",
            NOW - timedelta(hours=1),
            {"amount_kes": 9000.0, "direction": "in", "kind": "receive", "balance_kes": 9000.0},
        )
    )
    await db_session.flush()

    assert await propose(db_session, "brian", context=FRESH, now=NOW) == []


async def test_a_fuliza_draw_is_not_counted_as_spend_twice(db_session: AsyncSession) -> None:
    """The payment it covered is reported on its own; the draw is the same shilling."""
    for weeks_ago in range(1, SPEND_BASELINE_MIN_WEEKS + 1):
        await _spent(db_session, weeks_ago, [1000.0])
    db_session.add_all(
        [
            _event(
                "pay",
                "finance",
                NOW - timedelta(hours=2),
                {"amount_kes": 1400.0, "direction": "out", "kind": "paybill", "balance_kes": 500.0},
            ),
            _event(
                "draw",
                "finance",
                NOW - timedelta(hours=1, minutes=59),
                {
                    "amount_kes": 1400.0,
                    "direction": "out",
                    "kind": "fuliza",
                    "fuliza_outstanding_kes": 1400.0,
                },
            ),
        ]
    )
    await db_session.flush()

    proposals = await propose(db_session, "brian", context=FRESH, now=NOW)
    # 1,400 against a usual 1,000 is under the 1.5x line; counted twice it
    # would be 2,800 and a warning. The Fuliza position, though, is real.
    assert [c.reasons[0] for c in proposals] == ["M-Pesa KSh 0 with Fuliza KSh 1,400 outstanding"]


# --- sockets ----------------------------------------------------------------------


async def test_a_socket_is_a_place_the_phone_has_charged_at(db_session: AsyncSession) -> None:
    """No coordinates: "you have charged at the library" is all a nudge needs."""
    db_session.add_all(
        [
            _event("p1", "place", NOW - timedelta(days=2, minutes=10), {"place": "LIBRARY"}),
            _event("d1", "device", NOW - timedelta(days=2), {"battery_pct": 40, "charging": True}),
            _event("p2", "place", NOW - timedelta(days=1, minutes=5), {"place": "LIBRARY"}),
            _event("d2", "device", NOW - timedelta(days=1), {"battery_pct": 50, "charging": True}),
            _event("p3", "place", NOW - timedelta(hours=5), {"place": "CAMPUS"}),
            _event(
                "d3",
                "device",
                NOW - timedelta(hours=4, minutes=50),
                {"battery_pct": 70, "charging": True},
            ),
            # Not charging: the place is not a socket.
            _event("p4", "place", NOW - timedelta(hours=2), {"place": "TOWN"}),
            _event(
                "d4",
                "device",
                NOW - timedelta(hours=1, minutes=55),
                {"battery_pct": 60, "charging": False},
            ),
        ]
    )
    await db_session.flush()

    assert await known_sockets(db_session, "brian", now=NOW) == ["LIBRARY", "CAMPUS"]


# --- evaluate: gated, logged, usually silent --------------------------------------


async def test_evaluate_logs_a_decision_even_when_there_is_nothing_to_say(
    db_session: AsyncSession,
) -> None:
    result = await evaluate(db_session, "brian", context=FRESH, now=NOW)
    await db_session.commit()

    assert result["action"] == DO_NOTHING
    assert result["speaks"] is False
    assert result["considered"] == 0

    row = (await db_session.execute(select(Recommendation))).scalars().one()
    assert row.delivered is False
    assert row.suppressed_by, "silence must name the gate that produced it"


async def test_evaluate_delivers_a_strong_candidate_and_records_it(
    db_session: AsyncSession,
) -> None:
    await _class_at(db_session, time(12, 10))

    result = await evaluate(
        db_session, "brian", context=FRESH | {"place": "HOSTEL"}, now=NOW, policy=NO_HOLDOUT
    )
    await db_session.commit()

    assert result["action"] == "LEAVE_FOR_CLASS"
    assert result["speaks"] is True
    assert result["withheld_action"] is None
    assert result["recommendation_id"]

    row = (await db_session.execute(select(Recommendation))).scalars().one()
    assert row.delivered is True
    assert row.reasons


async def test_evaluate_respects_do_not_disturb_from_the_phone(
    db_session: AsyncSession,
) -> None:
    """The gate runs on the seam's output too — this is not a bypass route."""
    await _class_at(db_session, time(12, 10))

    result = await evaluate(
        db_session,
        "brian",
        context=FRESH | {"place": "HOSTEL", "do_not_disturb": True},
        now=NOW,
    )

    assert result["action"] == DO_NOTHING
    assert result["suppressed_by"] == "do_not_disturb"
    # It was considered and refused, not never thought of.
    assert result["considered"] == 1


def test_the_seam_never_reaches_for_a_model() -> None:
    """No LLM in this path — asserted against the module, not by hoping."""
    import app.learning.candidates as module

    source = Path(module.__file__).read_text(encoding="utf-8")
    for forbidden in ("brain", "litellm", "instructor", "completion("):
        assert forbidden not in source.lower(), f"{forbidden} has no business in this path"


def test_no_candidate_asks_the_user_anything() -> None:
    """Jarvis observes or stays quiet; a rule that needs a self-report is a form."""
    import app.learning.candidates as module

    source = Path(module.__file__).read_text(encoding="utf-8").lower()
    for forbidden in ("did_it", "didn't", "confirm", "self-report", "planner_run", "study_plan"):
        assert forbidden not in source, f"{forbidden} has no business in this path"
