"""Quantum experiments, round 2 (2026-10-20, Brian: "run the experiments again in different ways, coz there has to be a
way to make use of quantum theory here"). Each experiment gives a quantum idea its best known chance. All of it runs on
the Dell's CPU with numpy; nothing touches the app, the server or the P4.

A  Whole-week planning at growing size: greedy (Skye's way), the proven best (an integer programme), simulated
   annealing on the QUBO, and simulated QUANTUM annealing (path-integral Monte Carlo: copies of the plan coupled by a transverse
   field, the classical simulation of quantum tunnelling).
B  A quantum-like predictor with its own learned phase for every (place, time-of-day) context, against a classical
   model with exactly as many learned numbers (a mixing weight per context), on his real moves.
C  A Born machine (a matrix product state, the tensor-network model from quantum physics; probabilities are squared
   amplitudes) learning his whole days hour by hour, against a classical Markov chain, scored on days it never saw.
D  Grover search for free slots: the one proven quantum speed-up, simulated, with what it would and would not buy.

Run:  python research/quantum_spike/round2.py <places.txt>
"""

from __future__ import annotations

import json
import math
import sys
import time
from collections import Counter, defaultdict
from datetime import datetime, timedelta
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).parent))
from experiments import Counts, band, day_kind, interfere, score, visits  # noqa: E402

HERE = Path(__file__).parent
SLOTS = 28  # 08:00-22:00 in half hours


def mcnemar(a: list[int], b: list[int]) -> float:
    """Exact two-sided McNemar p-value for paired right/wrong: how likely a gap this big is by chance alone."""
    n01 = sum(1 for x, y in zip(a, b) if x and not y)
    n10 = sum(1 for x, y in zip(a, b) if y and not x)
    n = n01 + n10
    if n == 0:
        return 1.0
    return min(1.0, 2 * sum(math.comb(n, i) for i in range(min(n01, n10) + 1)) / 2**n)


def better_share(la: list[float], lb: list[float], reps: int = 10_000) -> float:
    """Paired bootstrap: the share of resampled test sets on which a's mean loss is lower than b's."""
    d = np.array(la) - np.array(lb)
    pick = np.random.default_rng(0).integers(0, len(d), (reps, len(d)))
    return float((d[pick].mean(axis=1) < 0).mean())


# =================================================================================================
# A. Whole-week planning
# =================================================================================================


def week(days: int, rng: np.random.Generator) -> tuple[np.ndarray, np.ndarray, list[tuple[int, int, int, int]]]:
    """A week-shaped QUBO. Variables: (day, offer, start, length). Hard rules: one start per offer per day, no overlap,
    nothing on a class. Soft rules across days: gym two days running costs (rest), revision on a day after a gap is
    worth more (spread). Returns the value vector, the pair matrix and the variable list."""
    kinds = [("revision", 4, 5.0), ("gym", 2, 3.0), ("errand", 1, 1.5), ("walk", 1, 1.0), ("laundry", 2, 1.2), ("reading", 2, 2.0)]
    var: list[tuple[int, int, int, int]] = []
    val: list[float] = []
    for d in range(days):
        fixed: set[int] = set()
        for _ in range(int(rng.integers(0, 3))):
            s = int(rng.integers(0, SLOTS - 6))
            fixed |= set(range(s, s + 6))
        for k, (_, length, v) in enumerate(kinds):
            for s in range(0, SLOTS - length + 1, 2):
                if not (set(range(s, s + length)) & fixed):
                    var.append((d, k, s, length))
                    val.append(v * float(rng.uniform(0.8, 1.2)))
    n = len(var)
    value = np.array(val)
    hard = 2.5 * value.max()
    pair = np.zeros((n, n))
    for a in range(n):
        da, ka, sa, la = var[a]
        for b in range(a + 1, n):
            db, kb, sb, lb = var[b]
            if da == db and (ka == kb or (sa < sb + lb and sb < sa + la)):
                pair[a, b] = hard
            elif ka == kb == 1 and abs(da - db) == 1:
                pair[a, b] = 2.0  # gym two days running
            elif ka == kb == 0 and abs(da - db) == 1:
                pair[a, b] = 1.0  # revision every single day is worth less than spread out
    return value, pair, var


def energy(x: np.ndarray, value: np.ndarray, pair: np.ndarray) -> float:
    return float(-value @ x + x @ pair @ x)


def broken(x: np.ndarray, pair: np.ndarray, hard: float) -> int:
    on = np.flatnonzero(x)
    return int(sum(1 for i in on for j in on if i < j and pair[i, j] >= hard))


def greedy(value: np.ndarray, pair: np.ndarray, hard: float) -> np.ndarray:
    x = np.zeros(len(value))
    for i in np.argsort(-value):
        if not np.any((pair[i] + pair[:, i]) * x >= hard):
            x[i] = 1
    return x


def anneal(value: np.ndarray, pair: np.ndarray, rng: np.random.Generator, sweeps: int = 300) -> np.ndarray:
    """Simulated annealing on the QUBO energy: flip one choice at a time, accept worse moves less as it cools."""
    n = len(value)
    sym = pair + pair.T
    x = np.zeros(n)
    best, best_e = x.copy(), 0.0
    e = 0.0
    for t in np.geomspace(4.0, 0.02, sweeps):
        for i in rng.permutation(n):
            d = (1 - 2 * x[i]) * (-value[i] + sym[i] @ x)
            if d < 0 or rng.random() < math.exp(-d / t):
                x[i] = 1 - x[i]
                e += d
                if e < best_e:
                    best, best_e = x.copy(), e
    return best


def quantum_anneal(value: np.ndarray, pair: np.ndarray, rng: np.random.Generator, slices: int = 8, sweeps: int = 150, temp: float = 0.05) -> np.ndarray:
    """Simulated quantum annealing (path-integral Monte Carlo). The plan is copied [slices] times; each copy feels the
    QUBO energy / slices, and neighbouring copies of the same choice are coupled with a strength set by a transverse
    field Gamma that falls from strong (copies free to differ: the plan "tunnels" through barriers) to weak (copies
    forced to agree on one plan). The classical stand-in for what a quantum annealer does physically."""
    n = len(value)
    sym = pair + pair.T
    xs = (rng.random((slices, n)) < 0.02).astype(float)
    best, best_e = np.zeros(n), 0.0
    for g in np.geomspace(3.0, 0.005, sweeps):
        # Coupling between neighbouring copies (Suzuki-Trotter): J = -(T/2) ln tanh(Gamma / (P T)).
        j = -0.5 * temp * math.log(math.tanh(g / (slices * temp)))
        for k in rng.permutation(slices):
            x = xs[k]
            up, down = xs[(k - 1) % slices], xs[(k + 1) % slices]
            for i in rng.permutation(n):
                d_cost = (1 - 2 * x[i]) * (-value[i] + sym[i] @ x) / slices
                s, su, sd = 2 * x[i] - 1, 2 * up[i] - 1, 2 * down[i] - 1
                d_link = 2 * j * s * (su + sd)  # flipping breaks agreement with the neighbours
                d = d_cost + d_link
                if d < 0 or rng.random() < math.exp(-d / (temp * 1.0)):
                    x[i] = 1 - x[i]
        for k in range(slices):
            e = energy(xs[k], value, pair)
            if e < best_e:
                best, best_e = xs[k].copy(), e
    return best


def exact_milp(value: np.ndarray, var: list[tuple[int, int, int, int]], days: int) -> tuple[np.ndarray, bool]:
    """The best a normal computer can do: the same week as an integer programme (scipy's HiGHS), which proves its answer
    is the best. One per kind per day and one per half hour are the hard rules; the gym/revision day-after costs are one
    extra number per pair of days."""
    from scipy.optimize import Bounds, LinearConstraint, milp
    from scipy.sparse import lil_matrix

    n = len(var)
    groups: dict[tuple, list[int]] = defaultdict(list)
    for i, (d, k, s, length) in enumerate(var):
        groups[("kind", d, k)].append(i)
        for t in range(s, s + length):
            groups[("slot", d, t)].append(i)
    soft = [(d, k, w) for d in range(days - 1) for k, w in ((1, 2.0), (0, 1.0))]
    rows: list[tuple[list[int], list[float]]] = [(g, [1.0] * len(g)) for g in groups.values() if len(g) > 1]
    for j, (d, k, _) in enumerate(soft):
        both = groups[("kind", d, k)] + groups[("kind", d + 1, k)]
        rows.append((both + [n + j], [1.0] * len(both) + [-1.0]))
    a = lil_matrix((len(rows), n + len(soft)))
    for r, (idx, coef) in enumerate(rows):
        for i, c in zip(idx, coef):
            a[r, i] = c
    cost = np.concatenate([-value, [w for *_, w in soft]])
    res = milp(cost, constraints=LinearConstraint(a.tocsr(), -np.inf, 1.0), integrality=np.concatenate([np.ones(n), np.zeros(len(soft))]), bounds=Bounds(0, 1))
    return np.round(res.x[:n]), res.status == 0


def experiment_a() -> dict:
    """Each size: greedy, the proven best, and three annealers over three seeds each: ordinary annealing as long as
    round 1, ordinary annealing given as many flips as the quantum one, and simulated quantum annealing."""
    rows = []
    for days in (1, 3, 7, 14, 28):
        rng = np.random.default_rng(100 + days)
        value, pair, var = week(days, rng)
        hard = 2.5 * value.max()
        out: dict = {"days": days, "choices": len(value)}
        t0 = time.perf_counter()
        x, proven = exact_milp(value, var, days)
        best = -energy(x, value, pair)
        out["proven best (integer programme)"] = {"of_best_pct": 100.0, "broken_rules": broken(x, pair, hard), "seconds": round(time.perf_counter() - t0, 3), "proven": proven}
        t0 = time.perf_counter()
        x = greedy(value, pair, hard)
        out["greedy (Skye's way)"] = {"of_best_pct": round(100 * -energy(x, value, pair) / best, 1), "broken_rules": broken(x, pair, hard), "seconds": round(time.perf_counter() - t0, 3)}
        for name, solve in (
            ("annealing", lambda r: anneal(value, pair, r, sweeps=300)),
            ("annealing, as many flips as quantum", lambda r: anneal(value, pair, r, sweeps=1200)),
            ("quantum annealing (simulated)", lambda r: quantum_anneal(value, pair, r)),
        ):
            pct, brk, secs = [], [], []
            for seed in range(3):
                t0 = time.perf_counter()
                x = solve(np.random.default_rng(1000 * days + seed))
                secs.append(time.perf_counter() - t0)
                pct.append(100 * -energy(x, value, pair) / best)
                brk.append(broken(x, pair, hard))
            out[name] = {"of_best_pct": round(float(np.mean(pct)), 1), "worst_seed_pct": round(float(min(pct)), 1), "broken_rules": int(max(brk)), "seconds": round(float(np.mean(secs)), 2)}
        rows.append(out)
        print("A", days, len(value), {k: (v["of_best_pct"], v["seconds"]) for k, v in out.items() if isinstance(v, dict)}, flush=True)
    return {"weeks": rows}


# =================================================================================================
# B. A phase for every context
# =================================================================================================


def experiment_b(path: Path) -> dict:
    vs = visits(path)
    places = sorted({p for p, _ in vs})
    idx = {p: i for i, p in enumerate(places)}
    steps = [(vs[i][0], vs[i][1], vs[i + 1][0]) for i in range(len(vs) - 1)]
    half = len(steps) // 2
    by_place, by_time = Counts(places), Counts(places)
    train: dict[str, list[tuple[np.ndarray, np.ndarray, int]]] = defaultdict(list)
    test: list[tuple[str, np.ndarray, np.ndarray, int]] = []
    for i, (here, when, nxt) in enumerate(steps):
        kp, kt = here, f"{band(when)}|{day_kind(when)}"
        ctx = f"{kp}|{kt}"
        p, q, y = by_place.dist(kp), by_time.dist(kt), idx[nxt]
        (train[ctx].append((p, q, y)) if i < half else test.append((ctx, p, q, y)))
        by_place.learn(kp, nxt)
        by_time.learn(kt, nxt)
    grid_phase = np.linspace(0, 2 * math.pi, 25)
    grid_w = np.linspace(0, 1, 25)
    phase: dict[str, float] = {}
    weight: dict[str, float] = {}
    for ctx, rows in train.items():
        phase[ctx] = float(min(grid_phase, key=lambda th: -sum(math.log(max(interfere(p, q, th)[y], 1e-9)) for p, q, y in rows)))
        weight[ctx] = float(min(grid_w, key=lambda w: -sum(math.log(max((w * p + (1 - w) * q)[y], 1e-9)) for p, q, y in rows)))
    quantum = [(interfere(p, q, phase.get(ctx, 0.0)), y) for ctx, p, q, y in test]
    classical = [(weight.get(ctx, 0.5) * p + (1 - weight.get(ctx, 0.5)) * q, y) for ctx, p, q, y in test]
    used = sorted(v for v in phase.values())
    right_q = [int(np.argmax(d) == y) for d, y in quantum]
    right_c = [int(np.argmax(d) == y) for d, y in classical]
    loss_q = [-math.log(max(d[y], 1e-9)) for d, y in quantum]
    loss_c = [-math.log(max(d[y], 1e-9)) for d, y in classical]
    return {
        "contexts_with_their_own_number": len(phase),
        "phases_learned_rad": [round(v, 2) for v in used],
        "results": [score("quantum-like: a learned phase per context", quantum), score("classical: a learned weight per context", classical)],
        "top_guess_gap_p_value": round(mcnemar(right_q, right_c), 3),
        "quantum_lower_log_loss_share": round(better_share(loss_q, loss_c), 3),
    }


# =================================================================================================
# C. A Born machine for whole days
# =================================================================================================


def days_by_hour(path: Path) -> tuple[list[list[int]], list[str]]:
    vs = visits(path)
    places = sorted({p for p, _ in vs})
    idx = {p: i for i, p in enumerate(places)}
    first, last = vs[0][1].date(), vs[-1][1].date()
    seqs = []
    d = first + timedelta(days=1)
    while d < last:
        row = []
        for h in range(24):
            t = datetime.combine(d, datetime.min.time()) + timedelta(hours=h)
            here = [p for p, at in vs if at <= t]
            row.append(idx[here[-1]] if here else idx["HOME"])
        seqs.append(row)
        d += timedelta(days=1)
    return seqs, places


class MPS:
    """A matrix product state over 24 hours, K places, bond dimension D. P(day) = psi(day)^2 / Z."""

    def __init__(self, length: int, k: int, d: int, rng: np.random.Generator) -> None:
        self.t, self.k, self.d = length, k, d
        self.a = [np.eye(d)[:, None, :].repeat(k, axis=1) + 0.1 * rng.standard_normal((d, k, d)) for _ in range(length)]
        self.l = np.ones(d) / math.sqrt(d)
        self.r = np.ones(d) / math.sqrt(d)

    def psi(self, x: list[int]) -> float:
        v = self.l
        for t, s in enumerate(x):
            v = v @ self.a[t][:, s, :]
        return float(v @ self.r)

    def envs(self) -> tuple[list[np.ndarray], list[np.ndarray], float]:
        m = [np.outer(self.l, self.l)]
        for t in range(self.t):
            m.append(sum(self.a[t][:, s, :].T @ m[-1] @ self.a[t][:, s, :] for s in range(self.k)))
        nn = [np.outer(self.r, self.r)]
        for t in range(self.t - 1, -1, -1):
            nn.append(sum(self.a[t][:, s, :] @ nn[-1] @ self.a[t][:, s, :].T for s in range(self.k)))
        nn = nn[::-1]
        z = float(np.trace(m[self.t] @ nn[self.t]))
        return m, nn, z

    def nll(self, data: list[list[int]]) -> float:
        _, _, z = self.envs()
        return float(np.mean([-math.log(max(self.psi(x) ** 2, 1e-300)) + math.log(z) for x in data]))

    def step(self, data: list[list[int]], lr: float, state: dict) -> None:
        adam(self.a, self.grads(data), lr, state)
        for t in range(self.t):
            self.a[t] /= max(1.0, np.abs(self.a[t]).max())

    def grads(self, data: list[list[int]]) -> list[np.ndarray]:
        m, nn, z = self.envs()
        grads = [np.zeros_like(a) for a in self.a]
        for x in data:
            lefts = [self.l]
            for t in range(self.t):
                lefts.append(lefts[-1] @ self.a[t][:, x[t], :])
            rights = [self.r]
            for t in range(self.t - 1, -1, -1):
                rights.append(self.a[t][:, x[t], :] @ rights[-1])
            rights = rights[::-1]
            p = float(lefts[-1] @ self.r)
            for t in range(self.t):
                grads[t][:, x[t], :] += -2 * np.outer(lefts[t], rights[t + 1]) / p / len(data)
        for t in range(self.t):
            for s in range(self.k):
                grads[t][:, s, :] += 2 * m[t] @ self.a[t][:, s, :] @ nn[t + 1] / z
        return grads


def markov_nll(train: list[list[int]], test: list[list[int]], k: int, alpha: float = 0.5) -> tuple[float, float]:
    """Classical baselines: hour-by-hour frequencies (each hour alone), and a Markov chain (each hour from the last)."""
    freq = [Counter(x[t] for x in train) for t in range(24)]
    trans = [Counter((x[t - 1], x[t]) for x in train) for t in range(1, 24)]
    out_f, out_m = [], []
    for x in test:
        lf = sum(-math.log((freq[t][x[t]] + alpha) / (len(train) + alpha * k)) for t in range(24))
        lm = -math.log((freq[0][x[0]] + alpha) / (len(train) + alpha * k))
        for t in range(1, 24):
            c = trans[t - 1]
            row = sum(v for (a, _), v in c.items() if a == x[t - 1])
            lm += -math.log((c[(x[t - 1], x[t])] + alpha) / (row + alpha * k))
        out_f.append(lf)
        out_m.append(lm)
    return float(np.mean(out_f)), float(np.mean(out_m))


def experiment_c(path: Path) -> dict:
    seqs, places = days_by_hour(path)
    k = len(places)
    half = len(seqs) // 2
    train, test = seqs[:half], seqs[half:]
    freq_nll, markov = markov_nll(train, test, k)
    out = {"days": len(seqs), "train_days": len(train), "test_days": len(test), "places": k,
           "classical_per_hour_frequency_nll": round(freq_nll, 2), "classical_markov_chain_nll": round(markov, 2), "born_machine": []}
    for d in (2, 4):
        rng = np.random.default_rng(d)
        mps = MPS(24, k, d, rng)
        state: dict = {}
        t0 = time.perf_counter()
        for _ in range(300):
            mps.step(train, 0.02, state)
        out["born_machine"].append({"bond_dimension": d, "parameters": 24 * d * k * d, "train_nll": round(mps.nll(train), 2), "test_nll": round(mps.nll(test), 2), "seconds": round(time.perf_counter() - t0, 1)})
        print("C", d, out["born_machine"][-1], flush=True)
    return out


def markov_mps(train: list[list[int]], k: int, rng: np.random.Generator, noise: float, alpha: float = 0.5) -> MPS:
    """A Born machine that starts as exactly the Markov chain: bond dimension K, amplitudes the square roots of the
    chain's smoothed probabilities (so psi^2 is the chain's probability and Z = 1), plus a little noise so training
    can leave the chain's shape. Every tensor entry is free, so it can learn what a chain cannot (memory beyond one
    hour, and amplitudes of either sign that cancel)."""
    mps = MPS(24, k, k, rng)
    mps.l, mps.r = np.eye(k)[0], np.ones(k)
    first = Counter(x[0] for x in train)
    a0 = noise * rng.standard_normal((k, k, k))
    for s in range(k):
        a0[0, s, s] += math.sqrt((first[s] + alpha) / (len(train) + alpha * k))
    mps.a[0] = a0
    for t in range(1, 24):
        c = Counter((x[t - 1], x[t]) for x in train)
        at = noise * rng.standard_normal((k, k, k))
        for a in range(k):
            row = sum(c[(a, s)] for s in range(k))
            for s in range(k):
                at[a, s, s] += math.sqrt((c[(a, s)] + alpha) / (row + alpha * k))
        mps.a[t] = at
    return mps


def experiment_c2(path: Path) -> dict:
    """The fair second try: start the Born machine AS the Markov chain, then let it train on the first two thirds of the
    training days, stopping where the last third (never trained on) stops improving. Scored on the same test days."""
    seqs, places = days_by_hour(path)
    k = len(places)
    half = len(seqs) // 2
    train, test = seqs[:half], seqs[half:]
    cut = (2 * len(train)) // 3
    fit, val = train[:cut], train[cut:]
    _, markov_test = markov_nll(train, test, k)
    _, markov_fit_only = markov_nll(fit, test, k)
    out = {"fit_days": len(fit), "check_days": len(val), "test_days": len(test), "markov_chain_test_nll": round(markov_test, 2), "markov_chain_from_fit_days_only_test_nll": round(markov_fit_only, 2), "runs": []}
    for lr in (0.001, 0.003, 0.01):
        rng = np.random.default_rng(7)
        mps = markov_mps(fit, k, rng, noise=1e-3)
        start_test = mps.nll(test)
        state: dict = {}
        best = (mps.nll(val), 0, [a.copy() for a in mps.a])
        for step in range(1, 201):
            mps.step(fit, lr, state)
            if step % 5 == 0:
                v = mps.nll(val)
                if v < best[0]:
                    best = (v, step, [a.copy() for a in mps.a])
        mps.a = best[2]
        out["runs"].append({"learning_rate": lr, "start_test_nll": round(start_test, 2), "steps_kept": best[1], "check_nll": round(best[0], 2), "test_nll": round(mps.nll(test), 2)})
        print("C2", out["runs"][-1], flush=True)
    return out


def unsigned(mps: MPS) -> MPS:
    """The same Born machine with every amplitude made positive: no path can cancel another any more."""
    twin = MPS(mps.t, mps.k, mps.d, np.random.default_rng(0))
    twin.a, twin.l, twin.r = [np.abs(a) for a in mps.a], np.abs(mps.l), np.abs(mps.r)
    return twin


def experiment_c3(path: Path) -> dict:
    """Is C2's gain quantum, or just more smoothing? Three checks, all chosen on the check days only:
    1. the Markov chain with its own smoothing tuned on the check days (the fair classical rival);
    2. the Born machine's settings (learning rate, steps) chosen on the check days, then retrained the same way on all
       training days and scored on the test days;
    3. that Born machine with its signs removed: if it predicts as well, cancelling paths played no part."""
    seqs, places = days_by_hour(path)
    k = len(places)
    half = len(seqs) // 2
    train, test = seqs[:half], seqs[half:]
    cut = (2 * len(train)) // 3
    fit, val = train[:cut], train[cut:]
    alphas = (0.05, 0.1, 0.25, 0.5, 1.0, 2.0, 4.0, 8.0)
    alpha = min(alphas, key=lambda a: markov_nll(fit, val, k, a)[1])
    markov_tuned = markov_nll(train, test, k, alpha)[1]
    # Born machine: pick learning rate and steps on the check days, starting from the tuned chain.
    best = (math.inf, 0.0, 0)
    for lr in (0.0003, 0.001, 0.003):
        mps = markov_mps(fit, k, np.random.default_rng(7), noise=1e-3, alpha=alpha)
        state: dict = {}
        if mps.nll(val) < best[0]:
            best = (mps.nll(val), lr, 0)
        for step in range(1, 61):
            mps.step(fit, lr, state)
            v = mps.nll(val)
            if v < best[0]:
                best = (v, lr, step)
    _, lr, steps = best
    mps = markov_mps(train, k, np.random.default_rng(7), noise=1e-3, alpha=alpha)
    start = mps.nll(test)
    state = {}
    for _ in range(steps):
        mps.step(train, lr, state)
    born = mps.nll(test)
    # Per test day, so the gap can be checked against chance.
    _, _, z = mps.envs()
    born_days = [-math.log(max(mps.psi(x) ** 2, 1e-300)) + math.log(z) for x in test]
    chain = markov_mps(train, k, np.random.default_rng(7), noise=0.0, alpha=alpha)
    chain_days = [-math.log(max(chain.psi(x) ** 2, 1e-300)) for x in test]
    out = {"smoothing_chosen": alpha, "markov_chain_default_smoothing_test_nll": round(markov_nll(train, test, k)[1], 2), "markov_chain_tuned_test_nll": round(markov_tuned, 2),
           "born_settings_chosen": {"learning_rate": lr, "steps": steps}, "born_start_test_nll": round(start, 2), "born_trained_test_nll": round(born, 2),
           "born_without_signs_test_nll": round(unsigned(mps).nll(test), 2),
           "born_beats_chain_share": round(better_share(born_days, chain_days), 3), "test_days": len(test)}
    print("C3", out, flush=True)
    return out


def experiment_c4(path: Path) -> dict:
    """The decider: 5-fold cross-validation over all his days (each day is scored once, by models that never saw it).
    Each method gets the same freedom: the Markov chain tries 8 smoothings, the Born machine (started as the chain)
    tries 6 training lengths at 2 learning rates. Each is reported at its best setting, and the best Born machine is
    also scored with its signs removed."""
    seqs, places = days_by_hour(path)
    k = len(places)
    folds = [list(range(i, len(seqs), 5)) for i in range(5)]
    alphas = (0.05, 0.1, 0.25, 0.5, 1.0, 2.0, 4.0, 8.0)
    plans = [(lr, n) for lr in (0.001, 0.003) for n in (0, 5, 10, 20, 40, 80)]
    chain: dict[float, list[float]] = defaultdict(list)
    born: dict[tuple[float, int], list[float]] = defaultdict(list)
    born_unsigned: dict[tuple[float, int], list[float]] = defaultdict(list)
    for held in folds:
        train = [x for i, x in enumerate(seqs) if i not in held]
        test = [seqs[i] for i in held]
        for a in alphas:
            for x in test:
                chain[a].append(markov_nll(train, [x], k, a)[1])
        for lr in (0.001, 0.003):
            mps = markov_mps(train, k, np.random.default_rng(7), noise=1e-3)
            state: dict = {}
            done = 0
            for n in (0, 5, 10, 20, 40, 80):
                while done < n:
                    mps.step(train, lr, state)
                    done += 1
                _, _, z = mps.envs()
                flat = unsigned(mps)
                _, _, zf = flat.envs()
                for x in test:
                    born[(lr, n)].append(-math.log(max(mps.psi(x) ** 2, 1e-300)) + math.log(z))
                    born_unsigned[(lr, n)].append(-math.log(max(flat.psi(x) ** 2, 1e-300)) + math.log(zf))
    best_a = min(alphas, key=lambda a: np.mean(chain[a]))
    best_p = min(plans, key=lambda p: np.mean(born[p]))
    out = {"days": len(seqs), "folds": 5,
           "markov_chain_by_smoothing": {str(a): round(float(np.mean(chain[a])), 2) for a in alphas},
           "born_machine_by_setting": {f"lr {lr}, {n} steps": round(float(np.mean(born[(lr, n)])), 2) for lr, n in plans},
           "best_markov": {"smoothing": best_a, "nll": round(float(np.mean(chain[best_a])), 2)},
           "best_born": {"learning_rate": best_p[0], "steps": best_p[1], "nll": round(float(np.mean(born[best_p])), 2), "nll_without_signs": round(float(np.mean(born_unsigned[best_p])), 2)},
           "born_beats_chain_share": round(better_share(born[best_p], chain[best_a]), 3),
           "born_beats_unsigned_share": round(better_share(born[best_p], born_unsigned[best_p]), 3)}
    print("C4", out, flush=True)
    return out

class PlainTT:
    """The classical twin of the Born machine: the same chain of 24 tensors with the same bond dimension, but every
    number is a non-negative weight and P(day) is the sum over hidden paths of their products (a hidden Markov model
    that changes by hour). Paths can only add; nothing cancels."""

    def __init__(self, a: list[np.ndarray], l: np.ndarray, r: np.ndarray) -> None:
        self.a, self.l, self.r = a, l, r
        self.t = len(a)

    def p(self, x: list[int]) -> float:
        v = self.l
        for t, s in enumerate(x):
            v = v @ self.a[t][:, s, :]
        return float(v @ self.r)

    def zs(self) -> tuple[list[np.ndarray], list[np.ndarray], float]:
        sums = [a.sum(axis=1) for a in self.a]
        left = [self.l]
        for t in range(self.t):
            left.append(left[-1] @ sums[t])
        right = [self.r]
        for t in range(self.t - 1, -1, -1):
            right.append(sums[t] @ right[-1])
        right = right[::-1]
        return left, right, float(left[-1] @ self.r)

    def nll_each(self, data: list[list[int]]) -> list[float]:
        _, _, z = self.zs()
        return [-math.log(max(self.p(x), 1e-300)) + math.log(z) for x in data]

    def grads(self, data: list[list[int]]) -> list[np.ndarray]:
        lz, rz, z = self.zs()
        grads = [np.zeros_like(a) for a in self.a]
        for x in data:
            lefts = [self.l]
            for t in range(self.t):
                lefts.append(lefts[-1] @ self.a[t][:, x[t], :])
            rights = [self.r]
            for t in range(self.t - 1, -1, -1):
                rights.append(self.a[t][:, x[t], :] @ rights[-1])
            rights = rights[::-1]
            px = float(lefts[-1] @ self.r)
            for t in range(self.t):
                grads[t][:, x[t], :] -= np.outer(lefts[t], rights[t + 1]) / px / len(data)
        for t in range(self.t):
            grads[t] += (np.outer(lz[t], rz[t + 1]) / z)[:, None, :]
        return grads

    def step(self, data: list[list[int]], lr: float, state: dict) -> None:
        adam(self.a, self.grads(data), lr, state)
        for t in range(self.t):
            np.clip(self.a[t], 0.0, None, out=self.a[t])
            self.a[t] /= max(1.0, self.a[t].max())


def adam(params: list[np.ndarray], grads: list[np.ndarray], lr: float, state: dict) -> None:
    state.setdefault("m", [np.zeros_like(a) for a in params])
    state.setdefault("v", [np.zeros_like(a) for a in params])
    state["n"] = state.get("n", 0) + 1
    b1, b2 = 0.9, 0.999
    for t in range(len(params)):
        state["m"][t] = b1 * state["m"][t] + (1 - b1) * grads[t]
        state["v"][t] = b2 * state["v"][t] + (1 - b2) * grads[t] ** 2
        mh = state["m"][t] / (1 - b1 ** state["n"])
        vh = state["v"][t] / (1 - b2 ** state["n"])
        params[t] -= lr * mh / (np.sqrt(vh) + 1e-8)


def markov_plain(train: list[list[int]], k: int, rng: np.random.Generator, noise: float, alpha: float = 0.5) -> PlainTT:
    """The classical twin started as exactly the Markov chain (weights = the chain's probabilities)."""
    first = Counter(x[0] for x in train)
    a = [noise * np.abs(rng.standard_normal((k, k, k))) for _ in range(24)]
    for s in range(k):
        a[0][0, s, s] += (first[s] + alpha) / (len(train) + alpha * k)
    for t in range(1, 24):
        c = Counter((x[t - 1], x[t]) for x in train)
        for i in range(k):
            row = sum(c[(i, s)] for s in range(k))
            for s in range(k):
                a[t][i, s, s] += (c[(i, s)] + alpha) / (row + alpha * k)
    return PlainTT(a, np.eye(k)[0], np.ones(k))


def born_each(mps: MPS, data: list[list[int]]) -> list[float]:
    _, _, z = mps.envs()
    return [-math.log(max(mps.psi(x) ** 2, 1e-300)) + math.log(z) for x in data]


STEPS = (0, 5, 10, 20, 40, 80)
RATES = (0.001, 0.003, 0.01)
ALPHAS = (0.05, 0.1, 0.25, 0.5, 1.0, 2.0, 4.0)


def curve(kind: str, train: list[list[int]], test: list[list[int]], k: int, lr: float) -> dict[int, list[float]]:
    """Held-out loss per test day after each training length in STEPS, for one model kind and learning rate."""
    rng = np.random.default_rng(7)
    model = markov_mps(train, k, rng, noise=1e-3) if kind == "born" else markov_plain(train, k, rng, noise=1e-3)
    state: dict = {}
    out, done = {}, 0
    for n in STEPS:
        while done < n:
            model.step(train, lr, state)
            done += 1
        out[n] = born_each(model, test) if kind == "born" else model.nll_each(test)
    return out


def chosen(kind: str, train: list[list[int]], k: int) -> tuple | float:
    """A setting picked by 3-fold cross-validation inside [train] only."""
    inner = [list(range(i, len(train), 3)) for i in range(3)]
    score: dict = defaultdict(float)
    for held in inner:
        fit = [x for i, x in enumerate(train) if i not in held]
        val = [train[i] for i in held]
        if kind == "markov":
            for a in ALPHAS:
                score[a] += sum(markov_nll(fit, [x], k, a)[1] for x in val)
        else:
            for lr in RATES:
                for n, losses in curve(kind, fit, val, k, lr).items():
                    score[(lr, n)] += sum(losses)
    return min(score, key=score.get)


def experiment_c5(path: Path) -> dict:
    """The strict test (nested cross-validation): every day of his month is scored once, by models that never saw it,
    and each model's setting is chosen without looking at that day either. Three models, each started from the same
    Markov chain and given the same choices: the Markov chain (its smoothing tuned), the classical twin (non-negative
    weights, paths only add) and the Born machine (amplitudes that can cancel)."""
    seqs, places = days_by_hour(path)
    k = len(places)
    folds = [list(range(i, len(seqs), 5)) for i in range(5)]
    loss: dict[str, list[float]] = defaultdict(list)
    picks: dict[str, list] = defaultdict(list)
    t0 = time.perf_counter()
    for held in folds:
        train = [x for i, x in enumerate(seqs) if i not in held]
        test = [seqs[i] for i in held]
        a = chosen("markov", train, k)
        picks["markov"].append(a)
        loss["markov chain (smoothing tuned)"] += [markov_nll(train, [x], k, a)[1] for x in test]
        for kind, name in (("plain", "classical twin (weights only add)"), ("born", "Born machine (amplitudes can cancel)")):
            lr, n = chosen(kind, train, k)
            picks[kind].append((lr, n))
            loss[name] += curve(kind, train, test, k, lr)[n]
        print("C5 fold", len(picks["markov"]), {m: round(float(np.mean(v)), 2) for m, v in loss.items()}, flush=True)
    names = list(loss)
    out = {"days": len(seqs), "seconds": round(time.perf_counter() - t0, 1),
           "nll_per_day": {m: round(float(np.mean(v)), 2) for m, v in loss.items()},
           "settings_chosen": {m: [str(x) for x in v] for m, v in picks.items()},
           "born_beats_markov_share": round(better_share(loss[names[2]], loss[names[0]]), 3),
           "born_beats_twin_share": round(better_share(loss[names[2]], loss[names[1]]), 3),
           "twin_beats_markov_share": round(better_share(loss[names[1]], loss[names[0]]), 3),
           "born_days_better_than_markov": int(sum(b < m for b, m in zip(loss[names[2]], loss[names[0]])))}
    print("C5", out, flush=True)
    return out

# =================================================================================================
# D. Grover search for free slots
# =================================================================================================


def experiment_d(seed: int = 3) -> dict:
    """A week of half-hour slots (256 of them, 8 qubits). Marked: the few slots free for a 2-hour revision at the
    library. Grover's algorithm rotates the amplitudes toward the marked slots in about (pi/4) sqrt(N/M) checks."""
    rng = np.random.default_rng(seed)
    n = 8
    big = 1 << n
    marked = np.zeros(big, bool)
    marked[rng.choice(big, size=3, replace=False)] = True
    m = int(marked.sum())
    k = int(math.floor(math.pi / 4 * math.sqrt(big / m)))
    psi = np.full(big, 1 / math.sqrt(big))
    t0 = time.perf_counter()
    for _ in range(k):
        psi[marked] *= -1  # the oracle: flip the sign of a free slot
        psi = 2 * psi.mean() - psi  # inversion about the mean
    sim_s = time.perf_counter() - t0
    p = float((psi[marked] ** 2).sum())
    t1 = time.perf_counter()
    _ = np.flatnonzero(marked)
    scan_s = time.perf_counter() - t1
    return {"slots": big, "qubits": n, "free_slots": m, "grover_checks": k, "classical_expected_checks": round((big + 1) / (m + 1), 1),
            "grover_success_chance": round(p, 3), "simulation_seconds": round(sim_s, 6), "classical_scan_seconds": round(scan_s, 6),
            "checks_at_a_million_slots": {"grover": int(math.pi / 4 * math.sqrt(1e6 / 3)), "classical": int(1e6 / 4)}}


def main() -> None:
    """python round2.py <places.txt> [a b c c2 c3 c4 c5 d]: the named experiments only (all by default), merged into the
    results file."""
    path = Path(sys.argv[1])
    only = set(sys.argv[2:]) or {"a", "b", "c", "c2", "c3", "c4", "c5", "d"}
    out_file = HERE / "round2_results.json"
    res = json.loads(out_file.read_text(encoding="utf-8")) if out_file.exists() else {}
    res["run_at"] = datetime.now().isoformat(timespec="seconds")
    runs = {"d": experiment_d, "b": lambda: experiment_b(path), "c": lambda: experiment_c(path), "c2": lambda: experiment_c2(path), "c3": lambda: experiment_c3(path), "c4": lambda: experiment_c4(path), "c5": lambda: experiment_c5(path), "a": experiment_a}
    for name, run in runs.items():
        if name in only:
            res[name] = run()
            print(name.upper(), json.dumps(res[name])[:600], flush=True)
    out_file.write_text(json.dumps(res, indent=1), encoding="utf-8")
    print("done", flush=True)


if __name__ == "__main__":
    main()
