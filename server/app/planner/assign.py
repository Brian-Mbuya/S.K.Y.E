"""Placing scored work into free windows.

Greedy, by design: highest priority first, into the earliest window that fits.
No solver — an optimiser is an explicit non-goal, and a plan a student cannot
follow in their head is worse than a slightly suboptimal one they can.

The distinction that matters here is between **hard constraints** and **soft
preferences**. A hard constraint is a correctness property: violating one is a
bug, and each is asserted as an invariant over the finished plan rather than
merely respected by construction. A soft preference makes a plan nicer and is
allowed to lose.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime, timedelta

from app.planner.scoring import Candidate, Score
from app.planner.weights import PlannerConfig
from app.planner.windows import Interval, slice_window


@dataclass
class Placement:
    """One scheduled block."""

    candidate: Candidate
    score: Score
    start: datetime
    end: datetime
    minutes: int
    locked: bool = False
    # Soft-preference adjustments applied when this block was chosen, kept so
    # a plan can explain why a higher-scoring task went second.
    adjustments: list[str] = field(default_factory=list)


class ConstraintViolation(AssertionError):
    """A hard constraint was broken. This is a bug, not a preference."""


def _overlaps(a: Interval, b: Interval) -> bool:
    return a[0] < b[1] and b[0] < a[1]


def check_hard_constraints(
    placements: list[Placement],
    *,
    busy: list[Interval],
    now: datetime,
    ceiling_minutes: int,
) -> None:
    """Assert every hard constraint over a finished plan. Raises on violation.

    Checked over the result rather than trusted from the algorithm, so a future
    change to the placement loop cannot quietly reintroduce a double-booking.
    """
    for placement in placements:
        if placement.end <= placement.start:
            raise ConstraintViolation(f"{placement.candidate.title}: block ends before it starts")
        # "Nothing in the past" is a rule about where this run may *place* a
        # block, not about blocks that already exist. A locked block is one the
        # user pinned, and once the clock passes its start it becomes history —
        # re-planning around it must not fail because it began.
        #
        # Asserting pastness over locked blocks made the planner crash on any
        # rebuild after a pinned block had started: pin the 09:00 block, re-plan
        # at 09:05, and /planner/plan returned 500. It only showed up as a test
        # failure when the suite happened to run late enough in the day for real
        # time to overtake the block it had just created.
        if not placement.locked and placement.start < now:
            raise ConstraintViolation(
                f"{placement.candidate.title}: scheduled at {placement.start} which is in the past"
            )
        for occupied in busy:
            if _overlaps((placement.start, placement.end), occupied):
                raise ConstraintViolation(
                    f"{placement.candidate.title}: collides with a class at {occupied[0]}"
                )

    ordered = sorted(placements, key=lambda p: p.start)
    for earlier, later in zip(ordered, ordered[1:], strict=False):
        if _overlaps((earlier.start, earlier.end), (later.start, later.end)):
            raise ConstraintViolation(
                f"{earlier.candidate.title} and {later.candidate.title} are double-booked"
            )

    total = sum(p.minutes for p in placements)
    if total > ceiling_minutes:
        raise ConstraintViolation(f"plan is {total} minutes, over the {ceiling_minutes} ceiling")


def _soft_adjustment(
    candidate: Candidate,
    previous: Placement | None,
    window_start: datetime,
    skipped_slots: dict[int, int],
    config: PlannerConfig,
) -> tuple[float, list[str]]:
    """Preference penalties for placing ``candidate`` next. Never blocks a placement."""
    penalty = 0.0
    notes: list[str] = []

    if previous is not None and previous.candidate.kind == candidate.kind:
        penalty += config.soft.same_kind_penalty
        notes.append("varied from the previous block")

    skips = skipped_slots.get(window_start.hour, 0)
    if skips >= config.soft.skipped_slot_threshold:
        penalty += config.soft.skipped_slot_penalty
        notes.append(f"this hour has been skipped {skips}×")

    return penalty, notes


def build_plan(
    scored: list[tuple[Candidate, Score]],
    windows: list[Interval],
    *,
    now: datetime,
    config: PlannerConfig,
    locked: list[Placement] | None = None,
    skipped_slots: dict[int, int] | None = None,
) -> list[Placement]:
    """Place the highest-priority work into the earliest window that fits.

    ``locked`` blocks are placed first and never moved: a manual override that a
    regeneration quietly discards is worse than no planner at all. They also
    consume the daily ceiling, because the user's time is spent either way.
    """
    shape = config.day
    skipped_slots = skipped_slots or {}
    placements: list[Placement] = list(locked or [])

    remaining_ceiling = shape.daily_ceiling_minutes - sum(p.minutes for p in placements)
    if remaining_ceiling <= 0:
        return placements

    # Windows the locked blocks already occupy are removed up front.
    available: list[Interval] = []
    locked_intervals = [(p.start, p.end) for p in placements]
    for window in windows:
        pieces = [window]
        for occupied in sorted(locked_intervals):
            next_pieces: list[Interval] = []
            for piece in pieces:
                if not _overlaps(piece, occupied):
                    next_pieces.append(piece)
                    continue
                if piece[0] < occupied[0]:
                    next_pieces.append((piece[0], occupied[0]))
                if occupied[1] < piece[1]:
                    next_pieces.append((occupied[1], piece[1]))
            pieces = next_pieces
        available.extend(
            p for p in pieces if (p[1] - p[0]) >= timedelta(minutes=shape.min_block_minutes)
        )
    available.sort()

    # Remaining minutes per task, so a split task can take a second block.
    budget = {c.task_id: c.remaining_minutes for c, _ in scored}
    queue = sorted(scored, key=lambda pair: pair[1].total, reverse=True)

    while available and remaining_ceiling >= shape.min_block_minutes:
        window = available.pop(0)
        window_minutes = int((window[1] - window[0]).total_seconds() // 60)
        if window_minutes < shape.min_block_minutes:
            continue

        previous = max(placements, key=lambda p: p.end) if placements else None
        best: tuple[float, Candidate, Score, list[str]] | None = None
        for candidate, candidate_score in queue:
            if budget.get(candidate.task_id, 0) < shape.min_block_minutes:
                continue
            penalty, notes = _soft_adjustment(candidate, previous, window[0], skipped_slots, config)
            effective = candidate_score.total - penalty
            if best is None or effective > best[0]:
                best = (effective, candidate, candidate_score, notes)

        if best is None:
            continue

        _, candidate, candidate_score, notes = best
        wanted = min(
            budget[candidate.task_id],
            window_minutes,
            shape.max_block_minutes,
            remaining_ceiling,
        )
        # A task bigger than the split threshold is deliberately broken up even
        # when the window could hold more, so a three-hour job does not become
        # one intimidating block nobody starts.
        if budget[candidate.task_id] > config.soft.split_above_minutes:
            wanted = min(wanted, config.soft.split_above_minutes)
        if wanted < shape.min_block_minutes:
            continue

        block, remainder = slice_window(window, wanted, shape=shape)
        minutes = int((block[1] - block[0]).total_seconds() // 60)
        if minutes < shape.min_block_minutes:
            continue

        placements.append(
            Placement(
                candidate=candidate,
                score=candidate_score,
                start=block[0],
                end=block[1],
                minutes=minutes,
                adjustments=notes,
            )
        )
        budget[candidate.task_id] -= minutes
        remaining_ceiling -= minutes
        if remainder is not None:
            available.insert(0, remainder)
            available.sort()

    return sorted(placements, key=lambda p: p.start)
