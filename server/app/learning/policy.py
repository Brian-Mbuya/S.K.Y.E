"""Deciding whether to say anything, and recording the decision either way.

The order is the design: **deterministic planner → candidate actions → gates →
policy → log**. The planner owns the clock (N6); the learned parts only ever
choose among actions the deterministic layer already proposed, and the gates
have already thrown most of them out.

Two things this module refuses to do.

It does not let a prediction become an interruption. Predicting that Brian is
about to open TikTok is not a reason to say so — he may be finished, or tired,
or have deliberately scheduled the break. Prediction and intervention are
separate decisions and this module only makes the second one.

And it does not learn from what it cannot see. Every decision is logged
including ``DO_NOTHING``, with the gate that suppressed it and the propensity
the policy assigned. A system that only records the times it spoke has no
evidence that silence was ever right, and will drift toward speaking more
because that is the only outcome it can measure.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.learning.gates import (
    DO_NOTHING,
    GateConfig,
    GateInput,
    first_allowed,
)
from app.models import Recommendation

POLICY_VERSION = "rules-v1"

# How the response maps to reward. Deliberately not "did they tap it": a tapped
# notification that changed nothing is not a success, and optimising for taps
# is how an assistant learns to write clickbait.
RESPONSE_REWARD = {
    "accepted": 1.0,
    "ignored": -0.2,
    "dismissed": -0.5,
    "stop_this": -3.0,
}
# Doing the thing afterwards is worth more than saying yes to it.
OUTCOME_BONUS = 0.5
# Staying quiet and having the day go fine is evidence *for* silence, and has
# to be worth something or the policy can only learn by talking.
SILENCE_REWARD = 0.1


@dataclass
class Candidate:
    action: str
    confidence: float
    reasons: list[str]


@dataclass
class Decision:
    action: str
    propensity: float
    reasons: list[str]
    suppressed_by: str | None
    detail: str
    recommendation_id: str | None = None

    @property
    def speaks(self) -> bool:
        return self.action != DO_NOTHING


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


async def _history(
    session: AsyncSession, user_id: str, *, days: int = 30, now: datetime
) -> list[tuple[str, datetime, str | None]]:
    """Delivered recommendations only. A suppressed one never happened to the user."""
    rows = (
        (
            await session.execute(
                select(Recommendation)
                .where(
                    Recommendation.user_id == user_id,
                    Recommendation.delivered.is_(True),
                    Recommendation.decided_at >= now - timedelta(days=days),
                )
                .order_by(Recommendation.decided_at.desc())
            )
        )
        .scalars()
        .all()
    )
    return [(r.action, _as_utc(r.decided_at), r.response) for r in rows]


async def decide(
    session: AsyncSession,
    user_id: str,
    *,
    candidates: list[Candidate],
    context: dict[str, Any],
    local_now: datetime,
    now: datetime | None = None,
    config: GateConfig | None = None,
    do_not_disturb: bool = False,
) -> Decision:
    """Choose an action — usually silence — and write down why.

    The recommendation row is created whatever is decided. ``delivered`` says
    whether anything reached the user; ``suppressed_by`` says which gate stopped
    it. Most rows will be ``DO_NOTHING``, and that is the system working.
    """
    moment = _as_utc(now or datetime.now(UTC))
    history = await _history(session, user_id, now=moment)

    scored = [(c.action, c.confidence) for c in candidates]
    by_action = {c.action: c for c in candidates}
    chosen, result = first_allowed(
        scored,
        GateInput(
            action=DO_NOTHING,
            confidence=0.0,
            now=moment,
            local_now=local_now,
            context=context,
            history=history,
            do_not_disturb=do_not_disturb,
        ),
        config=config or GateConfig(),
    )

    candidate = by_action.get(chosen)
    reasons = list(candidate.reasons) if candidate else []
    # Rules are deterministic, so the action taken had probability 1. Recorded
    # anyway: when a bandit replaces this, the log has to already carry the
    # column, and a propensity nobody wrote down cannot be reconstructed.
    propensity = 1.0

    row = Recommendation(
        user_id=user_id,
        policy_version=POLICY_VERSION,
        decided_at=moment,
        context=context,
        candidates=[{"action": c.action, "confidence": round(c.confidence, 4)} for c in candidates],
        action=chosen,
        propensity=propensity,
        reasons=reasons,
        suppressed_by=None if chosen != DO_NOTHING else result.blocked_by,
        delivered=chosen != DO_NOTHING,
    )
    session.add(row)
    await session.flush()

    return Decision(
        action=chosen,
        propensity=propensity,
        reasons=reasons,
        suppressed_by=row.suppressed_by,
        detail=result.detail,
        recommendation_id=row.id,
    )


async def record_response(
    session: AsyncSession,
    user_id: str,
    *,
    recommendation_id: str,
    response: str,
    now: datetime | None = None,
) -> Recommendation | None:
    """What the user did about it. Never inferred, only reported."""
    row = await session.get(Recommendation, recommendation_id)
    if row is None or row.user_id != user_id:
        return None
    if response not in RESPONSE_REWARD:
        raise ValueError(f"response must be one of {', '.join(RESPONSE_REWARD)}")
    row.response = response
    row.responded_at = _as_utc(now or datetime.now(UTC))
    row.reward = compute_reward(response, row.objective_outcome or {})
    await session.flush()
    return row


async def record_outcome(
    session: AsyncSession,
    user_id: str,
    *,
    recommendation_id: str,
    outcome: dict[str, Any],
) -> Recommendation | None:
    """What happened afterwards, independent of what was tapped."""
    row = await session.get(Recommendation, recommendation_id)
    if row is None or row.user_id != user_id:
        return None
    row.objective_outcome = outcome
    row.reward = compute_reward(row.response, outcome)
    await session.flush()
    return row


def compute_reward(response: str | None, outcome: dict[str, Any]) -> float:
    """Reward from what actually happened, not from engagement.

    "Notification tapped" is the metric that teaches an assistant to be
    annoying. What counts is whether the work got done — and, for the times it
    said nothing, whether the day went fine without it.
    """
    if response is None:
        # No response recorded yet. Silence that preceded a good outcome still
        # earns a little, so the policy has evidence for not speaking.
        return SILENCE_REWARD if outcome.get("went_fine") else 0.0
    reward = RESPONSE_REWARD.get(response, 0.0)
    if outcome.get("task_started_within_minutes") is not None:
        reward += OUTCOME_BONUS
    if outcome.get("session_completed_minutes", 0) > 0:
        reward += OUTCOME_BONUS
    return round(reward, 3)


async def acceptance_stats(
    session: AsyncSession, user_id: str, *, days: int = 30, now: datetime | None = None
) -> dict[str, Any]:
    """How the policy is doing, including how often it stayed quiet and why.

    ``silence_rate`` is the headline. An ambient assistant that speaks on most
    evaluations is not ambient, it is a notification machine.
    """
    moment = _as_utc(now or datetime.now(UTC))
    rows = (
        (
            await session.execute(
                select(Recommendation).where(
                    Recommendation.user_id == user_id,
                    Recommendation.decided_at >= moment - timedelta(days=days),
                )
            )
        )
        .scalars()
        .all()
    )
    if not rows:
        return {"decisions": 0, "silence_rate": None, "acceptance_rate": None, "suppressed_by": {}}

    silent = [r for r in rows if r.action == DO_NOTHING]
    spoken = [r for r in rows if r.action != DO_NOTHING]
    answered = [r for r in spoken if r.response is not None]
    suppressed: dict[str, int] = {}
    for row in silent:
        key = row.suppressed_by or "no_candidate_scored_high_enough"
        suppressed[key] = suppressed.get(key, 0) + 1

    return {
        "decisions": len(rows),
        "silence_rate": round(len(silent) / len(rows), 3),
        "spoken": len(spoken),
        "acceptance_rate": (
            round(sum(1 for r in answered if r.response == "accepted") / len(answered), 3)
            if answered
            else None
        ),
        "mean_reward": (round(sum(r.reward or 0.0 for r in rows) / len(rows), 3) if rows else None),
        # The most useful breakdown here: why Jarvis kept quiet.
        "suppressed_by": dict(sorted(suppressed.items(), key=lambda kv: kv[1], reverse=True)),
    }
