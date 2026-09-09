"""Which lane a request runs in, and how much time it has left.

Four lanes (ADR 0009). The point of having four is that "make it fast" must not
become "make it shallow": a lookup should cost a lookup, and a hard question
should be allowed to take as long as it honestly needs at full reasoning effort.

**The lane is chosen from evidence, never predicted.** Only the fast lane is
decided up front, and only by the existing conservative router — a pattern that
matches the whole message, refuses conjunctions, and refuses anything long.
Everything else *starts* interactive and is escalated when something measurable
says it must be: the tools the model actually selected cannot finish inside the
remaining budget, or the budget ran down while it worked. A classifier guessing
"this looks like a long one" would be a second, worse model making a decision it
has no evidence for.

**This deadline is the request orchestrator's, not the planner's.** It is how
much wall-clock time an HTTP turn has before the client gives up. It has nothing
to do with the academic planner, which owns the learner's timetable and study
schedule (N6). Nothing here reads or writes a study block.
"""

from __future__ import annotations

import time
from dataclasses import dataclass
from enum import StrEnum


class Lane(StrEnum):
    FAST = "fast"
    INTERACTIVE = "interactive"
    DURABLE = "durable"
    APPROVAL = "approval"


# How long an interactive turn may take before the client gives up.
#
# Set against the phone's real patience, not a round number: OkHttp is
# configured with a 120s read timeout and a 180s call timeout
# (`AppContainer.kt`), so 100s uses almost all of it and still escalates with
# time to spare. Escalating earlier would be worse, not safer — it would turn
# answers the user would happily have waited for into acknowledgements.
DEFAULT_BUDGET_SECONDS = 100.0

# Time kept back for finishing: the last model call, persisting the reply, and
# the response itself. Without it a turn escalates at the exact moment it can no
# longer afford to.
RESERVE_SECONDS = 8.0


@dataclass
class Deadline:
    """What is left of the interactive budget.

    Monotonic, so a clock adjustment mid-turn cannot make a request appear to
    have hours left or to have already expired.
    """

    budget_seconds: float = DEFAULT_BUDGET_SECONDS
    reserve_seconds: float = RESERVE_SECONDS
    started: float = 0.0

    def __post_init__(self) -> None:
        if not self.started:
            self.started = time.monotonic()

    @property
    def elapsed(self) -> float:
        return time.monotonic() - self.started

    @property
    def remaining(self) -> float:
        """Usable seconds left, after the reserve. Never negative."""
        return max(0.0, self.budget_seconds - self.reserve_seconds - self.elapsed)

    def can_afford(self, seconds: float) -> bool:
        return self.remaining >= seconds

    def expired(self) -> bool:
        return self.remaining <= 0.0


@dataclass(frozen=True)
class LaneChoice:
    lane: Lane
    reason: str


def initial_lane(*, fast_tool: str | None) -> LaneChoice:
    """The lane a request starts in. Only the fast one is decided here.

    Everything that is not an exact match for a deterministic route starts
    interactive, because at this point nothing has been observed about the work
    except the words — and the words are what a router is bad at judging.
    """
    if fast_tool:
        return LaneChoice(Lane.FAST, f"deterministic route matched {fast_tool}")
    return LaneChoice(Lane.INTERACTIVE, "no deterministic route; starting interactive")


def escalation_reason(
    deadline: Deadline,
    *,
    tool: str | None = None,
    expected_seconds: float = 0.0,
) -> str | None:
    """Why this turn must become a durable job, or ``None`` to carry on.

    Two triggers, both measured:

    * the next tool's own declared duration does not fit in what is left, or
    * there is no usable budget left at all.

    Returning ``None`` is the common answer. Escalating a turn that would have
    finished costs the user a synchronous reply for no reason, so the bar is a
    number rather than a hunch.
    """
    if tool is not None and expected_seconds > 0 and not deadline.can_afford(expected_seconds):
        return (
            f"{tool} expects ~{expected_seconds:.0f}s and only "
            f"{deadline.remaining:.0f}s of the interactive budget remains"
        )
    if deadline.expired():
        return (
            f"the interactive budget ({deadline.budget_seconds:.0f}s) ran out "
            f"after {deadline.elapsed:.0f}s of work"
        )
    return None
