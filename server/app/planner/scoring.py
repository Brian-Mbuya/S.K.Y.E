"""Priority scoring: six components, each of which can explain itself.

Every component returns a number in [0, 1] and a reason code when it fired
meaningfully. The reasons are what the Today screen shows — deterministically,
without an LLM, because "why is this first?" must render offline and must be the
*actual* arithmetic rather than a plausible sentence generated afterwards.

The scorer is a pure function of a ``Candidate``. It touches no database and no
clock; the caller assembles the facts. That is what makes it testable and what
makes ``planner_runs`` meaningful: the same inputs always produce the same
score, so a logged decision can be replayed.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime

from app.planner.weights import PlannerConfig


@dataclass(frozen=True)
class Candidate:
    """Everything the scorer is allowed to know about one piece of work."""

    task_id: str
    title: str
    kind: str
    remaining_minutes: int
    course_id: str | None = None
    course_code: str | None = None
    topic_id: str | None = None
    topic_name: str | None = None

    due_at: datetime | None = None
    # Percentage of the final grade the assessment behind this task carries.
    assessment_weight: float | None = None
    assessment_title: str | None = None

    # Share of the course's attemptable past-paper marks this topic accounts
    # for, in [0, 1]. None when no verified papers exist for the course — which
    # is different from zero, and is scored as neutral rather than as evidence
    # of unimportance.
    paper_share: float | None = None
    papers_seen: int = 0

    # Verified mastery in [0, 1], with the number of samples behind it.
    mastery: float | None = None
    mastery_samples: int = 0

    days_since_studied: float | None = None
    # Fraction of previously planned blocks for this topic that were skipped.
    historical_risk: float = 0.0
    skipped_count: int = 0

    locked: bool = False


@dataclass
class Score:
    """A priority, its parts, and the reasons worth showing a human."""

    total: float
    components: dict[str, float] = field(default_factory=dict)
    reasons: list[str] = field(default_factory=list)

    def as_dict(self) -> dict[str, object]:
        return {
            "total": round(self.total, 4),
            "components": {k: round(v, 4) for k, v in self.components.items()},
            "reasons": list(self.reasons),
        }


def _clamp(value: float) -> float:
    return max(0.0, min(1.0, value))


def _deadline_urgency(
    candidate: Candidate, now: datetime, config: PlannerConfig
) -> tuple[float, str | None]:
    if candidate.due_at is None:
        # No deadline is not an emergency. It is also not a reason to never do
        # the work, which is what the other five components are for.
        return 0.0, None
    hours = (candidate.due_at - now).total_seconds() / 3600.0
    days = hours / 24.0
    if days <= 0:
        overdue = min(-days, config.scoring.max_overdue_days)
        return 1.0, f"overdue by {overdue:.0f}d" if overdue >= 1 else "due now"
    horizon = config.scoring.urgency_horizon_days
    if days >= horizon:
        return 0.0, None
    # Linear in remaining time, then squared so the last two days pull hard
    # while a fortnight out stays quiet.
    value = _clamp((horizon - days) / horizon) ** 2
    if days < 1:
        return value, f"due in {hours:.0f}h"
    return value, f"due in {days:.0f}d"


def _paper_signal(candidate: Candidate, config: PlannerConfig) -> tuple[float, str | None]:
    if candidate.paper_share is None or candidate.papers_seen == 0:
        # No verified papers for this course. Silence, not zero: scoring an
        # unmeasured topic as worthless would bury every course whose papers
        # have not been ingested yet.
        return 0.0, None
    share = _clamp(candidate.paper_share / config.scoring.paper_signal_saturation)
    if candidate.paper_share >= 0.10:
        pct = candidate.paper_share * 100
        papers = candidate.papers_seen
        noun = "paper" if papers == 1 else "papers"
        return share, f"{pct:.0f}% of marks across {papers} {noun}"
    return share, None


def _mastery_gap(candidate: Candidate, config: PlannerConfig) -> tuple[float, str | None]:
    if candidate.mastery is None or candidate.mastery_samples == 0:
        return 0.0, None
    target = config.scoring.mastery_target
    gap = _clamp((target - candidate.mastery) / target) if target > 0 else 0.0
    # Thin evidence is damped toward neutral rather than believed. Two wrong
    # answers is not proof that a topic is a weakness.
    confidence = _clamp(candidate.mastery_samples / config.scoring.mastery_confidence_samples)
    value = gap * confidence
    if gap >= 0.4 and confidence >= 0.5:
        return value, f"{candidate.mastery * 100:.0f}% correct so far"
    return value, None


def _historical_risk(candidate: Candidate, config: PlannerConfig) -> tuple[float, str | None]:
    value = _clamp(candidate.historical_risk)
    if candidate.skipped_count >= config.soft.skipped_slot_threshold and value >= 0.4:
        # Stated as a fact about the plan, not as an accusation. Repeated skips
        # mean the planner has been wrong about this work, and raising its
        # priority is how it stops being wrong.
        return value, f"planned and not done {candidate.skipped_count}×"
    return value, None


def _revision_overdue(candidate: Candidate, config: PlannerConfig) -> tuple[float, str | None]:
    if candidate.days_since_studied is None:
        # Never studied. Treated as fully overdue, because "not started" is the
        # most overdue a topic can be.
        if candidate.topic_id is not None:
            return 1.0, "not studied yet"
        return 0.0, None
    days = candidate.days_since_studied
    value = _clamp(days / config.scoring.revision_saturation_days)
    if days >= 7:
        return value, f"last studied {days:.0f}d ago"
    return value, None


def _assessment_weight(candidate: Candidate) -> tuple[float, str | None]:
    if candidate.assessment_weight is None:
        return 0.0, None
    # Weights are percentages of the final grade; 40% of a unit is about as
    # heavy as a single assessment gets, so that is where this saturates.
    value = _clamp(candidate.assessment_weight / 40.0)
    if candidate.assessment_weight >= 15:
        return value, f"worth {candidate.assessment_weight:.0f}% of the unit"
    return value, None


def score(candidate: Candidate, *, now: datetime, config: PlannerConfig) -> Score:
    """Weighted sum of the six components, with the reasons that earned it."""
    weights = config.priority
    parts: list[tuple[str, float, float, str | None]] = []

    urgency, urgency_reason = _deadline_urgency(candidate, now, config)
    parts.append(("deadline_urgency", weights.deadline_urgency, urgency, urgency_reason))

    paper, paper_reason = _paper_signal(candidate, config)
    parts.append(("paper_signal", weights.paper_signal, paper, paper_reason))

    gap, gap_reason = _mastery_gap(candidate, config)
    parts.append(("mastery_gap", weights.mastery_gap, gap, gap_reason))

    risk, risk_reason = _historical_risk(candidate, config)
    parts.append(("historical_risk", weights.historical_risk, risk, risk_reason))

    overdue, overdue_reason = _revision_overdue(candidate, config)
    parts.append(("revision_overdue", weights.revision_overdue, overdue, overdue_reason))

    assessment, assessment_reason = _assessment_weight(candidate)
    parts.append(("assessment_weight", weights.assessment_weight, assessment, assessment_reason))

    components: dict[str, float] = {}
    reasons: list[str] = []
    total = 0.0
    # Reasons are ordered by how much each component actually contributed, so
    # the first line of "why" is the thing that really drove the decision.
    contributions: list[tuple[float, str]] = []
    for name, weight, value, reason in parts:
        components[name] = value
        contribution = weight * value
        total += contribution
        if reason:
            contributions.append((contribution, reason))

    for _, reason in sorted(contributions, key=lambda pair: pair[0], reverse=True):
        reasons.append(reason)

    if not reasons:
        # Nothing fired, so the honest explanation is that there is nothing to
        # go on — not a manufactured justification. The block is still worth
        # scheduling; it is simply the lowest-priority thing in the day, and the
        # user can see exactly why.
        missing = []
        if candidate.due_at is None:
            missing.append("no deadline")
        if candidate.paper_share is None or candidate.papers_seen == 0:
            missing.append("no past papers analysed")
        if candidate.topic_id is None:
            missing.append("not linked to a topic")
        reasons.append(
            "low priority — " + ", ".join(missing) if missing else "no ranking signal yet"
        )

    return Score(total=_clamp(total), components=components, reasons=reasons)
