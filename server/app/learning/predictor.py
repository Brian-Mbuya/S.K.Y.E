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

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Prediction

logger = logging.getLogger(__name__)

MODEL_VERSION = "river-logreg-v1"

# Before this many observed outcomes, the model's opinion is not evidence and
# the predictor says so rather than producing a confident number from nothing.
MIN_OBSERVATIONS = 50

try:  # pragma: no cover - exercised by whether the import succeeds
    from river import compose, linear_model, preprocessing

    _RIVER = True
except ImportError:  # pragma: no cover
    _RIVER = False


@dataclass
class Estimate:
    probability: float
    # False until enough outcomes exist to have learned anything. A caller that
    # ignores this is treating a prior as a prediction.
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

    observed = int(
        (
            await session.execute(
                select(func.count(Prediction.id)).where(
                    Prediction.user_id == user_id,
                    Prediction.target == target,
                    Prediction.outcome.is_not(None),
                )
            )
        ).scalar_one()
    )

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
            calibrated=observed >= MIN_OBSERVATIONS and _RIVER,
            model_version=row.model_version,
            observations=observed,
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


async def calibration(session: AsyncSession, user_id: str, target: str) -> dict[str, Any]:
    """How well the shadow predictions have matched reality so far.

    Brier score, because it punishes confident wrongness rather than rewarding
    hedging. This is the number that decides whether the model is ever allowed
    out of shadow mode.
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
    if not rows:
        return {"observations": 0, "brier": None, "base_rate": None, "ready": False}

    brier = sum((r.predicted - (1.0 if r.outcome else 0.0)) ** 2 for r in rows) / len(rows)
    base_rate = sum(1 for r in rows if r.outcome) / len(rows)
    return {
        "observations": len(rows),
        "brier": round(brier, 4),
        "base_rate": round(base_rate, 4),
        # Better than always predicting the base rate, and enough of it to mean
        # something. Until both hold, the model stays in the shadows.
        "ready": len(rows) >= MIN_OBSERVATIONS and brier < base_rate * (1 - base_rate),
        "river_available": _RIVER,
    }
