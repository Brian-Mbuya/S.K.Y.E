"""Every nudge carries a prediction about itself, and the response scores it.

Before this the predictor had one target — departure — and no data. This is
the loop that lets the policy learn from what Brian does: a shadow
probability written at decision time, ground truth written when he responds
or the work happens, and a day's log that shows silences as decisions.
"""

from __future__ import annotations

import random
from datetime import UTC, datetime, timedelta

from fastapi.testclient import TestClient
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import mint_token
from app.config import get_settings
from app.learning.gates import DO_NOTHING
from app.learning.policy import (
    NUDGE_TARGET,
    Candidate,
    PolicyConfig,
    acted_on,
    decide,
    record_outcome,
    record_response,
)
from app.learning.predictor import calibration
from app.models import Prediction, Recommendation

NOW = datetime(2026, 9, 9, 15, 0, tzinfo=UTC)
LOCAL = datetime(2026, 9, 9, 18, 0)
NO_HOLDOUT = PolicyConfig(holdout_rate=0.0)


async def _spoken(session: AsyncSession, *, day: int = 0) -> Recommendation:
    # One nudge a day: the cooldown gate would silence a second on the same day.
    moment = NOW + timedelta(days=day)
    decision = await decide(
        session,
        "brian",
        candidates=[Candidate("START_PLANNED_BLOCK", 0.9, ["Algorithms due tomorrow"])],
        context={"place": "LIBRARY", "free_minutes": 60, "_fresh": True},
        local_now=LOCAL + timedelta(days=day),
        now=moment,
        policy=NO_HOLDOUT,
    )
    await session.commit()
    assert decision.recommendation_id
    row = await session.get(Recommendation, decision.recommendation_id)
    assert row is not None
    return row


async def test_a_spoken_nudge_is_predicted_before_anyone_responds(
    db_session: AsyncSession,
) -> None:
    row = await _spoken(db_session)
    assert row.prediction_id is not None
    prediction = await db_session.get(Prediction, row.prediction_id)
    assert prediction is not None
    assert prediction.target == NUDGE_TARGET
    assert 0.0 <= prediction.predicted <= 1.0
    assert prediction.outcome is None, "no ground truth yet"
    # The situation, the action and the hour are features; the reducer's
    # private markers are not.
    assert prediction.features["action"] == "START_PLANNED_BLOCK"
    assert prediction.features["hour"] == 18
    assert prediction.features["place"] == "LIBRARY"
    assert "_fresh" not in prediction.features


async def test_a_silence_the_rules_chose_is_not_predicted(db_session: AsyncSession) -> None:
    decision = await decide(
        db_session,
        "brian",
        candidates=[Candidate("START_PLANNED_BLOCK", 0.2, ["weak"])],
        context={},
        local_now=LOCAL,
        now=NOW,
        policy=NO_HOLDOUT,
    )
    assert decision.action == DO_NOTHING
    row = await db_session.get(Recommendation, decision.recommendation_id or "")
    assert row is not None and row.prediction_id is None
    assert (await db_session.execute(select(Prediction))).scalars().all() == []


async def test_a_withheld_nudge_is_predicted_too_because_it_is_the_control(
    db_session: AsyncSession,
) -> None:
    seed = next(s for s in range(1000) if random.Random(s).random() < 0.5)
    decision = await decide(
        db_session,
        "brian",
        candidates=[Candidate("START_PLANNED_BLOCK", 0.9, ["due tomorrow"])],
        context={"place": "LIBRARY"},
        local_now=LOCAL,
        now=NOW,
        policy=PolicyConfig(holdout_rate=0.5),
        rng=random.Random(seed),
    )
    assert decision.action == DO_NOTHING and decision.withheld_action == "START_PLANNED_BLOCK"
    row = await db_session.get(Recommendation, decision.recommendation_id or "")
    assert row is not None and row.prediction_id is not None


async def test_the_response_becomes_the_ground_truth(db_session: AsyncSession) -> None:
    row = await _spoken(db_session)
    await record_response(db_session, "brian", recommendation_id=row.id, response="dismissed")
    await db_session.commit()
    prediction = await db_session.get(Prediction, row.prediction_id or "")
    assert prediction is not None and prediction.outcome is False


async def test_the_work_happening_outranks_a_dismissal(db_session: AsyncSession) -> None:
    """He dismissed the nudge and studied anyway: the nudge was acted on."""
    row = await _spoken(db_session)
    await record_outcome(
        db_session,
        "brian",
        recommendation_id=row.id,
        outcome={"session_completed_minutes": 40},
    )
    await db_session.commit()
    prediction = await db_session.get(Prediction, row.prediction_id or "")
    assert prediction is not None and prediction.outcome is True
    # Ground truth is written once; a later dismissal does not rewrite it.
    await record_response(db_session, "brian", recommendation_id=row.id, response="dismissed")
    await db_session.refresh(prediction)
    assert prediction.outcome is True


def test_what_counts_as_acting() -> None:
    assert acted_on("accepted", {}) is True
    assert acted_on("dismissed", {}) is False
    assert acted_on("ignored", {}) is False
    assert acted_on("stop_this", {}) is False
    assert acted_on(None, {}) is None, "no response and no outcome is not evidence"
    assert acted_on(None, {"went_fine": True}) is None
    assert acted_on("dismissed", {"task_started_within_minutes": 5}) is True


async def test_calibration_counts_only_scored_nudges(db_session: AsyncSession) -> None:
    for day, response in enumerate(("accepted", "dismissed")):
        row = await _spoken(db_session, day=day)
        await record_response(db_session, "brian", recommendation_id=row.id, response=response)
    await _spoken(db_session, day=2)  # unanswered
    await db_session.commit()
    verdict = await calibration(db_session, "brian", NUDGE_TARGET)
    assert verdict["observations"] == 2
    assert verdict["ready"] is False, "two outcomes do not make a calibrated model"


def test_the_days_log_shows_silences_as_decisions(client: TestClient) -> None:
    headers = {"Authorization": f"Bearer {mint_token(get_settings(), subject='brian')}"}
    evaluated = client.post("/learning/evaluate", headers=headers)
    assert evaluated.status_code == 200, evaluated.text
    log = client.get("/learning/log", headers=headers)
    assert log.status_code == 200, log.text
    rows = log.json()
    assert rows, "even a day of silence has rows"
    first = rows[0]
    assert first["action"] == DO_NOTHING
    assert first["spoke"] is False
    assert first["suppressed_by"], "a silence names the gate that produced it"
    assert "predicted" in first and "reasons" in first
