"""Prediction, and the decision not to act on it.

The property this suite defends is the one that separates an ambient assistant
from a notification machine: **silence is the default, and it has to survive
contact with a confident model.** Every gate is a named Python rule that runs
before anything is predicted, so when Jarvis says nothing there is a column
saying why.
"""

from __future__ import annotations

from datetime import UTC, datetime, time, timedelta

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
    Candidate,
    acceptance_stats,
    compute_reward,
    decide,
    record_outcome,
    record_response,
)
from app.learning.predictor import (
    MIN_OBSERVATIONS,
    Predictor,
    calibration,
    numeric_features,
    predict_and_log,
    train_from_log,
)
from app.learning.predictor import (
    record_outcome as record_prediction_outcome,
)
from app.models import Prediction, Recommendation

NOW = datetime(2026, 9, 9, 15, 0, tzinfo=UTC)
LOCAL = datetime(2026, 9, 9, 18, 0)  # 18:00 local — well inside waking hours


def _input(action: str = "START_PLANNED_BLOCK", confidence: float = 0.9, **kwargs) -> GateInput:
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
    ordinary = check(_input(action="START_PLANNED_BLOCK", confidence=0.7))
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
    history = [("START_PLANNED_BLOCK", NOW - timedelta(hours=2), None)]
    assert check(_input(history=history)).blocked_by == "repeat_cooldown"


def test_a_daily_ceiling_holds_whatever_the_policy_thinks() -> None:
    history = [(f"ACTION_{i}", NOW - timedelta(minutes=10 * i + 200), None) for i in range(4)]
    assert check(_input(history=history)).blocked_by == "daily_cap"


def test_repeated_dismissals_back_the_suggestion_off() -> None:
    history = [
        ("START_PLANNED_BLOCK", NOW - timedelta(hours=10), "dismissed"),
        ("START_PLANNED_BLOCK", NOW - timedelta(hours=20), "dismissed"),
    ]
    assert check(_input(history=history)).blocked_by == "dismissed_repeatedly"


def test_stop_this_outranks_any_amount_of_confidence() -> None:
    """An instruction, not a signal. It lasts a month and nothing overrides it."""
    history = [("START_PLANNED_BLOCK", NOW - timedelta(days=10), "stop_this")]
    result = check(_input(confidence=0.99, history=history))
    assert result.blocked_by == "user_said_stop"


def test_the_best_allowed_candidate_wins_and_the_rest_fall_through_to_silence() -> None:
    history = [("START_PLANNED_BLOCK", NOW - timedelta(hours=1), None)]
    action, _ = first_allowed(
        [("START_PLANNED_BLOCK", 0.95), ("REVIEW_BEFORE_CLASS", 0.80)],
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
        candidates=[Candidate("START_PLANNED_BLOCK", 0.2, ["deadline tomorrow"])],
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
    assert row.candidates[0]["action"] == "START_PLANNED_BLOCK"


async def test_a_delivered_decision_carries_its_reasons_and_propensity(
    db_session: AsyncSession,
) -> None:
    decision = await decide(
        db_session,
        "brian",
        candidates=[Candidate("START_PLANNED_BLOCK", 0.9, ["Algorithms due tomorrow"])],
        context={"place": "LIBRARY", "free_minutes": 60},
        local_now=LOCAL,
        now=NOW,
    )
    await db_session.commit()

    assert decision.action == "START_PLANNED_BLOCK"
    assert decision.reasons == ["Algorithms due tomorrow"]
    row = (await db_session.execute(select(Recommendation))).scalars().one()
    assert row.delivered is True
    assert row.suppressed_by is None
    # Deterministic now, but recorded so a bandit can use the history later. A
    # propensity nobody wrote down cannot be reconstructed.
    assert row.propensity == 1.0


async def test_the_history_the_gates_see_is_only_what_reached_the_user(
    db_session: AsyncSession,
) -> None:
    """A suppressed suggestion never happened, so it must not cause a cooldown."""
    await decide(
        db_session,
        "brian",
        candidates=[Candidate("START_PLANNED_BLOCK", 0.1, [])],
        context={},
        local_now=LOCAL,
        now=NOW - timedelta(minutes=5),
    )
    await db_session.commit()

    decision = await decide(
        db_session,
        "brian",
        candidates=[Candidate("START_PLANNED_BLOCK", 0.9, ["now it matters"])],
        context={},
        local_now=LOCAL,
        now=NOW,
    )
    await db_session.commit()
    assert decision.action == "START_PLANNED_BLOCK"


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
        candidates=[Candidate("START_PLANNED_BLOCK", 0.9, ["due tomorrow"])],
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
        candidates=[Candidate("START_PLANNED_BLOCK", 0.9, [])],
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
            candidates=[Candidate("START_PLANNED_BLOCK", 0.1, [])],
            context={},
            local_now=LOCAL,
            now=NOW - timedelta(hours=i),
        )
    await decide(
        db_session,
        "brian",
        candidates=[Candidate("REVIEW_BEFORE_CLASS", 0.95, ["class in 40 minutes"])],
        context={},
        local_now=LOCAL,
        now=NOW,
    )
    await db_session.commit()

    stats = await acceptance_stats(db_session, "brian", now=NOW)
    assert stats["decisions"] == 9
    assert stats["silence_rate"] == pytest.approx(8 / 9, abs=0.01)
    assert stats["suppressed_by"]["low_confidence"] == 8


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
    assert empty == {"observations": 0, "brier": None, "base_rate": None, "ready": False}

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


def test_the_gate_config_holds_every_threshold_in_one_place() -> None:
    """A threshold at its call site is one nobody can tune."""
    config = GateConfig()
    assert config.min_confidence_sensitive > config.min_confidence
    assert config.per_action_cooldown_minutes > config.global_cooldown_minutes
    assert config.quiet_from == time(22, 30)


def test_the_reason_reported_is_the_one_that_stopped_the_strongest_candidate() -> None:
    """Otherwise "why did you say nothing?" explains a suggestion nobody was near making."""
    action, result = first_allowed(
        [("SURFACE_COMMITMENT", 0.75), ("START_PLANNED_BLOCK", 0.10)],
        _input(),
    )
    assert action == DO_NOTHING
    # The commitment nudge came closest and was refused for needing more
    # confidence than an ordinary one — not because the weak candidate was weak.
    assert result.blocked_by == "low_confidence"
    assert "0.80" in result.detail
