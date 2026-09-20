"""Prediction, and the decision not to act on it.

The property this suite defends is the one that separates an ambient assistant
from a notification machine: **silence is the default, and it has to survive
contact with a confident model.** Every gate is a named Python rule that runs
before anything is predicted, so when Jarvis says nothing there is a column
saying why.
"""

from __future__ import annotations

import random
from datetime import UTC, datetime, time, timedelta
from typing import Any

import pytest
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.learning.gates import (
    ACTIONS,
    DO_NOTHING,
    SENSITIVE_ACTIONS,
    GateConfig,
    GateInput,
    check,
    first_allowed,
)
from app.learning.policy import (
    HOLDOUT,
    POLICY_VERSION,
    Candidate,
    PolicyConfig,
    acceptance_stats,
    compute_reward,
    decide,
    record_outcome,
    record_response,
)
from app.learning.predictor import (
    MIN_BIN_OBSERVATIONS,
    MIN_OBSERVATIONS,
    MIN_SKILL,
    RELIABILITY_TOLERANCE,
    Predictor,
    assess,
    calibration,
    numeric_features,
    predict_and_log,
    reliability,
    train_from_log,
)
from app.learning.predictor import (
    record_outcome as record_prediction_outcome,
)
from app.models import Prediction, Recommendation

NOW = datetime(2026, 9, 9, 15, 0, tzinfo=UTC)
LOCAL = datetime(2026, 9, 9, 18, 0)  # 18:00 local — well inside waking hours

# Tests about the gates say so: with the holdout on, a strong candidate is
# withheld some of the time by design, and a test that asserts it was spoken
# would be asserting a coin.
NO_HOLDOUT = PolicyConfig(holdout_rate=0.0)


def _input(action: str = "CHARGE_NOW", confidence: float = 0.9, **kwargs) -> GateInput:
    base = {
        "action": action,
        "confidence": confidence,
        "now": NOW,
        "local_now": LOCAL,
        "context": {},
        "history": [],
    }
    base.update(kwargs)
    return GateInput(**base)  # type: ignore[arg-type]


# --- silence is the default -------------------------------------------------------


def test_do_nothing_is_a_real_action_and_is_never_gated() -> None:
    """It is what everything else falls back to; gating it would leave nothing."""
    assert ACTIONS[0] == DO_NOTHING
    assert check(_input(action=DO_NOTHING, confidence=0.0)).allowed is True


def test_nothing_is_proposed_means_silence_rather_than_an_error() -> None:
    action, result = first_allowed([], _input())
    assert action == DO_NOTHING
    assert result.blocked_by == "no_candidates"


def test_an_unconfident_suggestion_is_not_made() -> None:
    result = check(_input(confidence=0.3))
    assert result.allowed is False
    assert result.blocked_by == "low_confidence"


def test_money_and_relationships_need_more_confidence_than_study_nudges() -> None:
    """Being wrong about these costs more than being silent."""
    ordinary = check(_input(action="CHARGE_NOW", confidence=0.7))
    sensitive = check(_input(action="SURFACE_COMMITMENT", confidence=0.7))
    assert ordinary.allowed is True
    assert sensitive.allowed is False
    assert sensitive.blocked_by == "low_confidence"
    assert "SURFACE_COMMITMENT" in SENSITIVE_ACTIONS


def test_driving_blocks_everything_except_leaving_for_class() -> None:
    """A safety question, not a UX one."""
    study = check(_input(context={"activity": "in_vehicle"}))
    leaving = check(_input(action="LEAVE_FOR_CLASS", context={"activity": "in_vehicle"}))
    assert study.blocked_by == "driving"
    assert leaving.allowed is True


def test_quiet_hours_span_midnight() -> None:
    late = check(_input(local_now=datetime(2026, 9, 9, 23, 45)))
    early = check(_input(local_now=datetime(2026, 9, 10, 3, 0)))
    morning = check(_input(local_now=datetime(2026, 9, 10, 9, 0)))
    assert late.blocked_by == "quiet_hours"
    assert early.blocked_by == "quiet_hours"
    assert morning.allowed is True


def test_do_not_disturb_is_respected() -> None:
    assert check(_input(do_not_disturb=True)).blocked_by == "do_not_disturb"


# --- fatigue ----------------------------------------------------------------------


def test_a_recent_nudge_of_any_kind_buys_quiet() -> None:
    history = [("TAKE_A_BREAK", NOW - timedelta(minutes=20), None)]
    assert check(_input(history=history)).blocked_by == "cooldown"


def test_the_same_suggestion_is_not_repeated_for_much_longer() -> None:
    history = [("CHARGE_NOW", NOW - timedelta(hours=2), None)]
    assert check(_input(history=history)).blocked_by == "repeat_cooldown"


def test_a_daily_ceiling_holds_whatever_the_policy_thinks() -> None:
    history = [(f"ACTION_{i}", NOW - timedelta(minutes=10 * i + 200), None) for i in range(4)]
    assert check(_input(history=history)).blocked_by == "daily_cap"


def test_three_dismissals_of_one_rule_disable_it() -> None:
    """Two is a bad week; three is an answer (v5)."""
    history = [
        ("CHARGE_NOW", NOW - timedelta(hours=10), "dismissed"),
        ("CHARGE_NOW", NOW - timedelta(hours=20), "dismissed"),
    ]
    assert check(_input(history=history)).allowed is True
    history.append(("CHARGE_NOW", NOW - timedelta(days=6), "dismissed"))
    assert check(_input(history=history)).blocked_by == "dismissed_repeatedly"


def test_asleep_is_inferred_from_the_charger_and_a_dark_screen() -> None:
    """Charging, screen off, late: suppressed, and never asked (v5 3c)."""
    from dataclasses import replace

    # Quiet hours pushed later so the asleep gate is the one that answers.
    config = replace(GateConfig(), quiet_from=time(23, 30))
    late = datetime(2026, 9, 9, 23, 10)
    asleep = {"_fresh": True, "charging": True, "screen_on": False}
    assert check(_input(local_now=late, context=asleep), config=config).blocked_by == "asleep"
    # Same hour, screen on: awake.
    awake = {"_fresh": True, "charging": True, "screen_on": True}
    assert check(_input(local_now=late, context=awake), config=config).allowed is True
    # Plugged in and dark in the afternoon is a desk, not a bed.
    assert check(_input(context=asleep), config=config).allowed is True
    # A stale reading says nothing about tonight.
    stale = {"_fresh": False, "charging": True, "screen_on": False}
    assert check(_input(local_now=late, context=stale), config=config).allowed is True


def test_stop_this_outranks_any_amount_of_confidence() -> None:
    """An instruction, not a signal. It lasts a month and nothing overrides it."""
    history = [("CHARGE_NOW", NOW - timedelta(days=10), "stop_this")]
    result = check(_input(confidence=0.99, history=history))
    assert result.blocked_by == "user_said_stop"


def test_the_best_allowed_candidate_wins_and_the_rest_fall_through_to_silence() -> None:
    history = [("CHARGE_NOW", NOW - timedelta(hours=1), None)]
    action, _ = first_allowed(
        [("CHARGE_NOW", 0.95), ("TAKE_A_BREAK", 0.80)],
        _input(history=history),
    )
    # The strongest candidate is on cooldown, so the next one is considered —
    # but the global cooldown catches it too, and silence is the answer.
    assert action == DO_NOTHING


# --- the decision is logged either way --------------------------------------------


async def test_a_suppressed_decision_records_which_gate_stopped_it(
    db_session: AsyncSession,
) -> None:
    """ "Why didn't you say anything?" has to be a column, not a mood."""
    decision = await decide(
        db_session,
        "brian",
        candidates=[Candidate("CHARGE_NOW", 0.2, ["deadline tomorrow"])],
        context={"place": "LIBRARY"},
        local_now=LOCAL,
        now=NOW,
    )
    await db_session.commit()

    assert decision.action == DO_NOTHING
    assert decision.speaks is False
    assert decision.suppressed_by == "low_confidence"

    row = (await db_session.execute(select(Recommendation))).scalars().one()
    assert row.delivered is False
    assert row.suppressed_by == "low_confidence"
    # The candidate that was considered is kept, so a later analysis can ask
    # what the policy nearly did.
    assert row.candidates[0]["action"] == "CHARGE_NOW"


async def test_a_delivered_decision_carries_its_reasons_and_propensity(
    db_session: AsyncSession,
) -> None:
    decision = await decide(
        db_session,
        "brian",
        candidates=[Candidate("CHARGE_NOW", 0.9, ["Algorithms due tomorrow"])],
        context={"place": "LIBRARY", "free_minutes": 60},
        local_now=LOCAL,
        now=NOW,
        policy=NO_HOLDOUT,
    )
    await db_session.commit()

    assert decision.action == "CHARGE_NOW"
    assert decision.reasons == ["Algorithms due tomorrow"]
    row = (await db_session.execute(select(Recommendation))).scalars().one()
    assert row.delivered is True
    assert row.suppressed_by is None
    assert row.withheld_action is None
    # With no holdout the rules alone decided, and rules are certain.
    assert row.propensity == 1.0


async def test_the_history_the_gates_see_is_only_what_reached_the_user(
    db_session: AsyncSession,
) -> None:
    """A suppressed suggestion never happened, so it must not cause a cooldown."""
    await decide(
        db_session,
        "brian",
        candidates=[Candidate("CHARGE_NOW", 0.1, [])],
        context={},
        local_now=LOCAL,
        now=NOW - timedelta(minutes=5),
        policy=NO_HOLDOUT,
    )
    await db_session.commit()

    decision = await decide(
        db_session,
        "brian",
        candidates=[Candidate("CHARGE_NOW", 0.9, ["now it matters"])],
        context={},
        local_now=LOCAL,
        now=NOW,
        policy=NO_HOLDOUT,
    )
    await db_session.commit()
    assert decision.action == "CHARGE_NOW"


# --- the holdout: silence with a control group -----------------------------------


def _decide_holdout(seed: int, *, rate: float = 0.5, action: str = "CHARGE_NOW") -> dict[str, Any]:
    """Arguments for a decision with a seeded draw, so which arm it lands on is a fact."""
    return {
        "candidates": [Candidate(action, 0.9, ["due tomorrow"])],
        "context": {"place": "LIBRARY"},
        "local_now": LOCAL,
        "now": NOW,
        "policy": PolicyConfig(holdout_rate=rate),
        "rng": random.Random(seed),
    }


def _first_draw_below(rate: float) -> int:
    """A seed whose first draw lands in the holdout, found rather than guessed."""
    return next(s for s in range(1000) if random.Random(s).random() < rate)


def _first_draw_above(rate: float) -> int:
    return next(s for s in range(1000) if random.Random(s).random() >= rate)


async def test_a_withheld_nudge_is_logged_as_silence_that_says_what_it_withheld(
    db_session: AsyncSession,
) -> None:
    """The control group is only usable if it says what it was a control for."""
    decision = await decide(db_session, "brian", **_decide_holdout(_first_draw_below(0.5)))
    await db_session.commit()

    assert decision.action == DO_NOTHING
    assert decision.speaks is False
    assert decision.withheld_action == "CHARGE_NOW"
    assert decision.suppressed_by == HOLDOUT
    # What would have been said travels with the row; a counterfactual without
    # its reasons is not a counterfactual.
    assert decision.reasons == ["due tomorrow"]

    row = (await db_session.execute(select(Recommendation))).scalars().one()
    assert row.delivered is False
    assert row.action == DO_NOTHING
    assert row.withheld_action == "CHARGE_NOW"
    assert row.suppressed_by == HOLDOUT
    assert row.policy_version == POLICY_VERSION


async def test_propensity_is_the_probability_of_the_arm_actually_taken(
    db_session: AsyncSession,
) -> None:
    """1 - rate for speaking, rate for the withheld silence — never a constant."""
    spoken = await decide(db_session, "brian", **_decide_holdout(_first_draw_above(0.3), rate=0.3))
    await db_session.commit()
    assert spoken.speaks is True
    assert spoken.propensity == pytest.approx(0.7)

    # A fresh moment, far enough on that the first nudge's cooldown has passed.
    later = _decide_holdout(_first_draw_below(0.3), rate=0.3)
    later["now"] = NOW + timedelta(hours=7)
    withheld = await decide(db_session, "brian", **later)
    await db_session.commit()
    assert withheld.speaks is False
    assert withheld.propensity == pytest.approx(0.3)


async def test_rule_driven_silence_keeps_propensity_one(db_session: AsyncSession) -> None:
    """The holdout is drawn only when the gates said yes. A gated silence is certain."""
    decision = await decide(
        db_session,
        "brian",
        candidates=[Candidate("CHARGE_NOW", 0.2, [])],
        context={},
        local_now=LOCAL,
        now=NOW,
        policy=PolicyConfig(holdout_rate=0.5),
        rng=random.Random(_first_draw_below(0.5)),
    )
    assert decision.suppressed_by == "low_confidence"
    assert decision.withheld_action is None
    assert decision.propensity == 1.0


async def test_a_withheld_nudge_occupies_the_slot_it_would_have_taken(
    db_session: AsyncSession,
) -> None:
    """Otherwise the next tick simply draws again and the silence evaporates.

    The silent arm has to mirror the spoken one in everything but the
    notification, so a withheld nudge triggers the same cooldown a delivered
    one would.
    """
    first = await decide(db_session, "brian", **_decide_holdout(_first_draw_below(0.5)))
    await db_session.commit()
    assert first.withheld_action == "CHARGE_NOW"

    again = _decide_holdout(_first_draw_above(0.5))
    again["now"] = NOW + timedelta(minutes=10)
    second = await decide(db_session, "brian", **again)
    await db_session.commit()

    assert second.action == DO_NOTHING
    assert second.suppressed_by == "cooldown"
    assert second.withheld_action is None
    assert second.propensity == 1.0


async def test_money_and_relationships_are_never_withheld_for_the_log(
    db_session: AsyncSession,
) -> None:
    """A warning withheld "to see what happens" is a cost with no lesson in it."""
    decision = await decide(
        db_session,
        "brian",
        **_decide_holdout(_first_draw_below(0.99), rate=0.99, action="FINANCIAL_WARNING"),
    )
    assert decision.action == "FINANCIAL_WARNING"
    assert decision.propensity == 1.0
    assert "FINANCIAL_WARNING" in PolicyConfig().holdout_exempt


async def test_a_holdout_rate_of_one_is_the_policy_in_shadow_mode(
    db_session: AsyncSession,
) -> None:
    """It decides, records what it would have said, and never says it."""
    decision = await decide(
        db_session, "brian", **_decide_holdout(_first_draw_above(0.5), rate=1.0)
    )
    assert decision.speaks is False
    assert decision.withheld_action == "CHARGE_NOW"


def test_the_holdout_rate_must_be_a_probability() -> None:
    with pytest.raises(ValueError, match="probability"):
        PolicyConfig(holdout_rate=1.5)
    with pytest.raises(ValueError, match="probability"):
        PolicyConfig(holdout_rate=-0.1)


# --- reward is about outcomes, not taps --------------------------------------------


def test_reward_punishes_being_told_to_stop_far_more_than_being_ignored() -> None:
    assert compute_reward("stop_this", {}) < compute_reward("dismissed", {})
    assert compute_reward("dismissed", {}) < compute_reward("ignored", {})
    assert compute_reward("ignored", {}) < compute_reward("accepted", {})


def test_doing_the_work_is_worth_more_than_agreeing_to_it() -> None:
    """Optimising for taps is how an assistant learns to write clickbait."""
    agreed = compute_reward("accepted", {})
    did_it = compute_reward("accepted", {"task_started_within_minutes": 4})
    assert did_it > agreed


def test_silence_followed_by_a_good_day_is_evidence_for_silence() -> None:
    """Otherwise the policy can only ever learn by talking."""
    assert compute_reward(None, {"went_fine": True}) > 0
    assert compute_reward(None, {}) == 0.0


async def test_a_response_and_an_outcome_both_land_on_the_same_row(
    db_session: AsyncSession,
) -> None:
    decision = await decide(
        db_session,
        "brian",
        candidates=[Candidate("CHARGE_NOW", 0.9, ["due tomorrow"])],
        context={},
        local_now=LOCAL,
        now=NOW,
    )
    assert decision.recommendation_id
    await record_response(
        db_session, "brian", recommendation_id=decision.recommendation_id, response="accepted"
    )
    await record_outcome(
        db_session,
        "brian",
        recommendation_id=decision.recommendation_id,
        outcome={"task_started_within_minutes": 6, "session_completed_minutes": 35},
    )
    await db_session.commit()

    row = (await db_session.execute(select(Recommendation))).scalars().one()
    assert row.response == "accepted"
    assert row.reward == pytest.approx(2.0)


async def test_an_unknown_response_is_refused(db_session: AsyncSession) -> None:
    decision = await decide(
        db_session,
        "brian",
        candidates=[Candidate("CHARGE_NOW", 0.9, [])],
        context={},
        local_now=LOCAL,
        now=NOW,
    )
    assert decision.recommendation_id
    with pytest.raises(ValueError, match="response must be"):
        await record_response(
            db_session, "brian", recommendation_id=decision.recommendation_id, response="lol"
        )


async def test_the_headline_statistic_is_how_often_jarvis_stayed_quiet(
    db_session: AsyncSession,
) -> None:
    """An assistant that speaks on most evaluations is a notification machine."""
    for i in range(8):
        await decide(
            db_session,
            "brian",
            candidates=[Candidate("CHARGE_NOW", 0.1, [])],
            context={},
            local_now=LOCAL,
            now=NOW - timedelta(hours=i),
        )
    await decide(
        db_session,
        "brian",
        candidates=[Candidate("TAKE_A_BREAK", 0.95, ["class in 40 minutes"])],
        context={},
        local_now=LOCAL,
        now=NOW,
        policy=NO_HOLDOUT,
    )
    await db_session.commit()

    stats = await acceptance_stats(db_session, "brian", now=NOW)
    assert stats["decisions"] == 9
    assert stats["silence_rate"] == pytest.approx(8 / 9, abs=0.01)
    assert stats["suppressed_by"]["low_confidence"] == 8
    assert stats["withheld"] == 0


async def test_the_stats_count_the_control_group(db_session: AsyncSession) -> None:
    """Zero withheld means the spoken rows have nothing to be compared against."""
    await decide(db_session, "brian", **_decide_holdout(_first_draw_below(0.5)))
    await db_session.commit()

    stats = await acceptance_stats(db_session, "brian", now=NOW)
    assert stats["withheld"] == 1
    assert stats["suppressed_by"] == {HOLDOUT: 1}


# --- prediction stays in the shadows ------------------------------------------------


def test_features_drop_anything_that_is_not_a_number_or_a_short_token() -> None:
    features = numeric_features(
        {
            "free_minutes": 45,
            "charging": True,
            "place": "CAMPUS",
            "_fresh": True,
            "essay": "x" * 200,
            "nested": {"a": 1},
        }
    )
    assert features["free_minutes"] == 45.0
    assert features["charging"] == 1.0
    assert features["place=CAMPUS"] == 1.0
    # Internal keys, long text and structures have no influence, rather than a
    # hashed one nobody intended.
    assert "_fresh" not in features
    assert not any(k.startswith("essay") for k in features)
    assert not any(k.startswith("nested") for k in features)


def test_a_model_that_has_seen_nothing_says_it_does_not_know() -> None:
    predictor = Predictor("starts_planned_block")
    assert predictor.predict({"free_minutes": 60.0}) == 0.5
    assert predictor.observations == 0


def test_the_model_actually_learns_from_the_stream() -> None:
    predictor = Predictor("starts_planned_block")
    for _ in range(60):
        predictor.learn({"free_minutes": 90.0, "place=LIBRARY": 1.0}, True)
        predictor.learn({"free_minutes": 5.0, "place=HOSTEL": 1.0}, False)

    good = predictor.predict({"free_minutes": 90.0, "place=LIBRARY": 1.0})
    bad = predictor.predict({"free_minutes": 5.0, "place=HOSTEL": 1.0})
    assert good > bad


async def test_a_prediction_is_written_down_before_anything_acts_on_it(
    db_session: AsyncSession,
) -> None:
    estimate, row = await predict_and_log(
        db_session,
        "brian",
        target="starts_planned_block",
        context={"free_minutes": 60, "place": "LIBRARY"},
        now=NOW,
    )
    await db_session.commit()

    assert row.predicted == estimate.probability
    assert row.outcome is None, "an outcome is observed, never assumed"
    # Nothing may act on it: too few observations to be calibrated.
    assert estimate.calibrated is False
    assert estimate.observations == 0


async def test_an_outcome_is_recorded_once_and_only_once(db_session: AsyncSession) -> None:
    _, row = await predict_and_log(
        db_session, "brian", target="t", context={"free_minutes": 10}, now=NOW
    )
    first = await record_prediction_outcome(
        db_session, "brian", prediction_id=row.id, outcome=True, now=NOW
    )
    second = await record_prediction_outcome(
        db_session, "brian", prediction_id=row.id, outcome=False, now=NOW
    )
    await db_session.commit()

    assert first is not None
    assert second is None, "history is not rewritten"
    stored = (await db_session.execute(select(Prediction))).scalars().one()
    assert stored.outcome is True


async def test_the_predictor_is_rebuilt_from_the_log_rather_than_a_pickle(
    db_session: AsyncSession,
) -> None:
    """The training set stays a table anyone can query."""
    for i in range(10):
        _, row = await predict_and_log(
            db_session,
            "brian",
            target="t",
            context={"free_minutes": 90 if i % 2 else 5},
            now=NOW - timedelta(hours=i),
        )
        await record_prediction_outcome(
            db_session, "brian", prediction_id=row.id, outcome=bool(i % 2), now=NOW
        )
    await db_session.commit()

    rebuilt = await train_from_log(db_session, "brian", "t")
    assert rebuilt.observations == 10


async def test_the_model_stays_in_the_shadows_until_it_beats_the_base_rate(
    db_session: AsyncSession,
) -> None:
    """Calibration decides when it is allowed out, not a feeling that it looks good."""
    empty = await calibration(db_session, "brian", "t")
    assert empty["observations"] == 0
    assert empty["brier"] is None
    assert empty["ready"] is False
    assert empty["gates"] == {
        "enough_observations": False,
        "beats_base_rate": False,
        "reliable": False,
    }

    for i in range(5):
        _, row = await predict_and_log(
            db_session, "brian", target="t", context={"free_minutes": i}, now=NOW
        )
        await record_prediction_outcome(
            db_session, "brian", prediction_id=row.id, outcome=True, now=NOW
        )
    await db_session.commit()

    stats = await calibration(db_session, "brian", "t")
    assert stats["observations"] == 5
    assert stats["ready"] is False, f"5 is fewer than {MIN_OBSERVATIONS}"
    assert stats["gates"]["enough_observations"] is False


# --- the calibration gate: three named conditions ------------------------------------


def _pairs(n: int, *, predicted: float, rate: float) -> list[tuple[float, bool]]:
    """n predictions all saying `predicted`, of which a `rate` fraction came true."""
    hits = round(n * rate)
    return [(predicted, i < hits) for i in range(n)]


def _well_calibrated(n_per_bin: int) -> list[tuple[float, bool]]:
    """A model whose 0.1s happen a tenth of the time and 0.9s nine tenths: skilled and honest."""
    return _pairs(n_per_bin, predicted=0.1, rate=0.1) + _pairs(n_per_bin, predicted=0.9, rate=0.9)


def test_a_skilled_and_honest_model_clears_all_three_gates() -> None:
    verdict = assess(_well_calibrated(MIN_OBSERVATIONS))
    assert verdict["gates"] == {
        "enough_observations": True,
        "beats_base_rate": True,
        "reliable": True,
    }
    assert verdict["ready"] is True
    assert verdict["skill"] >= MIN_SKILL
    assert verdict["max_gap"] <= RELIABILITY_TOLERANCE


def test_barely_beating_the_base_rate_is_not_enough() -> None:
    """At this sample size "slightly better than the average" is noise, not skill."""
    # Half the outcomes are true; a model saying 0.48 for the falses and 0.52
    # for the trues is a hair better than saying 0.5 — and useless.
    falses = _pairs(MIN_OBSERVATIONS, predicted=0.48, rate=0.0)
    trues = _pairs(MIN_OBSERVATIONS, predicted=0.52, rate=1.0)
    verdict = assess(falses + trues)
    assert verdict["brier"] < verdict["base_brier"], "it does beat the base rate"
    assert 0 < verdict["skill"] < MIN_SKILL
    assert verdict["gates"]["beats_base_rate"] is False
    assert verdict["ready"] is False


def test_a_good_brier_score_does_not_excuse_a_confidently_wrong_band() -> None:
    """Brier conflates discrimination with calibration; the diagram does not."""
    honest = _well_calibrated(MIN_OBSERVATIONS)
    # Plus a band where it says 0.7 and is right only half the time. Enough
    # rows to be judged, few enough that the overall Brier still looks fine.
    overconfident = _pairs(MIN_BIN_OBSERVATIONS * 2, predicted=0.7, rate=0.5)
    verdict = assess(honest + overconfident)
    assert verdict["gates"]["beats_base_rate"] is True
    assert verdict["gates"]["reliable"] is False
    assert verdict["ready"] is False
    bad = next(b for b in verdict["reliability"] if b["lo"] == 0.6)
    assert bad["judged"] is True
    assert bad["gap"] > RELIABILITY_TOLERANCE


def test_a_bin_too_thin_to_judge_cannot_fail_the_gate_but_is_still_shown() -> None:
    honest = _well_calibrated(MIN_OBSERVATIONS)
    stray = _pairs(MIN_BIN_OBSERVATIONS - 1, predicted=0.7, rate=0.0)
    verdict = assess(honest + stray)
    thin = next(b for b in verdict["reliability"] if b["lo"] == 0.6)
    assert thin["judged"] is False
    assert thin["n"] == MIN_BIN_OBSERVATIONS - 1
    assert thin["gap"] is not None, "reported, so the gap in the diagram is visible"
    assert verdict["gates"]["reliable"] is True


def test_no_judgeable_bin_means_unknown_and_unknown_does_not_pass() -> None:
    """Reliability nobody could measure is not reliability."""
    scattered = [(i / 100, i % 2 == 0) for i in range(0, 100, 25)]  # one point per bin
    verdict = assess(scattered)
    assert verdict["max_gap"] is None
    assert verdict["gates"]["reliable"] is False


def test_a_target_that_only_ever_goes_one_way_has_no_skill_to_measure() -> None:
    verdict = assess(_pairs(MIN_OBSERVATIONS, predicted=0.95, rate=1.0))
    assert verdict["base_brier"] == 0.0
    assert verdict["skill"] is None
    assert verdict["gates"]["beats_base_rate"] is False


def test_the_reliability_diagram_bins_cover_the_unit_interval_once() -> None:
    diagram = reliability([(0.0, False), (1.0, True), (0.999, True)])
    assert diagram[0]["lo"] == 0.0
    assert diagram[-1]["hi"] == 1.0
    assert diagram[0]["n"] == 1
    # 1.0 belongs to the top bin, not to a sixth one that does not exist.
    assert diagram[-1]["n"] == 2
    assert sum(b["n"] for b in diagram) == 3


async def test_an_estimate_is_calibrated_only_when_the_full_verdict_says_so(
    db_session: AsyncSession,
) -> None:
    """Counting rows and checking them must not be two different answers."""
    # Enough observations, but every prediction was a coin flip on a target
    # that came true 80% of the time — a model with rows and no skill.
    for i in range(MIN_OBSERVATIONS):
        _, row = await predict_and_log(
            db_session,
            "brian",
            target="t",
            context={"free_minutes": i % 7},
            predictor=Predictor("t"),  # unseen model: predicts 0.5
            now=NOW - timedelta(minutes=i),
        )
        await record_prediction_outcome(
            db_session, "brian", prediction_id=row.id, outcome=(i % 5 != 0), now=NOW
        )
    await db_session.commit()

    estimate, _ = await predict_and_log(
        db_session, "brian", target="t", context={"free_minutes": 3}, now=NOW
    )
    verdict = await calibration(db_session, "brian", "t")
    assert verdict["gates"]["enough_observations"] is True
    assert verdict["ready"] is False
    assert estimate.calibrated is False
    assert estimate.observations == MIN_OBSERVATIONS


def test_the_gate_config_holds_every_threshold_in_one_place() -> None:
    """A threshold at its call site is one nobody can tune."""
    config = GateConfig()
    assert config.min_confidence_sensitive > config.min_confidence
    assert config.per_action_cooldown_minutes > config.global_cooldown_minutes
    assert config.quiet_from == time(23, 0)


def test_the_reason_reported_is_the_one_that_stopped_the_strongest_candidate() -> None:
    """Otherwise "why did you say nothing?" explains a suggestion nobody was near making."""
    action, result = first_allowed(
        [("SURFACE_COMMITMENT", 0.75), ("CHARGE_NOW", 0.10)],
        _input(),
    )
    assert action == DO_NOTHING
    # The commitment nudge came closest and was refused for needing more
    # confidence than an ordinary one — not because the weak candidate was weak.
    assert result.blocked_by == "low_confidence"
    assert "0.80" in result.detail
