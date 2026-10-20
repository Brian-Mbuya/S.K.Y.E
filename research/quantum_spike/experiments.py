"""Quantum-simulation experiments 2-4 for Skye (2026-10-20, Brian: "begin the experiments, record").

Everything here is ordinary computation on the Dell's CPU (numpy). Where a "quantum circuit" is
simulated, it is a statevector simulation: the list of 2^n complex amplitudes a real chip would
hold is kept in memory and every gate is a matrix multiplication on it. No qubits, no GPU, nothing
touches the live app or the P4.

E2  Next place, from his real place log (Dell context_events, exported outside the repo):
    Skye-style single best guess (transition counts) vs a full probability spread (Bayesian,
    "superposition" as ordinary maths). Scored prequentially: predict, then learn the answer.
E3  The same prediction with a simulated quantum circuit: two context states (where he is; the
    time of day) prepared as amplitudes and combined through an ancilla qubit with a phase, so
    they can interfere. Compared with combining the same two as ordinary probabilities.
E4  QAOA, the algorithm a quantum computer would run to plan a day, simulated on a tiny day and
    compared with the exact answer.

Run:  python research/quantum_spike/experiments.py <places.txt>
"""

from __future__ import annotations

import json
import math
import sys
import time
from collections import Counter, defaultdict
from datetime import datetime
from pathlib import Path

import numpy as np

HERE = Path(__file__).parent


# --- his visits ----------------------------------------------------------------------------------


def visits(path: Path) -> list[tuple[str, datetime]]:
    """Readings collapsed to stays: a new stay when the place changes (held at least 5 min, as Skye's PlaceDwell)."""
    rows = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if "|" not in line:
            continue
        at, feats = line.split("|", 1)
        try:
            place = json.loads(feats).get("place")
            when = datetime.fromisoformat(at.strip()[:19])
        except (ValueError, AttributeError):
            continue
        if place and place != "UNKNOWN":
            rows.append((place, when))
    out: list[tuple[str, datetime]] = []
    cand: tuple[str, datetime] | None = None
    for place, when in rows:
        if out and place == out[-1][0]:
            cand = None
            continue
        if cand is None or cand[0] != place:
            cand = (place, when)
        if (when - cand[1]).total_seconds() >= 300 or (out == []):
            out.append(cand)
            cand = None
    return out


def band(t: datetime) -> str:
    h = t.hour
    return "night" if h < 6 else "morning" if h < 12 else "afternoon" if h < 17 else "evening" if h < 21 else "late"


def day_kind(t: datetime) -> str:
    return "weekend" if t.weekday() >= 5 else "weekday"


# --- the predictors (all prequential: predict, then learn) -------------------------------------


class Counts:
    """Dirichlet-smoothed counts of next place given a context key."""

    def __init__(self, places: list[str], alpha: float = 0.5) -> None:
        self.places, self.alpha = places, alpha
        self.c: dict[str, Counter[str]] = defaultdict(Counter)

    def dist(self, key: str) -> np.ndarray:
        c = self.c[key]
        v = np.array([c[p] + self.alpha for p in self.places], dtype=float)
        return v / v.sum()

    def n(self, key: str) -> int:
        return sum(self.c[key].values())

    def learn(self, key: str, nxt: str) -> None:
        self.c[key][nxt] += 1


def interfere(p: np.ndarray, q: np.ndarray, theta: float) -> np.ndarray:
    """A simulated circuit: |a> = sum sqrt(p_i)|i>, |b> = sum sqrt(q_i)|i> on log2(K) qubits, an ancilla qubit in
    (|0>+|1>)/sqrt2 selecting which state is prepared, a phase theta on the |1> branch, a Hadamard on the ancilla,
    and the ancilla measured as 0. The register is then proportional to |a> + e^{i theta}|b>: the two contexts'
    amplitudes add, and can cancel or reinforce. Returns the measurement probabilities |amplitude|^2."""
    k = len(p)
    n = max(1, math.ceil(math.log2(k)))
    dim = 1 << n
    a = np.zeros(dim, complex)
    b = np.zeros(dim, complex)
    a[:k] = np.sqrt(p)
    b[:k] = np.sqrt(q)
    # State after the controlled preparation: (|0>|a> + e^{i theta}|1>|b>) / sqrt2, as a 2 x dim block.
    state = np.stack([a, np.exp(1j * theta) * b]) / math.sqrt(2)
    h = np.array([[1, 1], [1, -1]]) / math.sqrt(2)
    state = h @ state  # the Hadamard on the ancilla
    reg = state[0]  # measure the ancilla, keep outcome 0
    probs = np.abs(reg[:k]) ** 2
    s = probs.sum()
    return probs / s if s > 0 else np.full(k, 1 / k)


def score(name: str, preds: list[tuple[np.ndarray, int]]) -> dict[str, float]:
    acc = np.mean([int(np.argmax(d) == y) for d, y in preds])
    ll = -np.mean([math.log(max(d[y], 1e-9)) for d, y in preds])
    brier = np.mean([np.sum((d - np.eye(len(d))[y]) ** 2) for d, y in preds])
    # Calibration of the top guess: mean said vs how often it was right, by 5 bins.
    tops = [(float(np.max(d)), int(np.argmax(d) == y)) for d, y in preds]
    bins = []
    for lo in np.arange(0, 1, 0.2):
        inb = [t for t in tops if lo <= t[0] < lo + 0.2 or (lo >= 0.8 and t[0] == 1.0)]
        if inb:
            bins.append(abs(np.mean([t[0] for t in inb]) - np.mean([t[1] for t in inb])) * len(inb))
    ece = sum(bins) / len(tops)
    return {"model": name, "n": len(preds), "top_guess_right": round(float(acc), 3), "log_loss": round(float(ll), 3), "brier": round(float(brier), 3), "calibration_gap": round(float(ece), 3)}


def experiment_2_3(path: Path) -> dict:
    vs = visits(path)
    places = sorted({p for p, _ in vs})
    idx = {p: i for i, p in enumerate(places)}
    steps = [(vs[i][0], vs[i][1], vs[i + 1][0]) for i in range(len(vs) - 1)]
    half = len(steps) // 2
    # Skye-style: the next place from where he is; one guess, its count share as the "confidence".
    by_place = Counts(places)
    by_time = Counts(places)
    by_both = Counts(places)
    single, spread, quantum, mixture = [], [], [], []
    thetas = np.linspace(0, math.pi, 13)
    tune: list[tuple[np.ndarray, np.ndarray, int]] = []
    best_theta = math.pi / 2
    t0 = time.perf_counter()
    for i, (here, when, nxt) in enumerate(steps):
        y = idx[nxt]
        kp, kt, kb = here, f"{band(when)}|{day_kind(when)}", f"{here}|{band(when)}|{day_kind(when)}"
        if i >= half:
            # 1. Skye today: one best guess from the place alone, everything else spread thin.
            d = by_place.dist(kp)
            one = np.full(len(places), (1 - d.max()) / max(1, len(places) - 1))
            one[int(np.argmax(d))] = d.max()
            single.append((one, y))
            # 2. A full spread: the specific context when it has seen enough, else back off to the place.
            nb = by_both.n(kb)
            w = nb / (nb + 5)
            spread.append((w * by_both.dist(kb) + (1 - w) * by_place.dist(kp), y))
            # 3. The same two contexts as a simulated circuit, with the phase tuned on the first half.
            quantum.append((interfere(by_place.dist(kp), by_time.dist(kt), best_theta), y))
            # 3b. ...and as ordinary probabilities (an even mixture): the fair classical comparison.
            mixture.append((0.5 * by_place.dist(kp) + 0.5 * by_time.dist(kt), y))
        else:
            tune.append((by_place.dist(kp), by_time.dist(kt), y))
            if i == half - 1:
                best_theta = min(thetas, key=lambda th: -np.mean([math.log(max(interfere(p, q, th)[yy], 1e-9)) for p, q, yy in tune]))
        by_place.learn(kp, nxt)
        by_time.learn(kt, nxt)
        by_both.learn(kb, nxt)
    seconds = time.perf_counter() - t0
    return {
        "readings_to_visits": {"visits": len(vs), "moves_scored": len(steps) - half, "places": places, "first": vs[0][1].isoformat(), "last": vs[-1][1].isoformat()},
        "e2": [score("Skye-style single guess (place only)", single), score("full probability spread (place + time, Bayesian)", spread)],
        "e3": [score(f"simulated circuit with interference (phase {best_theta:.2f} rad)", quantum), score("same two contexts as ordinary probabilities", mixture)],
        "qubits": max(1, math.ceil(math.log2(len(places)))) + 1,
        "seconds": round(seconds, 2),
    }


# --- E4: QAOA on a tiny day ----------------------------------------------------------------------


def experiment_4(seed: int = 7) -> dict:
    """A tiny day: 4 offers x 2 start choices each = 8 binary variables (8 qubits, 256 amplitudes). QUBO energy:
    -value for each choice, a penalty for two starts of one offer and for overlaps. QAOA depth p: alternate the
    cost phase exp(-i gamma C) and the mixer exp(-i beta X) on every qubit, angles tuned by a grid search; then
    the chance that one measurement gives the best day."""
    rng = np.random.default_rng(seed)
    n = 8
    value = rng.uniform(1, 5, size=n)
    overlaps = {(0, 2), (1, 4), (3, 6), (5, 7), (2, 5)}
    same = {(0, 1), (2, 3), (4, 5), (6, 7)}
    pen = 2 * value.max()

    def energy(bits: np.ndarray) -> float:
        e = -float(value @ bits)
        for i, j in overlaps | same:
            e += pen * bits[i] * bits[j]
        return e

    states = np.array([[(s >> k) & 1 for k in range(n)] for s in range(1 << n)])
    cost = np.array([energy(b) for b in states])
    best = cost.min()
    best_states = np.isclose(cost, best)

    def run(gammas: list[float], betas: list[float]) -> np.ndarray:
        psi = np.full(1 << n, 1 / math.sqrt(1 << n), complex)
        for g, b in zip(gammas, betas):
            psi = psi * np.exp(-1j * g * cost)
            # exp(-i b X) on each qubit
            c, s = math.cos(b), -1j * math.sin(b)
            for q in range(n):
                psi = psi.reshape(-1, 2, 1 << q)
                a0, a1 = psi[:, 0, :].copy(), psi[:, 1, :].copy()
                psi[:, 0, :] = c * a0 + s * a1
                psi[:, 1, :] = s * a0 + c * a1
                psi = psi.reshape(-1)
        return np.abs(psi) ** 2

    out = []
    t0 = time.perf_counter()
    grid = np.linspace(0.05, 1.5, 12)
    for p in (1, 2):
        best_p, best_ang = 0.0, None
        if p == 1:
            for g in grid / pen:
                for b in grid:
                    pr = run([g], [b])[best_states].sum()
                    if pr > best_p:
                        best_p, best_ang = pr, ([g], [b])
        else:
            g1, b1 = best_ang_1  # noqa: F821 (set below on the p=1 pass)
            for g in grid / pen:
                for b in grid:
                    pr = run([g1[0], g], [b1[0], b])[best_states].sum()
                    if pr > best_p:
                        best_p, best_ang = pr, ([g1[0], g], [b1[0], b])
        if p == 1:
            best_ang_1 = best_ang  # noqa: F841
        out.append({"depth": p, "chance_one_shot_is_best_day": round(float(best_p), 3), "shots_for_95pct": int(math.ceil(math.log(0.05) / math.log(1 - best_p))) if 0 < best_p < 1 else 1})
    seconds = time.perf_counter() - t0
    t1 = time.perf_counter()
    _ = cost.min()  # the exact answer: look at all 256 days
    exact_s = time.perf_counter() - t1
    return {"qubits": n, "amplitudes": 1 << n, "random_guess_chance": round(float(best_states.mean()), 4), "qaoa": out, "simulation_seconds": round(seconds, 2), "exact_seconds": round(exact_s, 6)}


def main() -> None:
    path = Path(sys.argv[1])
    res = {"run_at": datetime.now().isoformat(timespec="seconds"), "e2_e3": experiment_2_3(path), "e4": experiment_4()}
    (HERE / "experiments_results.json").write_text(json.dumps(res, indent=1), encoding="utf-8")
    print(json.dumps(res, indent=1))


if __name__ == "__main__":
    main()
