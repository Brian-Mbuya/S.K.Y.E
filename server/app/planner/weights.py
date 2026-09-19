"""Every number the planner uses, in one place.

These are **starting parameters, not truth**. They were chosen by argument, not
by evidence, and the only reason they are defensible is that every run records
the inputs and the component scores they produced (``planner_runs``), so they
can be tuned against what actually happened rather than against how they feel.

Nothing here may be scattered into the scoring code. A weight that lives at its
call site is a weight nobody can tune, and a change nobody can attribute.

``WEIGHTS_VERSION`` is stamped on every run. Change a number, bump the version —
otherwise two runs under different weights compare as though they were the same
experiment.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import time

WEIGHTS_VERSION = "p7-v2"  # v2: due reviews became a candidate kind


@dataclass(frozen=True)
class PriorityWeights:
    """The six components of ``priority``, from ROADMAP Phase 7.

    They sum to 1.0, so a score is always in [0, 1] and a component's weight is
    directly readable as "how much of the decision this was allowed to be".
    """

    deadline_urgency: float = 0.28
    paper_signal: float = 0.20
    mastery_gap: float = 0.18
    historical_risk: float = 0.12
    revision_overdue: float = 0.12
    assessment_weight: float = 0.10

    def total(self) -> float:
        return (
            self.deadline_urgency
            + self.paper_signal
            + self.mastery_gap
            + self.historical_risk
            + self.revision_overdue
            + self.assessment_weight
        )


@dataclass(frozen=True)
class DayShape:
    """What a day looks like before any studying is placed in it."""

    # Sleep is carved out first and is not negotiable by the planner. Local
    # wall-clock, so it moves with the user's timezone rather than with UTC.
    wake_at: time = time(7, 0)
    sleep_at: time = time(23, 30)
    # Nothing is scheduled inside this many minutes of a class starting or
    # ending: the walk to the lecture hall is not study time.
    class_buffer_minutes: int = 15
    # A block shorter than this is not worth starting, so a leftover sliver is
    # left empty rather than filled with a token ten minutes.
    min_block_minutes: int = 25
    # No single block runs longer than this without a break.
    max_block_minutes: int = 90
    # Total study minutes the planner will place in one day. The ceiling exists
    # so a heavy week does not produce a fourteen-hour plan that guarantees its
    # own failure and teaches the user to ignore the plan.
    daily_ceiling_minutes: int = 240
    # Gap left after a block before the next one may start.
    break_minutes: int = 10
    # Minutes one due FSRS review is assumed to take when sizing a review block.
    # A past-paper question is recalled and checked, not flipped like a card.
    review_minutes_each: int = 4


@dataclass(frozen=True)
class Scoring:
    """Shapes of the individual component curves."""

    # A deadline this far out scores 0 on urgency; anything closer ramps up.
    urgency_horizon_days: float = 14.0
    # Past due is capped rather than unbounded, so one forgotten task cannot
    # dominate every future plan forever.
    max_overdue_days: float = 3.0
    # Mastery below this counts as a full gap. Above it the gap tapers.
    mastery_target: float = 0.8
    # How many verified samples before ``mastery`` is trusted at face value.
    # Below it the gap is damped toward neutral rather than believed.
    mastery_confidence_samples: int = 8
    # Days since last study at which ``revision_overdue`` saturates.
    revision_saturation_days: float = 21.0
    # Share of a course's attemptable marks that scores 1.0 on paper signal.
    # A topic worth a third of the paper is as loud a signal as the planner
    # needs; beyond that the extra weight changes nothing.
    paper_signal_saturation: float = 0.33


@dataclass(frozen=True)
class SoftPreferences:
    """Preferences that shape a plan without being allowed to break it.

    A hard constraint is a correctness property and is tested as one. These are
    tie-breakers: violating them produces a worse plan, not a wrong one.
    """

    # A task larger than this is split across blocks rather than demanding one
    # unbroken sitting.
    split_above_minutes: int = 90
    # Penalty applied to a candidate whose predecessor in the same day was the
    # same kind of work, so a day is not four consecutive revision blocks.
    same_kind_penalty: float = 0.08
    # Penalty for a third consecutive heavy block (difficulty ≥ 4 historically).
    consecutive_heavy_penalty: float = 0.12
    # A slot the user has repeatedly skipped is discounted rather than banned:
    # evidence lowers confidence in a window, it does not forbid it.
    skipped_slot_penalty: float = 0.15
    # Below this many skips at a slot, no penalty applies — two bad Tuesdays is
    # not a pattern.
    skipped_slot_threshold: int = 3


@dataclass(frozen=True)
class PlannerConfig:
    priority: PriorityWeights = field(default_factory=PriorityWeights)
    day: DayShape = field(default_factory=DayShape)
    scoring: Scoring = field(default_factory=Scoring)
    soft: SoftPreferences = field(default_factory=SoftPreferences)
    version: str = WEIGHTS_VERSION


DEFAULT = PlannerConfig()
