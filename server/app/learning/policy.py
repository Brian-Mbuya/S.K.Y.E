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

Which is why some of the silence is deliberate. When the gates would let Jarvis
speak, a fixed fraction of the time he does not — the **holdout** — and the row
records what he would have said. Without it every "did the block happen?" label
is contaminated by the nudge that preceded it, and no amount of later modelling
can separate "he studies at 2pm" from "he studies at 2pm when told to". A
propensity that is always 1.0 is a log with no control group.
"""

from __future__ import annotations

import random
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from typing import Any

from sqlalchemy import or_, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.learning.gates import (
    DO_NOTHING,
    SENSITIVE_ACTIONS,
    GateConfig,
    GateInput,
    GateResult,
    first_allowed,
)
from app.learning.predictor import predict_and_log
from app.learning.predictor import record_outcome as record_prediction_outcome
from app.models import Recommendation

# The nudge predictor's target: "will he act on this?" — accepted, or the
# thing happening afterwards. One target for every action, with the action as
# a feature, because one user produces too few outcomes per action to learn
# seven models and the question is the same for all of them.
NUDGE_TARGET = "nudge_acted_on"

# v2: propensities are real. Under v1 every delivered action was logged at 1.0;
# an analysis that mixes the two versions has to know which rows had a control.
POLICY_VERSION = "rules-v2"

# The ``suppressed_by`` value for a nudge withheld at random. Not a gate: the
# gates had already said yes.
HOLDOUT = "holdout"


@dataclass(frozen=True)
class PolicyConfig:
    """The one non-deterministic thing in the policy, and where it is tuned."""

    # When the gates would let Jarvis speak, this often he deliberately does not.
    # 0 disables the holdout (and the log stops having a control group); 1.0 is
    # the policy in shadow mode — it decides, records what it would have said,
    # and never says it.
    holdout_rate: float = 0.15
    # Never withheld for the sake of the log. A money or relationship warning
    # withheld "to see what happens" is a cost with no lesson in it.
    holdout_exempt: frozenset[str] = SENSITIVE_ACTIONS

    def __post_init__(self) -> None:
        if not 0.0 <= self.holdout_rate <= 1.0:
            raise ValueError("holdout_rate must be a probability")


DEFAULT_POLICY = PolicyConfig()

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
    # A phone about to die is the one case where the cooldowns are wrong: the
    # rule that raised the candidate says so, and the gates let it through
    # everything except an explicit "stop".
    urgent: bool = False


@dataclass
class Decision:
    action: str
    propensity: float
    reasons: list[str]
    suppressed_by: str | None
    detail: str
    recommendation_id: str | None = None
    # What the gates approved and the holdout then withheld. The counterfactual
    # the row exists to record; None on every other kind of decision.
    withheld_action: str | None = None

    @property
    def speaks(self) -> bool:
        return self.action != DO_NOTHING


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


async def _history(
    session: AsyncSession, user_id: str, *, days: int = 30, now: datetime
) -> list[tuple[str, datetime, str | None]]:
    """What the gates count as having spoken: delivered rows, and withheld ones.

    A gate-suppressed suggestion never happened to the user and must not cause a
    cooldown. A *withheld* one is different: it is treated exactly as though it
    had been delivered — same cooldowns, same daily cap — so that the silent arm
    mirrors the spoken one in everything but the notification. Otherwise the
    next tick would simply draw again, and the holdout would evaporate to
    ``rate ** ticks`` before the moment had passed.
    """
    rows = (
        (
            await session.execute(
                select(Recommendation)
                .where(
                    Recommendation.user_id == user_id,
                    or_(
                        Recommendation.delivered.is_(True),
                        Recommendation.suppressed_by == HOLDOUT,
                    ),
                    Recommendation.decided_at >= now - timedelta(days=days),
                )
                .order_by(Recommendation.decided_at.desc())
            )
        )
        .scalars()
        .all()
    )
    return [(r.withheld_action or r.action, _as_utc(r.decided_at), r.response) for r in rows]


async def decide(
    session: AsyncSession,
    user_id: str,
    *,
    candidates: list[Candidate],
    context: dict[str, Any],
    local_now: datetime,
    now: datetime | None = None,
    config: GateConfig | None = None,
    policy: PolicyConfig | None = None,
    do_not_disturb: bool = False,
    rng: random.Random | None = None,
) -> Decision:
    """Choose an action — usually silence — and write down why.

    The recommendation row is created whatever is decided. ``delivered`` says
    whether anything reached the user; ``suppressed_by`` says which gate stopped
    it. Most rows will be ``DO_NOTHING``, and that is the system working.

    The holdout is drawn *after* the gates, and only when they said yes. Drawn
    before, the propensity of silence would be tangled up with quiet hours and
    cooldowns, and the log could not say which silences were the experiment.
    """
    moment = _as_utc(now or datetime.now(UTC))
    policy = policy or DEFAULT_POLICY
    history = await _history(session, user_id, now=moment)

    scored = [(c.action, c.confidence, c.urgent) for c in candidates]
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
    # Kept even when withheld: they describe what would have been said, and a
    # counterfactual row without them is not a counterfactual.
    reasons = list(candidate.reasons) if candidate else []

    # The rules are deterministic, so their choice had probability 1. The only
    # chance in the policy is the holdout, and the propensity is the probability
    # of the arm actually taken: 1 - rate for speaking, rate for the withheld
    # silence. It is written at decision time because it cannot be reconstructed.
    propensity = 1.0
    withheld: str | None = None
    if chosen != DO_NOTHING and policy.holdout_rate > 0 and chosen not in policy.holdout_exempt:
        draw = rng.random() if rng is not None else random.random()
        if draw < policy.holdout_rate:
            withheld, chosen = chosen, DO_NOTHING
            propensity = policy.holdout_rate
            result = GateResult(False, HOLDOUT, f"withheld {withheld} so silence has a control")
        else:
            propensity = 1.0 - policy.holdout_rate

    row = Recommendation(
        user_id=user_id,
        policy_version=POLICY_VERSION,
        decided_at=moment,
        context=context,
        candidates=[{"action": c.action, "confidence": round(c.confidence, 4)} for c in candidates],
        action=chosen,
        withheld_action=withheld,
        propensity=propensity,
        reasons=reasons,
        suppressed_by=None if chosen != DO_NOTHING else result.blocked_by,
        delivered=chosen != DO_NOTHING,
    )
    session.add(row)
    await session.flush()

    # Shadow prediction for every nudge the gates approved, whether it was
    # spoken or withheld: the withheld ones are the control group, and a
    # predictor scored only on what was said would learn that nudges work.
    # It is written after the decision, so it cannot have influenced it.
    subject = withheld or (chosen if chosen != DO_NOTHING else None)
    if subject is not None:
        _, prediction = await predict_and_log(
            session,
            user_id,
            target=NUDGE_TARGET,
            context=nudge_features(context, subject, local_now, by_action[subject].confidence),
            now=moment,
        )
        row.prediction_id = prediction.id
        await session.flush()

    return Decision(
        action=chosen,
        propensity=propensity,
        reasons=reasons,
        suppressed_by=row.suppressed_by,
        detail=result.detail,
        recommendation_id=row.id,
        withheld_action=withheld,
    )


def nudge_features(
    context: dict[str, Any], action: str, local_now: datetime, confidence: float
) -> dict[str, Any]:
    """What the predictor may know about a nudge: the situation, the action,
    when it was, and how sure the rules were. Nothing about the outcome."""
    features = {k: v for k, v in context.items() if not k.startswith("_")}
    features.update(
        {
            "action": action,
            "hour": local_now.hour,
            "weekday": local_now.weekday(),
            "confidence": round(confidence, 3),
        }
    )
    return features


def acted_on(response: str | None, outcome: dict[str, Any]) -> bool | None:
    """The prediction's ground truth, or None while nothing is known yet.

    Acting is accepting, or the work happening afterwards; a dismissal with no
    work behind it is a no. Silence from the user is not evidence either way.
    """
    if outcome.get("task_started_within_minutes") is not None:
        return True
    if outcome.get("session_completed_minutes", 0) > 0:
        return True
    if response == "accepted":
        return True
    if response in ("dismissed", "ignored", "stop_this"):
        return False
    return None


async def _score_prediction(
    session: AsyncSession, user_id: str, row: Recommendation, now: datetime | None
) -> None:
    if row.prediction_id is None:
        return
    truth = acted_on(row.response, row.objective_outcome or {})
    if truth is None:
        return
    await record_prediction_outcome(
        session, user_id, prediction_id=row.prediction_id, outcome=truth, now=now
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
    await _score_prediction(session, user_id, row, now)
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
    await _score_prediction(session, user_id, row, None)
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
        return {
            "decisions": 0,
            "silence_rate": None,
            "acceptance_rate": None,
            "withheld": 0,
            "suppressed_by": {},
        }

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
        # The control group. Zero here means the spoken rows have nothing to be
        # compared against, whatever their rewards say.
        "withheld": sum(1 for r in silent if r.suppressed_by == HOLDOUT),
        "acceptance_rate": (
            round(sum(1 for r in answered if r.response == "accepted") / len(answered), 3)
            if answered
            else None
        ),
        "mean_reward": (round(sum(r.reward or 0.0 for r in rows) / len(rows), 3) if rows else None),
        # The most useful breakdown here: why Jarvis kept quiet.
        "suppressed_by": dict(sorted(suppressed.items(), key=lambda kv: kv[1], reverse=True)),
    }
