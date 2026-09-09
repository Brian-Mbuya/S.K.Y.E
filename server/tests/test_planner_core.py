"""The pure planner: windows, scoring, and the hard constraints.

These need no database. That is the point of keeping ``windows``, ``scoring``
and ``assign`` free of it — a plan is a function of its inputs, so a logged
decision can be replayed exactly and a constraint can be checked exhaustively
rather than spot-checked.
"""

from __future__ import annotations

import random
from datetime import UTC, date, datetime, time, timedelta
from zoneinfo import ZoneInfo

import pytest

from app.planner.assign import ConstraintViolation, build_plan, check_hard_constraints
from app.planner.scoring import Candidate, score
from app.planner.weights import DEFAULT, DayShape, PlannerConfig, PriorityWeights
from app.planner.windows import (
    Busy,
    free_windows,
    merge,
    subtract,
    total_minutes,
    waking_span,
)

NAIROBI = ZoneInfo("Africa/Nairobi")
DAY = date(2026, 9, 8)  # a Tuesday


def at(hour: int, minute: int = 0, *, day: date = DAY) -> datetime:
    return datetime.combine(day, time(hour, minute), tzinfo=NAIROBI)


# --- windows -------------------------------------------------------------------


def test_the_weights_are_a_distribution() -> None:
    """Components sum to 1, so a weight reads as a share of the decision."""
    assert PriorityWeights().total() == pytest.approx(1.0)


def test_waking_span_runs_past_midnight_when_bedtime_is_after_it() -> None:
    shape = DayShape(wake_at=time(7, 0), sleep_at=time(1, 0))
    start, end = waking_span(DAY, NAIROBI, shape)
    assert start == at(7)
    assert end == at(1, day=DAY + timedelta(days=1))


def test_merge_collapses_overlaps_and_leaves_gaps_alone() -> None:
    merged = merge([(at(9), at(11)), (at(10), at(12)), (at(14), at(15))])
    assert merged == [(at(9), at(12)), (at(14), at(15))]


def test_subtract_removes_the_middle_and_keeps_both_edges() -> None:
    assert subtract((at(8), at(18)), [(at(10), at(12))]) == [(at(8), at(10)), (at(12), at(18))]


def test_classes_are_padded_on_both_sides() -> None:
    shape = DayShape(class_buffer_minutes=15)
    windows = free_windows(
        DAY, NAIROBI, busy=[Busy(at(10), at(12), "COSC 434")], shape=shape, now=at(7)
    )
    # The walk to the lecture hall is not study time.
    assert (at(7), at(9, 45)) in windows
    assert any(start == at(12, 15) for start, _ in windows)


def test_nothing_is_offered_in_the_past() -> None:
    windows = free_windows(DAY, NAIROBI, busy=[], shape=DayShape(), now=at(14))
    assert all(start >= at(14) for start, _ in windows)


def test_slivers_shorter_than_a_usable_block_are_dropped() -> None:
    shape = DayShape(min_block_minutes=25, class_buffer_minutes=0)
    # 09:00–09:15 between two classes is not a study window.
    windows = free_windows(
        DAY,
        NAIROBI,
        busy=[Busy(at(7), at(9), "A"), Busy(at(9, 15), at(18), "B")],
        shape=shape,
        now=at(7),
    )
    assert all((end - start) >= timedelta(minutes=25) for start, end in windows)


# --- scoring -------------------------------------------------------------------


def _candidate(**kwargs: object) -> Candidate:
    base: dict[str, object] = {
        "task_id": "t1",
        "title": "Revise hashing",
        "kind": "revision",
        "remaining_minutes": 60,
    }
    base.update(kwargs)
    return Candidate(**base)  # type: ignore[arg-type]


def test_a_closer_deadline_always_outranks_a_further_one_all_else_equal() -> None:
    now = at(9).astimezone(UTC)
    near = score(_candidate(due_at=now + timedelta(days=1)), now=now, config=DEFAULT)
    far = score(_candidate(due_at=now + timedelta(days=10)), now=now, config=DEFAULT)
    assert near.total > far.total
    assert any("due in" in r for r in near.reasons)


def test_overdue_saturates_rather_than_growing_without_bound() -> None:
    now = at(9).astimezone(UTC)
    a = score(_candidate(due_at=now - timedelta(days=2)), now=now, config=DEFAULT)
    b = score(_candidate(due_at=now - timedelta(days=200)), now=now, config=DEFAULT)
    # One forgotten task must not dominate every plan forever.
    assert a.components["deadline_urgency"] == b.components["deadline_urgency"] == 1.0


def test_an_unmeasured_course_is_not_scored_as_unimportant() -> None:
    """No verified papers is silence, not evidence of zero worth."""
    now = at(9).astimezone(UTC)
    unmeasured = score(_candidate(paper_share=None, papers_seen=0), now=now, config=DEFAULT)
    measured_low = score(_candidate(paper_share=0.01, papers_seen=4), now=now, config=DEFAULT)
    assert unmeasured.components["paper_signal"] == 0.0
    assert not any("marks" in r for r in unmeasured.reasons)
    assert measured_low.components["paper_signal"] > 0.0


def test_thin_mastery_evidence_is_damped_not_believed() -> None:
    now = at(9).astimezone(UTC)
    thin = score(_candidate(mastery=0.2, mastery_samples=1), now=now, config=DEFAULT)
    thick = score(_candidate(mastery=0.2, mastery_samples=40), now=now, config=DEFAULT)
    # Two wrong answers is not proof that a topic is a weakness.
    assert thin.components["mastery_gap"] < thick.components["mastery_gap"]


def test_repeated_skips_raise_priority_rather_than_burying_the_work() -> None:
    now = at(9).astimezone(UTC)
    risky = score(
        _candidate(topic_id="tp1", historical_risk=0.8, skipped_count=4), now=now, config=DEFAULT
    )
    calm = score(_candidate(topic_id="tp1", historical_risk=0.0), now=now, config=DEFAULT)
    assert risky.total > calm.total
    assert any("not done" in r for r in risky.reasons)


def test_a_never_studied_topic_is_maximally_overdue() -> None:
    now = at(9).astimezone(UTC)
    fresh = score(_candidate(topic_id="tp1", days_since_studied=None), now=now, config=DEFAULT)
    assert fresh.components["revision_overdue"] == 1.0
    assert "not studied yet" in fresh.reasons


def test_reasons_are_ordered_by_what_actually_drove_the_score() -> None:
    now = at(9).astimezone(UTC)
    result = score(
        _candidate(
            topic_id="tp1",
            due_at=now + timedelta(hours=6),
            paper_share=0.30,
            papers_seen=5,
            assessment_weight=30.0,
            days_since_studied=None,
        ),
        now=now,
        config=DEFAULT,
    )
    # Urgency carries the largest weight and is saturated here, so it leads.
    assert result.reasons[0].startswith("due in")
    assert result.total <= 1.0


def test_the_score_is_bounded_for_every_input() -> None:
    rng = random.Random(7)
    now = at(9).astimezone(UTC)
    for _ in range(400):
        result = score(
            _candidate(
                topic_id="tp1",
                due_at=now + timedelta(days=rng.uniform(-30, 30)),
                paper_share=rng.choice([None, rng.random()]),
                papers_seen=rng.randint(0, 9),
                mastery=rng.choice([None, rng.random()]),
                mastery_samples=rng.randint(0, 60),
                days_since_studied=rng.choice([None, rng.uniform(0, 400)]),
                historical_risk=rng.random(),
                skipped_count=rng.randint(0, 20),
                assessment_weight=rng.choice([None, rng.uniform(0, 100)]),
            ),
            now=now,
            config=DEFAULT,
        )
        assert 0.0 <= result.total <= 1.0
        assert all(0.0 <= v <= 1.0 for v in result.components.values())


# --- hard constraints ----------------------------------------------------------


def _plan_for(candidates: list[Candidate], *, now: datetime, config: PlannerConfig = DEFAULT):
    busy = [Busy(at(10), at(12), "COSC 434")]
    windows = free_windows(DAY, NAIROBI, busy=busy, shape=config.day, now=now)
    scored = [(c, score(c, now=now, config=config)) for c in candidates]
    placements = build_plan(scored, windows, now=now, config=config)
    check_hard_constraints(
        placements,
        busy=[(b.start, b.end) for b in busy],
        now=now,
        ceiling_minutes=config.day.daily_ceiling_minutes,
    )
    return placements


def test_a_generated_plan_satisfies_every_hard_constraint_across_random_inputs() -> None:
    """The exit gate, as a property: no collisions, no past, no over-ceiling."""
    rng = random.Random(11)
    now = at(7, 30)
    for trial in range(60):
        candidates = [
            _candidate(
                task_id=f"t{i}",
                title=f"Task {i}",
                kind=rng.choice(["revision", "assignment", "practice"]),
                remaining_minutes=rng.choice([30, 45, 60, 120, 240]),
                topic_id=f"tp{i}",
                due_at=now.astimezone(UTC) + timedelta(days=rng.uniform(0.2, 20)),
                historical_risk=rng.random(),
            )
            for i in range(rng.randint(1, 8))
        ]
        # check_hard_constraints raises on any violation; reaching here is the
        # assertion. The trial index is in the message if it ever does.
        placements = _plan_for(candidates, now=now)
        assert sum(p.minutes for p in placements) <= DEFAULT.day.daily_ceiling_minutes, trial


def test_the_daily_ceiling_is_respected_even_with_more_work_than_hours() -> None:
    now = at(7)
    candidates = [
        _candidate(task_id=f"t{i}", title=f"Task {i}", remaining_minutes=240, topic_id=f"tp{i}")
        for i in range(10)
    ]
    placements = _plan_for(candidates, now=now)
    assert sum(p.minutes for p in placements) <= DEFAULT.day.daily_ceiling_minutes


def test_a_large_task_is_split_rather_than_demanding_one_sitting() -> None:
    now = at(7)
    placements = _plan_for(
        [_candidate(task_id="big", title="Write the FYP chapter", remaining_minutes=240)],
        now=now,
    )
    assert len(placements) > 1
    assert all(p.minutes <= DEFAULT.soft.split_above_minutes for p in placements)


def test_locked_blocks_survive_regeneration_and_are_never_planned_over() -> None:
    from app.planner.assign import Placement
    from app.planner.scoring import Score

    now = at(7)
    pinned = Placement(
        candidate=_candidate(task_id="pinned", title="Gym"),
        score=Score(total=0.0),
        start=at(8),
        end=at(9),
        minutes=60,
        locked=True,
    )
    windows = free_windows(DAY, NAIROBI, busy=[], shape=DEFAULT.day, now=now)
    scored = [
        (c, score(c, now=now.astimezone(UTC), config=DEFAULT))
        for c in [_candidate(task_id="t1", title="Revise", remaining_minutes=300)]
    ]
    placements = build_plan(scored, windows, now=now, config=DEFAULT, locked=[pinned])

    assert pinned in placements
    others = [p for p in placements if not p.locked]
    assert others, "the rest of the day should still be planned"
    assert all(p.start >= pinned.end or p.end <= pinned.start for p in others)


def test_a_collision_is_reported_as_a_violation_not_silently_accepted() -> None:
    from app.planner.assign import Placement
    from app.planner.scoring import Score

    now = at(7)
    overlapping = [
        Placement(_candidate(task_id="a"), Score(total=0.5), at(9), at(10), 60),
        Placement(_candidate(task_id="b"), Score(total=0.4), at(9, 30), at(10, 30), 60),
    ]
    with pytest.raises(ConstraintViolation, match="double-booked"):
        check_hard_constraints(overlapping, busy=[], now=now, ceiling_minutes=600)


def test_a_pinned_block_that_has_already_started_survives_a_rebuild() -> None:
    """Re-planning around a running block must not fail because it began.

    "Nothing in the past" governs where this run may *place* a block. A locked
    block is one the user pinned, and the moment the clock passes its start it
    is history rather than a scheduling error. Asserting pastness over it made
    every rebuild after a pinned block started return 500 — pin 09:00, re-plan
    at 09:05, and the planner crashed. It surfaced only as an intermittent test
    failure, because it needed real time to overtake a block the test had just
    created.
    """
    from app.planner.assign import Placement
    from app.planner.scoring import Score

    now = at(9, 5)
    running = [Placement(_candidate(task_id="a"), Score(total=0.5), at(9), at(10), 60, locked=True)]
    check_hard_constraints(running, busy=[], now=now, ceiling_minutes=600)


def test_an_unpinned_block_in_the_past_is_still_a_violation() -> None:
    """The exemption is for pinned blocks only — the rule itself still holds."""
    from app.planner.assign import Placement
    from app.planner.scoring import Score

    now = at(9, 5)
    stale = [Placement(_candidate(task_id="a"), Score(total=0.5), at(9), at(10), 60)]
    with pytest.raises(ConstraintViolation, match="in the past"):
        check_hard_constraints(stale, busy=[], now=now, ceiling_minutes=600)


def test_scheduling_into_a_class_is_a_violation() -> None:
    from app.planner.assign import Placement
    from app.planner.scoring import Score

    now = at(7)
    clashing = [Placement(_candidate(task_id="a"), Score(total=0.5), at(10), at(11), 60)]
    with pytest.raises(ConstraintViolation, match="collides with a class"):
        check_hard_constraints(clashing, busy=[(at(10), at(12))], now=now, ceiling_minutes=600)


def test_a_full_day_of_classes_produces_an_empty_plan_rather_than_a_squeezed_one() -> None:
    now = at(7)
    busy = [Busy(at(7), at(23, 30), "all day")]
    windows = free_windows(DAY, NAIROBI, busy=busy, shape=DEFAULT.day, now=now)
    assert total_minutes(windows) == 0
    scored = [(c, score(c, now=now.astimezone(UTC), config=DEFAULT)) for c in [_candidate()]]
    assert build_plan(scored, windows, now=now, config=DEFAULT) == []
