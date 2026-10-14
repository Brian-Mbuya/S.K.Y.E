"""The reflection eval's scoring (Brief v2, milestone 2), without a model: what each counts."""

from __future__ import annotations

from app.learning.reflect import Proposal, Reflection
from evals.reflection.score import Run, check, load, score


def test_the_synthetic_days_are_scoreable() -> None:
    days = load()
    assert len(days) >= 10
    assert check(days) == []


def test_each_failure_the_first_real_run_showed_is_counted() -> None:
    days = {f.id: f for f in load()}
    r09 = days["r09"]  # a Saturday listing every open question, as the old digests did
    raw = Reflection(
        summary=(
            "You were at the library 10:30–14:00 with 60 min in study apps. "
            "You were at home from 12:00 to 17:00. "
            "You walked 12,000 steps."
        ),
        proposals=[
            Proposal(key="band:classday|MORNING", value="Studying", because="?"),
            Proposal(key="band:weekend|LATE", value="Gaming", because="games 120 min"),
        ],
    )
    s = score(
        [r09], [Run("r09", 12.0, raw), Run("r09", 14.0, raw), Run("r09", 9.0, None, "Timeout")]
    )
    row = s["fixtures"].row()
    assert row["sentences_kept"] == "2/6"  # the block-as-stay and the made-up steps, twice
    assert row["block_as_stay"] == "2/2"
    assert row["wrong_day"] == "2/4"
    assert row["guesses_kept"] == "2/4"
    assert row["plain_answer"] == "2/2"
    assert row["failed"] == "1/3"
    assert row["consistent"] == "1/1"
    assert row["p50_s"] == "13.0"


def test_restraint_is_no_guess_on_a_thin_day_and_repeats_must_agree() -> None:
    days = {f.id: f for f in load()}
    thin = days["r03"]
    quiet = Reflection(summary="You were at the library 14:30–18:50.", proposals=[])
    guess = Reflection(
        summary="",
        proposals=[Proposal(key="band:free|AFTERNOON", value="Resting", because="75 min")],
    )
    s = score([thin], [Run("r03", 5.0, quiet), Run("r03", 5.0, guess)])
    row = s["fixtures"].row()
    assert row["restraint"] == "1/2"
    assert row["consistent"] == "0/1"
    assert row["empty_summary"] == "1/2"
