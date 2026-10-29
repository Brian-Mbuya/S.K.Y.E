"""The trial's daily scoring (2026-10-21): every model runs on a day it never saw."""

from datetime import date, datetime, timedelta

import numpy as np

from app.learning import trial
from app.learning import trial_models as tm


def _his_days(n: int) -> tuple[list[list[int]], list[date], list[tuple[str, datetime]], list[str]]:
    """A synthetic month: home at night, campus or the library by day, the gym some evenings."""
    rng = np.random.default_rng(3)
    places = ["CAMPUS", "GYM", "HOME", "LIBRARY"]
    start = date(2026, 9, 20)
    vs: list[tuple[str, datetime]] = []
    for d in range(n):
        day = start + timedelta(days=d)
        base = datetime.combine(day, datetime.min.time())
        vs.append(("HOME", base))
        vs.append(
            (
                str(rng.choice(["CAMPUS", "LIBRARY"])),
                base + timedelta(hours=int(rng.integers(8, 11))),
            )
        )
        if rng.random() < 0.5:
            vs.append(("GYM", base + timedelta(hours=17)))
        vs.append(("HOME", base + timedelta(hours=int(rng.integers(19, 22)))))
    idx = {p: i for i, p in enumerate(places)}
    dates = [start + timedelta(days=d) for d in range(1, n)]
    days = [trial.hourly(vs, idx, d) for d in dates]
    return days, dates, vs, places


def test_a_day_is_scored_by_every_model() -> None:
    days, dates, vs, places = _his_days(24)
    out = trial.score_day(days, dates, vs, places, dates[-1])
    assert out is not None
    assert set(out["day_surprise"]) == {"chain", "classical twin", "Born machine (shadow)"}
    assert all(np.isfinite(v) and v > 0 for v in out["next_hour"].values())
    assert "interference (shadow)" in out["next_hour"]
    assert "quantum stochastic walk 2h (shadow)" in out["walks"]
    assert 0.0 <= out["qsw_omega"] <= 1.0
    assert out["next_place"]["moves"] >= 1
    # Too few days before it: not scored.
    assert trial.score_day(days, dates, vs, places, dates[5]) is None


def test_the_born_machine_starts_as_the_chain() -> None:
    days, _, _, places = _his_days(20)
    k = len(places)
    first, trans = tm.chain_probs(days, k, 0.5)
    born = tm.TN(days, k, born=True, rng=np.random.default_rng(0))
    twin = tm.TN(days, k, born=False, rng=np.random.default_rng(0))
    want = tm.chain_loss(first, trans, days[0])
    assert abs(born.loss(days[0]) - want) < 0.05
    assert abs(twin.loss(days[0]) - want) < 0.5  # its 1e-4 floor under every weight


def test_the_old_predictor_and_the_hierarchy_both_give_chances() -> None:
    _, _, vs, places = _his_days(24)
    mv = trial.moves(vs)
    at = mv[-1][2]
    old = trial.old_next(mv, "HOME", at, places)
    new = trial.new_next(mv, "HOME", at, places)
    assert abs(sum(old.values()) - 1) < 1e-9
    assert abs(sum(new.values()) - 1) < 1e-9
    assert "HOME" not in new


def test_the_week_is_summed() -> None:
    s = trial.summary(
        {
            "2026-10-21": {
                "next_hour": {"chain": 0.6},
                "nudges": {"SLEEP_NOW": {"said": 2, "holdout": 1}},
            },
            "2026-10-22": {
                "next_hour": {"chain": 0.4},
                "nudges": {"SLEEP_NOW": {"said": 1, "holdout": 0}},
            },
        }
    )
    assert s["next_hour"]["chain"] == 0.5
    assert s["nudges"]["SLEEP_NOW"] == {"said": 3, "holdout": 1}
