"""M6: a quantum-inspired schedule search, measured against Skye's classical planner (2026-10-20).

Brian's pack, brief 04 D: "compare the current DayOptimizer baseline; a classical local-search /
simulated-annealing or QUBO-style heuristic; optionally a small Qiskit simulation", measured on
constraint violations, objective quality, runtime and reproducibility. Isolated research: nothing
here runs on the phone or the Dell.

Honest labels. Everything below is CLASSICAL computation on an ordinary CPU. The QUBO form is the
shape a quantum annealer or QAOA would take; solving it with simulated annealing is "quantum-
inspired" only in that sense. No qubits are simulated (a statevector simulation would cost 2^n
amplitudes for n slot-choices: 2^60+ for one day, so it is not even attempted).

The problem, one day: K offers (study, gym, an errand, a walk ...), each with a length, a value and
the half-hour slots it may start in; the day's fixed commitments (classes, sleep) are blocked
slots. Choose at most one start per offer, no two chosen items overlapping, nothing over a fixed
slot, to maximise total value. Three solvers:

- greedy: Skye's way (DayOptimizer): best value first, earliest window that fits.
- exact: branch and bound over offers (small enough to be exhaustive), the true optimum.
- qubo+sa: binary x[offer, start]; penalties for two starts of one offer and for overlaps;
  simulated annealing on the QUBO energy, best of several restarts.

Run:  python research/quantum_spike/spike.py  (numpy only; fixed seeds, so it reproduces)
"""

from __future__ import annotations

import json
import time
from dataclasses import dataclass
from pathlib import Path

import numpy as np

SLOTS = 28  # 08:00-22:00 in half hours


@dataclass(frozen=True)
class Offer:
    name: str
    length: int  # half-hour slots
    value: float
    allowed: tuple[int, ...]  # start slots it may take


def day(rng: np.random.Generator) -> tuple[list[Offer], set[int]]:
    """A week-shaped synthetic day: one or two class blocks and 5-7 offers with windows."""
    fixed: set[int] = set()
    for _ in range(int(rng.integers(1, 3))):
        start = int(rng.integers(0, SLOTS - 6))
        fixed |= set(range(start, start + 6))  # a three-hour class
    kinds = [("revision", 4, 5.0), ("gym", 2, 3.0), ("errand", 1, 1.5), ("walk", 1, 1.0), ("laundry", 2, 1.2), ("reading", 2, 2.0), ("call home", 1, 1.0)]
    offers = []
    for name, length, value in kinds[: int(rng.integers(5, 8))]:
        lo = int(rng.integers(0, SLOTS // 2))
        hi = int(rng.integers(lo + length + 2, SLOTS + 1))
        allowed = tuple(s for s in range(lo, hi - length + 1) if not (set(range(s, s + length)) & fixed))
        offers.append(Offer(name, length, value * float(rng.uniform(0.8, 1.2)), allowed))
    return offers, fixed


def cells(o: Offer, s: int) -> set[int]:
    return set(range(s, s + o.length))


def objective(offers: list[Offer], plan: dict[int, int], fixed: set[int]) -> tuple[float, int]:
    """Total value and the number of broken rules (overlap, fixed slot, outside its window)."""
    used: set[int] = set()
    broken = 0
    total = 0.0
    for i, s in plan.items():
        c = cells(offers[i], s)
        if s not in offers[i].allowed or c & fixed or c & used:
            broken += 1
        used |= c
        total += offers[i].value
    return total, broken


def greedy(offers: list[Offer], fixed: set[int]) -> dict[int, int]:
    used = set(fixed)
    plan: dict[int, int] = {}
    for i in sorted(range(len(offers)), key=lambda i: -offers[i].value):
        for s in offers[i].allowed:
            if not cells(offers[i], s) & used:
                plan[i] = s
                used |= cells(offers[i], s)
                break
    return plan


def exact(offers: list[Offer], fixed: set[int]) -> dict[int, int]:
    best: tuple[float, dict[int, int]] = (-1.0, {})
    order = sorted(range(len(offers)), key=lambda i: -offers[i].value)
    rest = [sum(offers[j].value for j in order[k:]) for k in range(len(order) + 1)]

    def go(k: int, used: set[int], plan: dict[int, int], value: float) -> None:
        nonlocal best
        if value + rest[k] <= best[0]:
            return
        if k == len(order):
            best = (value, dict(plan))
            return
        i = order[k]
        for s in offers[i].allowed:
            c = cells(offers[i], s)
            if not c & used:
                plan[i] = s
                go(k + 1, used | c, plan, value + offers[i].value)
                del plan[i]
        go(k + 1, used, plan, value)

    go(0, set(fixed), {}, 0.0)
    return best[1]


def qubo(offers: list[Offer], penalty: float) -> tuple[list[tuple[int, int]], np.ndarray]:
    """Variables x[offer, start]; energy = -value*x + penalty*(pairs of one offer, overlaps)."""
    var = [(i, s) for i, o in enumerate(offers) for s in o.allowed]
    q = np.zeros((len(var), len(var)))
    for a, (i, s) in enumerate(var):
        q[a, a] = -offers[i].value
        for b in range(a + 1, len(var)):
            j, t = var[b]
            if i == j or cells(offers[i], s) & cells(offers[j], t):
                q[a, b] = penalty
    return var, q


def anneal(q: np.ndarray, rng: np.random.Generator, sweeps: int = 400, restarts: int = 8) -> np.ndarray:
    n = len(q)
    sym = q + q.T - np.diag(np.diag(q))
    best_x, best_e = np.zeros(n), 0.0
    for _ in range(restarts):
        x = np.zeros(n)
        e = 0.0
        for t in np.geomspace(5.0, 0.01, sweeps):
            for a in rng.permutation(n):
                # Energy change of flipping x[a].
                d = (1 - 2 * x[a]) * (sym[a, a] + sym[a] @ x - sym[a, a] * x[a])
                if d < 0 or rng.random() < np.exp(-d / t):
                    x[a] = 1 - x[a]
                    e += d
        if e < best_e:
            best_x, best_e = x.copy(), e
    return best_x


def main() -> None:
    rng = np.random.default_rng(20261020)
    rows = []
    for trial in range(40):
        offers, fixed = day(rng)
        out = {}
        for name, solve in (("greedy", lambda: greedy(offers, fixed)), ("exact", lambda: exact(offers, fixed))):
            t0 = time.perf_counter()
            plan = solve()
            out[name] = (*objective(offers, plan, fixed), time.perf_counter() - t0)
        t0 = time.perf_counter()
        var, q = qubo(offers, penalty=2 * max(o.value for o in offers))
        x = anneal(q, np.random.default_rng(trial))
        plan = {}
        for a in np.flatnonzero(x):
            i, s = var[a]
            plan.setdefault(i, s)
        out["qubo+sa"] = (*objective(offers, plan, fixed), time.perf_counter() - t0)
        rows.append({"trial": trial, "vars": len(var), **{k: {"value": round(v[0], 3), "broken": v[1], "s": round(v[2], 4)} for k, v in out.items()}})

    def summary(name: str) -> dict[str, float]:
        gaps = [1 - r[name]["value"] / r["exact"]["value"] if r["exact"]["value"] else 0 for r in rows]
        return {
            "optimal_days": sum(abs(r[name]["value"] - r["exact"]["value"]) < 1e-9 for r in rows),
            "mean_gap_pct": round(100 * float(np.mean(gaps)), 2),
            "days_with_broken_rules": sum(r[name]["broken"] > 0 for r in rows),
            "median_ms": round(1000 * float(np.median([r[name]["s"] for r in rows])), 2),
        }

    report = {name: summary(name) for name in ("greedy", "exact", "qubo+sa")}
    report["days"] = len(rows)
    report["median_vars"] = int(np.median([r["vars"] for r in rows]))
    here = Path(__file__).parent
    (here / "results.json").write_text(json.dumps({"summary": report, "days": rows}, indent=1), encoding="utf-8")
    print(json.dumps(report, indent=1))


if __name__ == "__main__":
    main()
