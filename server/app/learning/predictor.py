"""Online prediction, in shadow mode.

River learns one observation at a time, which is the right shape for a life:
behaviour arrives as a stream and Brian-at-22 will not behave like Brian-at-21.
But a model that has never been evaluated must not drive an interruption, so
this runs **shadow-only** — it predicts, the prediction is logged, and the
outcome is recorded when it is observed. Nothing it says reaches the user until
the log says it is calibrated.

The import is optional on purpose. River is a real dependency and the Dell runs
one process; if it is not installed the predictor degrades to a deterministic
prior rather than taking the server down. A missing model is a missing opinion,
not an outage.
"""

from __future__ import annotations

import logging
from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Prediction

logger = logging.getLogger(__name__)

MODEL_VERSION = "river-logreg-v1"

# Before this many observed outcomes, the model's opinion is not evidence and
# the predictor says so rather than producing a confident number from nothing.
MIN_OBSERVATIONS = 50

# Beating the base rate is not enough: with one user and a few dozen outcomes,
# "slightly better than always guessing the average" is noise. The Brier skill
# score (1 - brier / base_brier) has to clear this margin.
MIN_SKILL = 0.10

# Brier conflates discrimination with calibration, so a good score can hide a
# model that is confidently wrong in one band and lucky in another. The
# reliability diagram checks each band separately: predicted probability
# against observed frequency, in a handful of wide bins because there is not
# enough data for narrow ones. Every bin with enough points has to be within
# this of the truth.
RELIABILITY_TOLERANCE = 0.10
RELIABILITY_BINS = 5
# A bin with fewer points than this is not judged — its frequency is noise.
MIN_BIN_OBSERVATIONS = 5

try:  # pragma: no cover - exercised by whether the import succeeds
    from river import compose, linear_model, preprocessing

    _RIVER = True
except ImportError:  # pragma: no cover
    _RIVER = False


@dataclass
class Estimate:
    probability: float
    # False until ``calibration()`` says the model has earned it: enough
    # outcomes, a real margin over the base rate, and a reliability diagram that
    # holds up. A caller that ignores this is treating a prior as a prediction.
    calibrated: bool
    model_version: str
    observations: int


def _new_model() -> Any:
    """A small logistic model over scaled features. Deliberately unremarkable."""
    return compose.Pipeline(preprocessing.StandardScaler(), linear_model.LogisticRegression())


class Predictor:
    """One target, learned incrementally. Held in memory; rebuilt from the log.

    Not persisted as a binary blob: the rows in ``predictions`` are the durable
    thing, and a model that can only be restored from a pickle is a model whose
    training set nobody can inspect.
    """

    def __init__(self, target: str) -> None:
        self.target = target
        self._model = _new_model() if _RIVER else None
        self._seen = 0

    def learn(self, features: dict[str, float], outcome: bool) -> None:
        if self._model is None:
            return
        self._model.learn_one(features, bool(outcome))
        self._seen += 1

    def predict(self, features: dict[str, float]) -> float:
        if self._model is None or self._seen == 0:
            # No opinion. A coin flip is the honest output of a model that has
            # seen nothing, and the caller is told it is uncalibrated.
            return 0.5
        proba = self._model.predict_proba_one(features)
        return float(proba.get(True, 0.5))

    @property
    def observations(self) -> int:
        return self._seen


def numeric_features(context: dict[str, Any]) -> dict[str, float]:
    """The numeric slice of a context. Tokens are one-hot; anything else is dropped.

    Dropping rather than coercing: a feature nobody thought about should have no
    influence, and silently turning a string into a hash would give it one.
    """
    out: dict[str, float] = {}
    for key, value in context.items():
        if key.startswith("_"):
            continue
        if isinstance(value, bool):
            out[key] = 1.0 if value else 0.0
        elif isinstance(value, int | float):
            out[key] = float(value)
        elif isinstance(value, str) and len(value) <= 32:
            out[f"{key}={value}"] = 1.0
    return out


async def train_from_log(session: AsyncSession, user_id: str, target: str) -> Predictor:
    """Rebuild a predictor from every observed outcome, oldest first.

    Replaying the log is how the model stays inspectable: the training set is a
    table anyone can query, not a file nobody can read.
    """
    predictor = Predictor(target)
    rows = (
        (
            await session.execute(
                select(Prediction)
                .where(
                    Prediction.user_id == user_id,
                    Prediction.target == target,
                    Prediction.outcome.is_not(None),
                )
                .order_by(Prediction.predicted_at.asc())
            )
        )
        .scalars()
        .all()
    )
    for row in rows:
        predictor.learn(numeric_features(row.features or {}), bool(row.outcome))
    return predictor


async def predict_and_log(
    session: AsyncSession,
    user_id: str,
    *,
    target: str,
    context: dict[str, Any],
    predictor: Predictor | None = None,
    now: datetime | None = None,
) -> tuple[Estimate, Prediction]:
    """Make a shadow prediction and write it down before anything acts on it."""
    moment = (now or datetime.now(UTC)).astimezone(UTC)
    model = predictor or await train_from_log(session, user_id, target)
    features = numeric_features(context)
    probability = model.predict(features)

    # The same verdict ``/learning/calibration`` gives. Two definitions of
    # "calibrated" — one counting rows, one checking them — would let a caller
    # act on the weaker one.
    verdict = await calibration(session, user_id, target)

    row = Prediction(
        user_id=user_id,
        target=target,
        model_version=MODEL_VERSION if _RIVER else "prior-only",
        features=context,
        predicted=probability,
        predicted_at=moment,
    )
    session.add(row)
    await session.flush()

    return (
        Estimate(
            probability=probability,
            calibrated=bool(verdict["ready"]),
            model_version=row.model_version,
            observations=int(verdict["observations"]),
        ),
        row,
    )


async def record_outcome(
    session: AsyncSession,
    user_id: str,
    *,
    prediction_id: str,
    outcome: bool,
    now: datetime | None = None,
) -> Prediction | None:
    """What actually happened. Written once, by whatever observed it."""
    row = await session.get(Prediction, prediction_id)
    if row is None or row.user_id != user_id or row.outcome is not None:
        return None
    row.outcome = outcome
    row.observed_at = (now or datetime.now(UTC)).astimezone(UTC)
    await session.flush()
    return row


def reliability(pairs: list[tuple[float, bool]]) -> list[dict[str, Any]]:
    """The reliability diagram as rows: what was predicted against what happened.

    ``judged`` is False for a bin too thin to say anything about; it is reported
    so the gaps in the diagram are visible, but it cannot fail the gate.
    """
    width = 1.0 / RELIABILITY_BINS
    bins: list[list[tuple[float, bool]]] = [[] for _ in range(RELIABILITY_BINS)]
    for predicted, outcome in pairs:
        index = min(int(predicted / width), RELIABILITY_BINS - 1)
        bins[index].append((predicted, outcome))

    out: list[dict[str, Any]] = []
    for index, members in enumerate(bins):
        row: dict[str, Any] = {
            "lo": round(index * width, 2),
            "hi": round((index + 1) * width, 2),
            "n": len(members),
            "predicted": None,
            "observed": None,
            "gap": None,
            "judged": len(members) >= MIN_BIN_OBSERVATIONS,
        }
        if members:
            mean_predicted = sum(p for p, _ in members) / len(members)
            observed = sum(1 for _, o in members if o) / len(members)
            row["predicted"] = round(mean_predicted, 4)
            row["observed"] = round(observed, 4)
            row["gap"] = round(abs(mean_predicted - observed), 4)
        out.append(row)
    return out


def assess(pairs: list[tuple[float, bool]]) -> dict[str, Any]:
    """The verdict on a set of (predicted, outcome) pairs. Pure, so it is testable.

    Three named gates, all of which have to hold. Each is reported separately
    because "not ready" on its own is a mood; "not ready: unreliable in the
    0.6–0.8 band" is something a person can look at.
    """
    if not pairs:
        return {
            "observations": 0,
            "brier": None,
            "base_rate": None,
            "base_brier": None,
            "skill": None,
            "max_gap": None,
            "reliability": [],
            "gates": {"enough_observations": False, "beats_base_rate": False, "reliable": False},
            "ready": False,
        }

    n = len(pairs)
    brier = sum((p - (1.0 if o else 0.0)) ** 2 for p, o in pairs) / n
    base_rate = sum(1 for _, o in pairs if o) / n
    # The Brier score of always predicting the base rate. Zero when every
    # outcome was the same — and a target that only ever goes one way has
    # nothing to learn and no skill to measure.
    base_brier = base_rate * (1.0 - base_rate)
    skill = (1.0 - brier / base_brier) if base_brier > 0 else None

    diagram = reliability(pairs)
    judged = [b["gap"] for b in diagram if b["judged"]]
    # No bin thick enough to judge is not "reliable by default"; it is unknown,
    # and unknown does not pass.
    max_gap = max(judged) if judged else None

    gates = {
        "enough_observations": n >= MIN_OBSERVATIONS,
        "beats_base_rate": skill is not None and skill >= MIN_SKILL,
        "reliable": max_gap is not None and max_gap <= RELIABILITY_TOLERANCE,
    }
    return {
        "observations": n,
        "brier": round(brier, 4),
        "base_rate": round(base_rate, 4),
        "base_brier": round(base_brier, 4),
        "skill": round(skill, 4) if skill is not None else None,
        "max_gap": round(max_gap, 4) if max_gap is not None else None,
        "reliability": diagram,
        "gates": gates,
        "ready": all(gates.values()),
    }


async def calibration(session: AsyncSession, user_id: str, target: str) -> dict[str, Any]:
    """How well the shadow predictions have matched reality so far.

    Brier score, because it punishes confident wrongness rather than rewarding
    hedging — but with a margin over the base rate and a reliability check,
    because a Brier score alone can be beaten by luck at this sample size. This
    is what decides whether the model is ever allowed out of shadow mode.
    """
    rows = (
        (
            await session.execute(
                select(Prediction).where(
                    Prediction.user_id == user_id,
                    Prediction.target == target,
                    Prediction.outcome.is_not(None),
                )
            )
        )
        .scalars()
        .all()
    )
    verdict = assess([(float(r.predicted), bool(r.outcome)) for r in rows])
    verdict["river_available"] = _RIVER
    # Without the library there is no model, only the prior, and a prior is
    # never allowed out of the shadows however the numbers look.
    verdict["ready"] = bool(verdict["ready"] and _RIVER)
    return verdict
