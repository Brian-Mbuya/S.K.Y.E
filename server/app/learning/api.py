"""Learning endpoints: evaluations in, feedback in, statistics out.

``/evaluate`` is the one endpoint that can produce a notification, and it takes
no context from the caller. It reads the situation the phone already ingested
through the consent boundary, so there is no request body that can invent a
place, a distraction or an urgency — the client can ask Jarvis to *think*, never
what to think. Everything else here records what the user did about a suggestion
or reports how the policy is behaving.
"""

from __future__ import annotations

from datetime import UTC, date, datetime, time, timedelta
from typing import Annotated, Any

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.config import get_settings
from app.db import get_session
from app.learning import mobility
from app.learning.gates import ACTIONS, DEFAULT
from app.learning.policy import (
    PolicyConfig,
    acceptance_stats,
    record_outcome,
    record_response,
)
from app.learning.predictor import calibration
from app.learning.tick import run_once
from app.notifications.fcm import get_fcm_sender

router = APIRouter(prefix="/learning", tags=["learning"])

UserId = Annotated[str, Depends(get_current_user_id)]
Db = Annotated[AsyncSession, Depends(get_session)]


@router.post("/evaluate")
async def evaluate_now(user_id: UserId, session: Db) -> dict[str, Any]:
    """Ask whether there is anything worth saying right now. Usually there is not.

    Takes no body. The situation comes from the ingested context, and the answer
    is almost always ``DO_NOTHING`` with the gate that produced it named — which
    is the response worth reading, not a failure to find something.
    """
    settings = get_settings()
    decision = await run_once(
        session,
        get_fcm_sender(settings),
        user_id,
        policy=PolicyConfig(holdout_rate=settings.proactive_holdout_rate),
    )
    await session.commit()
    return decision


class FeedbackIn(BaseModel):
    response: str
    objective_outcome: dict[str, Any] = Field(default_factory=dict)


@router.post("/recommendations/{recommendation_id}/feedback")
async def feedback(
    recommendation_id: str, payload: FeedbackIn, user_id: UserId, session: Db
) -> dict[str, Any]:
    """What the user did about a suggestion. `stop_this` is an instruction, not a rating."""
    try:
        row = await record_response(
            session, user_id, recommendation_id=recommendation_id, response=payload.response
        )
    except ValueError as exc:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_ENTITY, str(exc)) from exc
    if row is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "No such recommendation.")
    if payload.objective_outcome:
        await record_outcome(
            session,
            user_id,
            recommendation_id=recommendation_id,
            outcome=payload.objective_outcome,
        )
    await session.commit()
    return {"id": row.id, "response": row.response, "reward": row.reward}


@router.get("/log")
async def log(
    user_id: UserId,
    session: Db,
    day: date | None = None,
    limit: int = 50,
) -> list[dict[str, Any]]:
    """What Jarvis did on a day, DO_NOTHING rows included.

    The screen that shows this is how a quiet day reads as a decision rather
    than a crash: each silence names the gate that produced it, each nudge
    its reasons and what came of it, and — once there is one — the
    probability the predictor gave it.
    """
    from zoneinfo import ZoneInfo

    from app.memory.recall import user_timezone
    from app.models import Prediction, Recommendation

    zone = ZoneInfo(await user_timezone(session, user_id))
    target = day or datetime.now(UTC).astimezone(zone).date()
    start = datetime.combine(target, time.min, tzinfo=zone).astimezone(UTC)
    end = start + timedelta(days=1)
    rows = (
        (
            await session.execute(
                select(Recommendation)
                .where(
                    Recommendation.user_id == user_id,
                    Recommendation.decided_at >= start,
                    Recommendation.decided_at < end,
                )
                .order_by(Recommendation.decided_at.desc())
                .limit(max(1, min(limit, 500)))
            )
        )
        .scalars()
        .all()
    )
    prediction_ids = [r.prediction_id for r in rows if r.prediction_id]
    predicted: dict[str, float] = {}
    if prediction_ids:
        for p in (
            (await session.execute(select(Prediction).where(Prediction.id.in_(prediction_ids))))
            .scalars()
            .all()
        ):
            predicted[p.id] = round(p.predicted, 3)
    return [
        {
            "id": r.id,
            "at": r.decided_at.astimezone(zone).isoformat(),
            "action": r.action,
            "withheld_action": r.withheld_action,
            "spoke": r.delivered,
            "suppressed_by": r.suppressed_by,
            "reasons": list(r.reasons or []),
            "response": r.response,
            "reward": r.reward,
            "predicted": predicted.get(r.prediction_id or ""),
        }
        for r in rows
    ]


@router.get("/stats")
async def stats(user_id: UserId, session: Db, days: int = 30) -> dict[str, Any]:
    """How the policy is behaving. `silence_rate` is the headline."""
    return {
        "policy": await acceptance_stats(session, user_id, days=days),
        "actions": list(ACTIONS),
        "thresholds": {
            "min_confidence": DEFAULT.min_confidence,
            "min_confidence_sensitive": DEFAULT.min_confidence_sensitive,
            "max_per_day": DEFAULT.max_per_day,
            "holdout_rate": get_settings().proactive_holdout_rate,
            # The settings sheet shows these; the phone never sets them.
            "quiet_from": DEFAULT.quiet_from.strftime("%H:%M"),
            "quiet_until": DEFAULT.quiet_until.strftime("%H:%M"),
        },
    }


@router.get("/calibration/{target}")
async def model_calibration(target: str, user_id: UserId, session: Db) -> dict[str, Any]:
    """Whether the shadow model has earned the right to influence anything yet."""
    return await calibration(session, user_id, target)


@router.get("/mobility")
async def mobility_report(user_id: UserId, session: Db) -> dict[str, Any]:
    """Next place against its baseline, and the departure hazard's calibration.

    Both shadow-only. The table is printed in full because a model at this
    sample size should be one a person can read and argue with.
    """
    return await mobility.report(session, user_id)
