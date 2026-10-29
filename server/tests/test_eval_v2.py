"""Eval set v2 (R0, 2026-10-21): well formed, no held-out leaks, and the cost counts what hurts."""

from evals.messages import v2
from evals.messages.benchmark import Reading


def test_the_set_is_well_formed_and_nothing_held_out_was_seen() -> None:
    cases = v2.cases()
    assert len(cases) >= 250
    assert v2.problems(cases) == []
    # Every reader's few-shot lines are found, so the leak check has something to check against.
    assert all(len(lines) >= 8 for lines in v2.examples().values())


def test_near_duplicates_are_caught() -> None:
    assert v2.near("Bro nitumie 100 for lunch", "Bro nitumie 100 for lunch?")
    assert v2.near(
        "Brian please share the slides before class", "Brian please send the slides before Friday"
    )
    assert not v2.near("No 464 today", "Fees deadline is next Monday")


def test_the_cost_weighs_junk_tasks_missed_changes_and_invented_fields() -> None:
    cases = {c.id: c for c in v2.cases()}
    t = v2.Tally()
    # "Yes" (a reply) read as a task: a junk task, 3.
    v2.tally(cases["a01"], Reading(kind="task", confidence=0.6), t)
    # A cancel read as information: a missed class change, 3.
    v2.tally(cases["v002"], Reading(kind="fyi", confidence=0.6), t)
    # A reply read right but with a time it does not hold: an invented field, 5.
    v2.tally(cases["v052"], Reading(kind="noise", confidence=0.6, time="14:00"), t)
    # A favour read as chatter: a plain wrong kind, 1.
    lend = next(c for c in cases.values() if c.text == "Can you lend me 1k till end month?")
    v2.tally(lend, Reading(kind="noise", confidence=0.6), t)
    assert (t.junk_tasks, t.missed_changes, t.invented, t.other_misses) == (1, 1, 1, 1)
    assert t.cost == 3 + 3 + 5 + 1
    assert t.predicted["task"] == 1 and t.predicted_right["task"] == 0
