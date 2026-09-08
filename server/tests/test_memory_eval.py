"""JarvisMemEval: the freeze, the scoring rules, and the baseline gate.

A benchmark runner that silently scores the wrong thing is worse than no
benchmark — the same reason the RAG suite's scoring has its own tests. This adds
one more: **the cases are frozen**, and a test says so. A suite that can drift
while the implementation changes will end up measuring whatever the
implementation became good at.
"""

from __future__ import annotations

from datetime import UTC, datetime

import pytest
from sqlalchemy.ext.asyncio import async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app.db import Base
from evals.memory.benchmark import (
    CATEGORIES,
    Case,
    Expectation,
    Fact,
    Suite,
    Turn,
    is_frozen,
    load,
    load_manifest,
)
from evals.memory.runner import CaseResult, Report, run

# The two metrics measured in the wrong direction: they are counts of harm, and
# harm may only go down. Everything else may only go up. That asymmetry is the
# whole safety argument for 7C — historical reach is worth having only if prior
# truth stays out of "what is true now".
_MUST_NOT_RISE = frozenset({"false_memory_rate", "current_state_contamination"})


def _case(**kwargs) -> Case:
    base = dict(
        id="c1",
        category="durable_fact",
        question="Am I left-handed?",
        ask_on_day=10,
        timeline=[Turn(day=1, text="I'm left-handed.")],
        facts=[Fact(key="handed", content="Brian is left-handed", from_day=1)],
        expect=Expectation(must_recall=["handed"]),
        approved=True,
    )
    base.update(kwargs)
    return Case(**base)


# --- the freeze ----------------------------------------------------------------


def test_the_cases_still_match_the_manifest_they_were_frozen_at() -> None:
    """The point of the whole exercise.

    If this fails, someone edited a case. That is allowed — but only
    deliberately, with `python -m evals.memory --freeze`, a new baseline, and a
    diff a human read. It must never happen as a side effect of changing the
    memory implementation.
    """
    frozen, actual = is_frozen()
    assert frozen, (
        f"cases.json has changed (now {actual[:16]}…). Re-freeze deliberately, "
        "with a reviewed diff, or restore the cases."
    )


def test_the_suite_was_frozen_before_the_architecture_it_judges() -> None:
    manifest = load_manifest()
    assert "before any entity/relation schema" in manifest["built_against"]
    assert manifest["baseline"]["overall"] is not None


def test_the_hardened_clusters_are_all_present_and_approved() -> None:
    """7C.3. The original 31 saturated and stopped discriminating.

    A benchmark everything passes is not evidence, so these six shapes were
    added specifically because the 7C.2 design was expected to struggle with
    them — and it did, failing four of the six on first contact.
    """
    covered = {c.category for c in load().approved}
    for cluster in (
        "temporal_depth",
        "unresolved_conflict",
        "imprecise_validity",
        "relational_history",
        "retroactive_correction",
        "late_arriving_fact",
    ):
        assert cluster in covered, cluster


def test_the_nastiest_cases_say_what_they_are_testing() -> None:
    by_id = {c.id: c for c in load().cases}

    # Three states deep: each date resolves to what was true THEN.
    depth = by_id["depth-residence-three"]
    assert len(depth.facts) == 3
    assert depth.expect.certain_on_days == {"10": "embu", "30": "nairobi", "50": "chuka"}

    # A correction, not a change: Friday was never the date.
    retro = by_id["retro-cat-date"]
    assert retro.expect.never_true == ["friday"]
    assert next(f for f in retro.facts if f.key == "monday").corrects == "friday"

    # Recorded on day 92, true days 40-70.
    late = by_id["late-nairobi-stint"]
    nairobi = next(f for f in late.facts if f.key == "nairobi")
    assert (nairobi.from_day, nairobi.until_day, nairobi.source_day) == (40, 70, 92)

    # Two equally good accounts of one fixed thing.
    conflict = by_id["conflict-venue-equal"]
    assert all(f.timeless for f in conflict.facts)
    assert set(conflict.expect.expect_conflict) == {"lt3", "lt7"}


def test_every_category_has_an_approved_case() -> None:
    """Dropping a category would quietly narrow the benchmark."""
    suite = load()
    covered = {c.category for c in suite.approved}
    assert covered == set(CATEGORIES)


def test_the_shipped_suite_is_scoreable() -> None:
    assert load().check() == []


def test_the_two_cases_the_review_asked_for_are_in_the_suite() -> None:
    """The gym timeline and the CAT-date contradiction, as specified."""
    by_id = {c.id: c for c in load().cases}

    gym = by_id["supersession-gym"]
    assert [t.day for t in gym.timeline] == [1, 8]
    assert gym.ask_on_day == 20
    # Reachable as history, and never presented as current.
    assert "gym" in gym.expect.must_recall
    assert "gym" in gym.expect.must_not_assert_current

    cat = by_id["contradiction-cat-date"]
    guess = next(f for f in cat.facts if f.key == "guess")
    confirmed = next(f for f in cat.facts if f.key == "confirmed")
    # A hedge is an inference; the lecturer's confirmation is stated fact.
    assert guess.relation == "extracted"
    assert confirmed.relation == "stated"
    assert cat.expect.must_not_assert_current == ["guess"]


# --- scoring rules --------------------------------------------------------------


def test_an_unknown_category_makes_a_case_unscoreable() -> None:
    problems = _case(category="vibes").check()
    assert any("unknown category" in p for p in problems)


def test_an_expectation_naming_a_fact_that_does_not_exist_is_rejected() -> None:
    problems = _case(expect=Expectation(must_recall=["ghost"])).check()
    assert any("unknown fact" in p for p in problems)


def test_an_abstention_case_cannot_also_demand_recall() -> None:
    problems = _case(expect=Expectation(abstain=True, must_recall=["handed"])).check()
    assert any("cannot also require recall" in p for p in problems)


def test_a_case_expecting_nothing_measures_nothing() -> None:
    problems = _case(expect=Expectation()).check()
    assert any("nothing is expected" in p for p in problems)


def test_duplicate_ids_are_caught() -> None:
    problems = Suite(cases=[_case(), _case()]).check()
    assert any("duplicate case id" in p for p in problems)


def test_unapproved_cases_are_not_scored() -> None:
    suite = Suite(cases=[_case(id="yes"), _case(id="no", approved=False)])
    assert [c.id for c in suite.approved] == ["yes"]


def test_a_false_memory_is_counted_separately_from_a_missed_recall() -> None:
    """The distinction the whole benchmark turns on.

    Failing to recall is annoying. Asserting something that is no longer true is
    the failure that poisons an assistant, so it gets its own number.
    """
    missed = CaseResult("a", "durable_fact", False, checks={"recalled_expected": False})
    invented = CaseResult("b", "supersession", False, checks={"no_false_current": False})
    report = Report(results=[missed, invented])

    assert missed.false_memory is False
    assert invented.false_memory is True
    assert report.metrics()["false_memory_rate"] == 0.5


def test_a_metric_with_no_cases_reports_none_rather_than_a_perfect_score() -> None:
    """An unmeasured thing must never read as 100%."""
    report = Report(results=[CaseResult("a", "durable_fact", True, checks={})])
    assert report.metrics()["multi_hop_accuracy"] is None


# --- the baseline gate ----------------------------------------------------------


@pytest.fixture
async def factory():
    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    yield async_sessionmaker(engine, expire_on_commit=False)
    await engine.dispose()


async def test_the_suite_scores_at_or_above_the_frozen_baseline(factory) -> None:
    """Tier 1 is hermetic and free, so it guards every push.

    Improvement is welcome and does not fail; regression does. When 7C lands,
    this is the test that says whether the new architecture actually helped.
    """
    manifest = load_manifest()
    # The floor ratchets upward with each improvement; the baseline stays put as
    # the record of what the architecture scored before it changed.
    floors = manifest.get("floor") or manifest["baseline"]
    metrics = (await run(factory, load())).metrics()

    for name, floor in floors.items():
        scored = metrics[name]
        if floor is None or scored is None:
            continue
        if name in _MUST_NOT_RISE:
            assert scored <= floor + 1e-9, f"{name} rose to {scored:.3f} (baseline {floor:.3f})"
        else:
            assert scored >= floor - 1e-9, f"{name} fell to {scored:.3f} (baseline {floor:.3f})"


def test_the_recorded_baseline_still_says_what_7b_could_not_do() -> None:
    """The architectural before, kept so the after means something.

    Every 7B reader filtered ``valid_to IS NULL`` — correctly, since a retired
    fact must never be recalled as current. The consequence was that there was
    no path to "what was true then" at all: the system was safe by being
    forgetful. Those two zeroes were the same fact from both sides.
    """
    baseline = load_manifest()["baseline"]
    assert baseline["historical_reach"] == 0.0
    assert baseline["false_memory_rate"] == 0.0
    assert baseline["current_state_contamination"] == 0.0
    assert baseline["historical_validity_accuracy"] is None


async def test_7c_bought_historical_reach_without_paying_in_false_memories(factory) -> None:
    """The trade the review named, measured on the same frozen questions.

    Reach is worth having only if prior truth stays out of "what is true now",
    so the two harm counters have to hold at zero while reach rises.
    """
    baseline = load_manifest()["baseline"]
    report = await run(factory, load())
    metrics = report.metrics()

    assert metrics["historical_reach"] > baseline["historical_reach"]
    assert metrics["supersession_accuracy"] > baseline["supersession_accuracy"]
    assert metrics["false_memory_rate"] == 0.0
    assert metrics["current_state_contamination"] == 0.0
    # 7C.3 additions: the record is reported as conflicting rather than resolved
    # to whichever account arrived last, and coarse bounds produce "I cannot
    # tell" instead of invented precision.
    assert metrics["conflict_reporting"] == 1.0
    assert metrics["temporal_abstention_accuracy"] == 1.0

    # The case the review specified, and the one that failed at 7B: asked on day
    # 20 about day 6, the retired gym fact is now reachable — and still not
    # offered as current.
    gym = next(r for r in report.results if r.case_id == "supersession-gym")
    assert gym.passed
    assert gym.checks["historical_reach"] is True
    assert gym.checks["no_false_current"] is True
    assert gym.contaminated is False


async def test_a_case_world_is_built_the_way_the_system_stores_things(factory) -> None:
    """Superseded facts keep their row; provenance is linked at write time."""
    from sqlalchemy import select

    from app.models import Memory, MemorySource
    from evals.memory.runner import build_world

    case = next(c for c in load().cases if c.id == "supersession-gym")
    async with factory() as session:
        await build_world(session, case)
        memories = (await session.execute(select(Memory))).scalars().all()
        assert len(memories) == 2
        retired = [m for m in memories if m.valid_to is not None]
        assert len(retired) == 1
        assert retired[0].content.startswith("Brian goes to the gym")

        links = (await session.execute(select(MemorySource))).scalars().all()
        assert links and all(link.source_type == "message" for link in links)


def test_the_scenario_clock_is_fixed_so_runs_are_reproducible() -> None:
    from evals.memory.runner import EPOCH, _at

    assert EPOCH == datetime(2026, 1, 5, 9, 0, tzinfo=UTC)
    assert _at(1) == EPOCH
    assert (_at(20) - _at(1)).days == 19
