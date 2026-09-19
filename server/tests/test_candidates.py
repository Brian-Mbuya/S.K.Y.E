"""The seam: deterministic rows in, candidate actions out, silence by default.

Phase 7 is four modules — planner, context, memory, policy — and this is the
only place they meet. What this suite defends is that meeting them does not
introduce a new source of truth: every candidate points at a row something
deterministic already wrote, stale context produces nothing at all, and the
usual answer is still an empty list.
"""

from __future__ import annotations

import json
from datetime import UTC, date, datetime, time, timedelta
from pathlib import Path
from zoneinfo import ZoneInfo

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.learning.candidates import (
    DISTRACTION_MINUTES,
    REVIEW_FLOOR,
    evaluate,
    propose,
)
from app.learning.gates import DO_NOTHING
from app.learning.policy import PolicyConfig
from app.models import (
    Course,
    PlannerRun,
    Recommendation,
    ReviewState,
    StudyPlanItem,
    TimetableEvent,
)

# This suite is about the seam, not the holdout; a strong candidate withheld
# by design would make an assertion about delivery a coin toss.
NO_HOLDOUT = PolicyConfig(holdout_rate=0.0)

NAIROBI = ZoneInfo("Africa/Nairobi")
# Wednesday 2026-09-09, 12:00 in Nairobi — inside waking hours, mid-week.
DAY = date(2026, 9, 9)
NOW = datetime(2026, 9, 9, 12, 0, tzinfo=NAIROBI).astimezone(UTC)

FRESH = {"_fresh": True, "_age_minutes": 2.0}


def _plan_item(
    *,
    starts_in: timedelta,
    minutes: int = 60,
    status: str = "planned",
    priority: float = 0.8,
    title: str = "Revise consensus",
) -> StudyPlanItem:
    start = NOW + starts_in
    return StudyPlanItem(
        user_id="brian",
        plan_date=DAY,
        kind="revision",
        title=title,
        start_at=start,
        end_at=start + timedelta(minutes=minutes),
        minutes=minutes,
        status=status,
        priority_score=priority,
        reasons=["Algorithms CAT in 3 days"],
        components={"deadline_urgency": 0.9},
    )


def _run(free_minutes: int = 180) -> PlannerRun:
    return PlannerRun(
        user_id="brian",
        plan_date=DAY,
        tz="Africa/Nairobi",
        weights_version="p7-v1",
        generated_at=NOW - timedelta(hours=5),
        free_minutes=free_minutes,
    )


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


async def _reviews_due(session: AsyncSession, count: int) -> None:
    for n in range(count):
        session.add(
            ReviewState(
                user_id="brian",
                question_id=f"q{n}",
                due_at=NOW - timedelta(hours=1),
                card_json=json.dumps({"stub": True}),
            )
        )
    await session.flush()


# --- the default is nothing -------------------------------------------------------


async def test_an_empty_day_proposes_nothing(db_session: AsyncSession) -> None:
    """No plan, no reviews, no context: the honest output is an empty list."""
    assert await propose(db_session, "brian", context=FRESH, now=NOW) == []


async def test_a_block_hours_away_is_not_yet_worth_saying(db_session: AsyncSession) -> None:
    db_session.add_all([_run(), _plan_item(starts_in=timedelta(hours=4))])
    await db_session.flush()

    assert await propose(db_session, "brian", context=FRESH, now=NOW) == []


async def test_a_block_long_past_is_nagging_not_helping(db_session: AsyncSession) -> None:
    db_session.add_all([_run(), _plan_item(starts_in=timedelta(minutes=-90))])
    await db_session.flush()

    assert await propose(db_session, "brian", context=FRESH, now=NOW) == []


async def test_a_finished_block_proposes_nothing(db_session: AsyncSession) -> None:
    db_session.add_all([_run(), _plan_item(starts_in=timedelta(minutes=10), status="completed")])
    await db_session.flush()

    assert await propose(db_session, "brian", context=FRESH, now=NOW) == []


# --- what the planner already decided ---------------------------------------------


async def test_a_block_starting_shortly_is_proposed_with_the_planners_reasons(
    db_session: AsyncSession,
) -> None:
    """The candidate carries the planner's arithmetic, not a new opinion."""
    db_session.add_all([_run(), _plan_item(starts_in=timedelta(minutes=10))])
    await db_session.flush()

    proposals = await propose(db_session, "brian", context=FRESH | {"place": "LIBRARY"}, now=NOW)

    assert [c.action for c in proposals] == ["START_PLANNED_BLOCK"]
    reasons = proposals[0].reasons
    assert reasons[0] == "starts in 10 min"
    # The planner's own reason survives: this is a pointer to its row, not a
    # replacement for it.
    assert "Algorithms CAT in 3 days" in reasons
    assert "currently at library" in reasons
    assert 0.0 < proposals[0].confidence <= 0.98


async def test_a_block_just_missed_says_so_rather_than_pretending(
    db_session: AsyncSession,
) -> None:
    db_session.add_all([_run(), _plan_item(starts_in=timedelta(minutes=-15))])
    await db_session.flush()

    proposals = await propose(db_session, "brian", context=FRESH, now=NOW)

    assert proposals[0].reasons[0] == "was due 15 min ago"


# --- stale context is not context -------------------------------------------------


async def test_stale_context_produces_no_context_derived_candidate(
    db_session: AsyncSession,
) -> None:
    """A six-hour-old "at home" is not weak evidence. It is none."""
    db_session.add_all([_run(), _plan_item(starts_in=timedelta(minutes=-10))])
    await db_session.flush()
    stale = {
        "_fresh": False,
        "_age_minutes": 340.0,
        "place": "HOME",
        "social_screen_minutes_30m": DISTRACTION_MINUTES + 10,
    }

    proposals = await propose(db_session, "brian", context=stale, now=NOW)

    assert [c.action for c in proposals] == ["START_PLANNED_BLOCK"]
    # And the place is not smuggled in as a reason either.
    assert not any("home" in reason for reason in proposals[0].reasons)


async def test_context_with_no_freshness_marker_is_treated_as_stale(
    db_session: AsyncSession,
) -> None:
    """No events ever arrived. That is the same as not knowing."""
    await _class_at(db_session, time(12, 30))

    assert await propose(db_session, "brian", context={"place": "HOSTEL"}, now=NOW) == []


# --- the phone reporting on the block it is interrupting --------------------------


async def test_sustained_phone_use_inside_a_planned_block_is_worth_noticing(
    db_session: AsyncSession,
) -> None:
    db_session.add_all([_run(), _plan_item(starts_in=timedelta(minutes=-30), minutes=90)])
    await db_session.flush()
    context = FRESH | {"social_screen_minutes_30m": DISTRACTION_MINUTES + 5}

    actions = [c.action for c in await propose(db_session, "brian", context=context, now=NOW)]

    assert "TAKE_A_BREAK" in actions


async def test_a_glance_at_the_phone_is_not_a_relapse(db_session: AsyncSession) -> None:
    db_session.add_all([_run(), _plan_item(starts_in=timedelta(minutes=-30), minutes=90)])
    await db_session.flush()
    context = FRESH | {"social_screen_minutes_30m": DISTRACTION_MINUTES - 1}

    actions = [c.action for c in await propose(db_session, "brian", context=context, now=NOW)]

    assert "TAKE_A_BREAK" not in actions


async def test_phone_use_outside_any_planned_block_is_nobodys_business(
    db_session: AsyncSession,
) -> None:
    """Free time spent on the phone is free time. The planner scheduled nothing."""
    db_session.add(_run())
    await db_session.flush()
    context = FRESH | {"social_screen_minutes_30m": 90}

    assert await propose(db_session, "brian", context=context, now=NOW) == []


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


# --- reviews ----------------------------------------------------------------------


async def test_a_few_due_reviews_are_not_worth_an_interruption(
    db_session: AsyncSession,
) -> None:
    db_session.add(_run())
    await _reviews_due(db_session, REVIEW_FLOOR - 1)

    assert await propose(db_session, "brian", context=FRESH, now=NOW) == []


async def test_a_backlog_of_reviews_with_free_time_is_proposed(
    db_session: AsyncSession,
) -> None:
    db_session.add(_run(free_minutes=180))
    await _reviews_due(db_session, REVIEW_FLOOR + 4)

    proposals = await propose(db_session, "brian", context=FRESH, now=NOW)

    assert [c.action for c in proposals] == ["REVIEW_BEFORE_CLASS"]
    assert "12 reviews are due" in proposals[0].reasons


async def test_a_backlog_with_no_free_time_is_not_proposed(db_session: AsyncSession) -> None:
    """Suggesting work into a day with no room is a way of being wrong loudly."""
    db_session.add(_run(free_minutes=0))
    await _reviews_due(db_session, REVIEW_FLOOR + 10)

    assert await propose(db_session, "brian", context=FRESH, now=NOW) == []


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
    db_session.add_all([_run(), _plan_item(starts_in=timedelta(minutes=5), priority=0.95)])
    await db_session.flush()

    result = await evaluate(
        db_session, "brian", context=FRESH | {"place": "LIBRARY"}, now=NOW, policy=NO_HOLDOUT
    )
    await db_session.commit()

    assert result["action"] == "START_PLANNED_BLOCK"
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
    db_session.add_all([_run(), _plan_item(starts_in=timedelta(minutes=5), priority=0.95)])
    await db_session.flush()

    result = await evaluate(
        db_session,
        "brian",
        context=FRESH | {"place": "LIBRARY", "do_not_disturb": True},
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
