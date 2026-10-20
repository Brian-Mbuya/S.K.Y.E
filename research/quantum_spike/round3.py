"""Round 3 of the experiments (2026-10-20). Brian sent a list of ideas from quantum theory and beyond and said: "let's
also experiment with these ... find all possible ways and a failure means you just haven't found the best method".
So every idea gets several variants, each against the strongest ordinary rival with the same freedom, scored on days
the model never saw. CPU, numpy and scipy only; nothing touches the app, the server or the P4.

T  Tensor networks, more ways: repeated strict tests, weekday/weekend carried through the day, half-hour slots,
   bigger bonds (a complex Born machine of bond D is a real one of bond 2D, so bond 12 covers it).
Q  Interference with context: a phase per situation, a phase and a weight, a phase per situation and place, with the
   48 hours before his CATs as a context; each against the classical pooling with as many numbers.
W  Quantum walks on his place graph: a quantum walk, a quantum stochastic walk (which is the classical walk at
   omega = 1) and the classical walk, also by hour band, predicting 1 to 3 hours ahead.
B  Bayesian calibration: fixed smoothing, smoothing learned from his past (empirical Bayes), a hierarchy backing off
   from (place, hour) to (place, band) to place, temperature scaling, a Bayesian mixture of depths.
D  Durations: does knowing how long he has been somewhere (semi-Markov) predict the next hours better than the
   hour-by-hour chain or the whole-day tensor networks conditioned on his day so far?
S  Surprise: which of his days were unusual, can each model catch planted oddities, and was today unusual?
M  Replanning (model predictive control): offers placed where he will be, planned once in the morning or again every
   hour from where he really is, greedy or exact, with the chain or the tensor network as the forecast.

Run:  python research/quantum_spike/round3.py <places.txt> [t t2 t3 th q w b d s m]
"""

from __future__ import annotations

import json
import math
import sys
import time
from bisect import bisect_right
from collections import defaultdict
from datetime import date, datetime, timedelta
from itertools import product
from pathlib import Path

import numpy as np
from scipy.linalg import expm
from scipy.optimize import minimize

sys.path.insert(0, str(Path(__file__).parent))
from experiments import visits  # noqa: E402
from round2 import MPS, PlainTT, adam, better_share  # noqa: E402

HERE = Path(__file__).parent
CATS = [datetime(2026, 9, 24, 10), datetime(2026, 10, 5, 13)]  # his two CATs in the log's month (Dell assessments)
ALPHAS = (0.05, 0.1, 0.25, 0.5, 1.0, 2.0)
RATES = (0.0003, 0.001, 0.003)
STEPS = (0, 5, 10, 20, 40)


# =================================================================================================
# His days
# =================================================================================================


class Days:
    def __init__(self, path: Path, minutes: int = 60) -> None:
        vs = visits(path)
        self.places = sorted({p for p, _ in vs})
        self.k = len(self.places)
        idx = {p: i for i, p in enumerate(self.places)}
        times = [t for _, t in vs]
        last_seen = max(datetime.fromisoformat(line.split("|", 1)[0].strip()[:19]) for line in path.read_text(encoding="utf-8").splitlines() if "|" in line)
        per = 24 * 60 // minutes

        def at(t: datetime) -> int:
            i = bisect_right(times, t) - 1
            return idx[vs[i][0]] if i >= 0 else idx["HOME"]

        self.dates: list[date] = []
        self.seqs: list[list[int]] = []
        d = vs[0][1].date() + timedelta(days=1)
        while d < last_seen.date():
            start = datetime.combine(d, datetime.min.time())
            self.seqs.append([at(start + timedelta(minutes=m * minutes)) for m in range(per)])
            self.dates.append(d)
            d += timedelta(days=1)
        start = datetime.combine(last_seen.date(), datetime.min.time())
        upto = int((last_seen - start).total_seconds() // (minutes * 60))
        self.today_date = last_seen.date()
        self.today = [at(start + timedelta(minutes=m * minutes)) for m in range(upto + 1)]

    def weekend(self, d: date) -> int:
        return int(d.weekday() >= 5)


# =================================================================================================
# Models: the chain, its classical twin and the Born machine, all as tensor chains
# =================================================================================================


def chain_probs(train: list[list[int]], k: int, alpha: float) -> tuple[np.ndarray, list[np.ndarray]]:
    """The smoothed chain: first-slot probabilities and one transition matrix per slot (as in round 2)."""
    first = np.full(k, alpha)
    for x in train:
        first[x[0]] += 1
    first /= first.sum()
    trans = []
    for t in range(1, len(train[0])):
        c = np.full((k, k), alpha)
        for x in train:
            c[x[t - 1], x[t]] += 1
        trans.append(c / c.sum(axis=1, keepdims=True))
    return first, trans


def chain_loss(first: np.ndarray, trans: list[np.ndarray], x: list[int], skip: int = 0) -> float:
    """Surprise of day x under the chain; skip=1 leaves out the first symbol (scores the day given it)."""
    s = 0.0 if skip else -math.log(first[x[0]])
    for t in range(1, len(x)):
        s -= math.log(trans[t - 1][x[t - 1], x[t]])
    return s


def build(kind: str, train: list[list[int]], k: int, alpha: float = 0.5, d: int | None = None, grouped: int = 0,
          rng: np.random.Generator | None = None, noise: float = 0.0) -> MPS | PlainTT:
    """A tensor chain that starts as exactly the smoothed chain ([kind] 'twin' or 'chain': weights; 'born': their square
    roots). d pads the bond. grouped=G: slot 0 is a group symbol (weekday 0 / weekend 1) and the bond carries G
    separate chains, so the group is remembered all day."""
    rng = rng or np.random.default_rng(7)
    groups = max(1, grouped)
    dim = max(d or 0, groups * k)
    length = len(train[0])
    a = [np.zeros((dim, k, dim)) for _ in range(length)]
    if grouped:
        n0 = np.bincount([x[0] for x in train], minlength=groups).astype(float) + alpha
        n0 /= n0.sum()
        for g in range(groups):
            a[0][0, g, g * k] = n0[g]
            sub = [x[1:] for x in train if x[0] == g] or [x[1:] for x in train]
            first, trans = chain_probs(sub, k, alpha)
            for s in range(k):
                a[1][g * k, s, g * k + s] = first[s]
            for t, tr in enumerate(trans, start=2):
                for i, s in product(range(k), range(k)):
                    a[t][g * k + i, s, g * k + s] = tr[i, s]
    else:
        first, trans = chain_probs(train, k, alpha)
        for s in range(k):
            a[0][0, s, s] = first[s]
        for t, tr in enumerate(trans, start=1):
            for i, s in product(range(k), range(k)):
                a[t][i, s, s] = tr[i, s]
    left, right = np.eye(dim)[0], np.ones(dim)
    if kind == "born":
        m = MPS(length, k, dim, rng)
        m.a = [np.sqrt(x) + noise * rng.standard_normal(x.shape) for x in a]
        m.l, m.r = left, right
        return m
    twin = PlainTT([x + noise * np.abs(rng.standard_normal(x.shape)) for x in a], left, right)
    twin.k = k
    return twin


class FlooredTT(PlainTT):
    """The classical twin with a floor under every weight, the way the chain is smoothed: training can make a path
    unlikely but never impossible (a plain twin trained on few weekend days set some to zero and then met them)."""

    def step(self, data: list[list[int]], lr: float, state: dict) -> None:
        super().step(data, lr, state)
        for t in range(self.t):
            np.clip(self.a[t], 1e-5, None, out=self.a[t])


class LogTT(PlainTT):
    """The classical twin trained the standard way for positive weights: each weight is e^theta and training moves
    theta, so a weight can shrink smoothly but never reach zero, and big and small weights learn at the same pace."""

    def __init__(self, a: list[np.ndarray], l: np.ndarray, r: np.ndarray) -> None:
        super().__init__([np.maximum(x, 1e-4) for x in a], l, r)
        self.theta = [np.log(x) for x in self.a]

    def step(self, data: list[list[int]], lr: float, state: dict) -> None:
        g = self.grads(data)
        adam(self.theta, [gi * ai for gi, ai in zip(g, self.a)], lr * 10, state)
        for t in range(self.t):
            self.theta[t] -= self.theta[t].max()  # scale is free (Z divides it out); keep the numbers tame
            self.a[t] = np.exp(self.theta[t])


def logged(m: PlainTT) -> LogTT:
    f = LogTT(m.a, m.l, m.r)
    f.k = m.k
    return f


def floored(m: PlainTT) -> FlooredTT:
    f = FlooredTT(m.a, m.l, m.r)
    f.k = m.k
    return f


def is_born(m: MPS | PlainTT) -> bool:
    return isinstance(m, MPS)


def push(m: MPS | PlainTT, state: np.ndarray, t: int, s: int | tuple | None) -> np.ndarray:
    """Carry the contraction state through slot t with the place limited to s (one place, a set, or any)."""
    a = m.a[t]
    pick = range(m.k if is_born(m) else a.shape[1]) if s is None else ((s,) if isinstance(s, (int, np.integer)) else s)
    if is_born(m):
        return sum(a[:, j, :].T @ state @ a[:, j, :] for j in pick)
    return state @ a[:, list(pick), :].sum(axis=1)


def begin(m: MPS | PlainTT) -> np.ndarray:
    return np.outer(m.l, m.l) if is_born(m) else m.l.copy()


def rights(m: MPS | PlainTT) -> list[np.ndarray]:
    """rights[u]: the contraction of slots u.. with any place (rights[len] = the end)."""
    n = len(m.a)
    out = [np.outer(m.r, m.r) if is_born(m) else m.r.copy()]
    for t in range(n - 1, -1, -1):
        a = m.a[t]
        if is_born(m):
            out.append(sum(a[:, j, :] @ out[-1] @ a[:, j, :].T for j in range(m.k)))
        else:
            out.append(a.sum(axis=1) @ out[-1])
    return out[::-1]


def close(m: MPS | PlainTT, state: np.ndarray, right: np.ndarray) -> float:
    return float(np.sum(state * right)) if is_born(m) else float(state @ right)


def mass(m: MPS | PlainTT, sets: list) -> float:
    st = begin(m)
    for t, s in enumerate(sets):
        st = push(m, st, t, s)
    return close(m, st, np.outer(m.r, m.r) if is_born(m) else m.r)


def losses(m: MPS | PlainTT, data: list[list[int]], skip: int = 0) -> list[float]:
    """Surprise of each day; skip=1 scores each day given its first symbol."""
    n = len(m.a)
    z = mass(m, [None] * n)
    out = []
    for x in data:
        v = -math.log(max(mass(m, list(x)), 1e-300) / z)
        if skip:
            v += math.log(max(mass(m, [x[0]] + [None] * (n - 1)), 1e-300) / z)
        out.append(v)
    return out


def forecast(m: MPS | PlainTT, prefix: list[int], right: list[np.ndarray], horizons: tuple[int, ...]) -> dict[int, np.ndarray]:
    """P(place at slot len(prefix)-1+h | the day so far), for each h."""
    st = begin(m)
    for t, s in enumerate(prefix):
        st = push(m, st, t, s)
    base = close(m, st, right[len(prefix)])
    out = {}
    run = st
    last = len(prefix) - 1
    for h in range(1, max(horizons) + 1):
        u = last + h
        if u >= len(m.a):
            break
        if h in horizons:
            p = np.array([close(m, push(m, run, u, j), right[u + 1]) for j in range(m.k)]) / base
            out[h] = np.clip(p, 1e-12, None) / np.clip(p, 1e-12, None).sum()
        run = push(m, run, u, None)
    return out


def train(m: MPS | PlainTT, data: list[list[int]], lr: float, steps: int, state: dict | None = None) -> MPS | PlainTT:
    state = {} if state is None else state
    for _ in range(steps):
        m.step(data, lr, state)
    return m


# =================================================================================================
# The strict test, general: nested cross-validation over days
# =================================================================================================


def nested(seqs: list[list[int]], makers: dict, folds: int = 5, inner: int = 3, seed: int | None = None) -> tuple[dict, dict, list[int]]:
    order = list(range(len(seqs)))
    if seed is not None:
        np.random.default_rng(seed).shuffle(order)
    out_folds = [order[i::folds] for i in range(folds)]
    loss: dict[str, list[float]] = defaultdict(list)
    picks: dict[str, list] = defaultdict(list)
    for held in out_folds:
        hs = set(held)
        tr = [seqs[i] for i in range(len(seqs)) if i not in hs]
        te = [seqs[i] for i in held]
        for name, maker in makers.items():
            score: dict = defaultdict(float)
            for j in range(inner):
                val = set(range(j, len(tr), inner))
                for setting, ls in maker([x for i, x in enumerate(tr) if i not in val], [x for i, x in enumerate(tr) if i in val]).items():
                    score[setting] += sum(ls)
            best = min(score, key=score.get)
            picks[name].append(best)
            loss[name] += maker(tr, te)[best]
    return loss, picks, [i for held in out_folds for i in held]


def chain_maker(k: int, skip: int = 0, grouped: int = 0):
    def run(tr: list[list[int]], te: list[list[int]]) -> dict:
        out = {}
        for a in ALPHAS:
            if grouped:
                by = {g: chain_probs([x[1:] for x in tr if x[0] == g] or [x[1:] for x in tr], k, a) for g in range(grouped)}
                out[a] = [chain_loss(*by[x[0]], x[1:]) for x in te]
            else:
                f, t = chain_probs(tr, k, a)
                out[a] = [chain_loss(f, t, x, skip) for x in te]
        return out

    return run


def tn_maker(kind: str, k: int, d: int | None = None, grouped: int = 0, skip: int = 0):
    def run(tr: list[list[int]], te: list[list[int]]) -> dict:
        out = {}
        for lr in RATES:
            m = build("twin" if kind in ("floored twin", "log twin") else kind, tr, k, d=d, grouped=grouped, noise=1e-3)
            if kind == "floored twin":
                m = floored(m)
            if kind == "log twin":
                m = logged(m)
            state: dict = {}
            done = 0
            for n in STEPS:
                train(m, tr, lr, n - done, state)
                done = n
                out[(lr, n)] = losses(m, te, skip)
        return out

    return run


def summary(loss: dict[str, list[float]], picks: dict, ref: str) -> dict:
    out = {"surprise_per_day": {m: round(float(np.mean(v)), 3) for m, v in loss.items()}, "settings_chosen": {m: sorted({str(p) for p in v}) for m, v in picks.items()}, "reference": ref}
    out["beats_reference_share"] = {m: round(better_share(v, loss[ref]), 3) for m, v in loss.items() if m != ref}
    names = list(loss)
    if "Born machine" in names and "classical twin" in names:
        out["born_beats_twin_share"] = round(better_share(loss["Born machine"], loss["classical twin"]), 3)
    return out


def experiment_t(days: Days) -> dict:
    k = days.k
    out: dict = {}
    t0 = time.perf_counter()
    makers = {"chain": chain_maker(k), "classical twin": tn_maker("twin", k), "Born machine": tn_maker("born", k)}
    per_day: dict[str, np.ndarray] = {m: np.zeros(len(days.seqs)) for m in makers}
    for seed in (None, 1, 2):
        loss, picks, order = nested(days.seqs, makers, seed=seed)
        out[f"hourly, split {seed or 0}"] = summary(loss, picks, "chain")
        for m, v in loss.items():
            per_day[m][order] += np.array(v) / 3
        print("T hourly", seed, out[f"hourly, split {seed or 0}"]["surprise_per_day"], round(time.perf_counter() - t0), flush=True)
    out["hourly, three splits averaged per day"] = {"surprise_per_day": {m: round(float(v.mean()), 3) for m, v in per_day.items()},
                                                    "born_beats_twin_share": round(better_share(list(per_day["Born machine"]), list(per_day["classical twin"])), 3),
                                                    "twin_beats_chain_share": round(better_share(list(per_day["classical twin"]), list(per_day["chain"])), 3),
                                                    "born_beats_chain_share": round(better_share(list(per_day["Born machine"]), list(per_day["chain"])), 3)}
    # Weekday or weekend carried through the day: slot 0 holds it, the bond carries two chains.
    seqs = [[days.weekend(d)] + x for d, x in zip(days.dates, days.seqs)]
    makers = {"chain (day kind at the start only)": chain_maker(k, skip=1), "two chains (weekday, weekend)": chain_maker(k, grouped=2),
              "classical twin": tn_maker("twin", k, grouped=2, skip=1), "Born machine": tn_maker("born", k, grouped=2, skip=1)}
    loss, picks, _ = nested(seqs, makers)
    out["weekday or weekend known"] = summary(loss, picks, "two chains (weekday, weekend)")
    print("T daykind", out["weekday or weekend known"]["surprise_per_day"], round(time.perf_counter() - t0), flush=True)
    # Bigger bonds: room for memory beyond the current place.
    for d in (9, 12):
        makers = {"chain": chain_maker(k), "classical twin": tn_maker("twin", k, d=d), "Born machine": tn_maker("born", k, d=d)}
        loss, picks, _ = nested(days.seqs, makers)
        out[f"bond {d}"] = summary(loss, picks, "chain")
        print("T bond", d, out[f"bond {d}"]["surprise_per_day"], round(time.perf_counter() - t0), flush=True)
    out["seconds"] = round(time.perf_counter() - t0)
    return out


def experiment_t2(days: Days) -> dict:
    """The retries after the first pass: weekday/weekend with the floored twin (the plain one met an impossible day),
    and the floored twin on plain hourly days, so the Born machine's rival is the strongest classical one."""
    k = days.k
    out: dict = {}
    seqs = [[days.weekend(d)] + x for d, x in zip(days.dates, days.seqs)]
    makers = {"two chains (weekday, weekend)": chain_maker(k, grouped=2), "floored twin": tn_maker("floored twin", k, grouped=2, skip=1), "Born machine": tn_maker("born", k, grouped=2, skip=1)}
    loss, picks, _ = nested(seqs, makers)
    out["weekday or weekend known"] = summary(loss, picks, "two chains (weekday, weekend)")
    out["weekday or weekend known"]["born_beats_floored_twin_share"] = round(better_share(loss["Born machine"], loss["floored twin"]), 3)
    print("T2 daykind", out["weekday or weekend known"], flush=True)
    per_day: dict[str, np.ndarray] = {}
    makers = {"chain": chain_maker(k), "floored twin": tn_maker("floored twin", k), "Born machine": tn_maker("born", k)}
    for seed in (None, 1, 2):
        loss, picks, order = nested(days.seqs, makers, seed=seed)
        for m, v in loss.items():
            per_day.setdefault(m, np.zeros(len(days.seqs)))[order] += np.array(v) / 3
        print("T2 hourly", seed, {m: round(float(np.mean(v)), 3) for m, v in loss.items()}, flush=True)
    out["hourly, three splits averaged per day"] = {"surprise_per_day": {m: round(float(v.mean()), 3) for m, v in per_day.items()},
                                                    "born_beats_floored_twin_share": round(better_share(list(per_day["Born machine"]), list(per_day["floored twin"])), 3),
                                                    "floored_twin_beats_chain_share": round(better_share(list(per_day["floored twin"]), list(per_day["chain"])), 3)}
    print("T2", out["hourly, three splits averaged per day"], flush=True)
    for d in (9, 12):
        makers = {"chain": chain_maker(k), "floored twin": tn_maker("floored twin", k, d=d), "Born machine": tn_maker("born", k, d=d)}
        loss, picks, _ = nested(days.seqs, makers)
        out[f"bond {d}"] = summary(loss, picks, "chain")
        out[f"bond {d}"]["born_beats_floored_twin_share"] = round(better_share(loss["Born machine"], loss["floored twin"]), 3)
        print("T2 bond", d, out[f"bond {d}"]["surprise_per_day"], flush=True)
    return out


def experiment_t3(days: Days, path: Path) -> dict:
    """The strongest classical twin: weights trained in log space (never zero, the standard way). Every setting the
    Born machine was tried in, against it."""
    k = days.k
    out: dict = {}
    per_day: dict[str, np.ndarray] = {}
    makers = {"log twin": tn_maker("log twin", k), "Born machine": tn_maker("born", k)}
    for seed in (None, 1, 2):
        loss, picks, order = nested(days.seqs, makers, seed=seed)
        for m, v in loss.items():
            per_day.setdefault(m, np.zeros(len(days.seqs)))[order] += np.array(v) / 3
        print("T3 hourly", seed, {m: round(float(np.mean(v)), 3) for m, v in loss.items()}, {m: sorted({str(x) for x in v}) for m, v in picks.items()}, flush=True)
    out["hourly, three splits averaged per day"] = {"surprise_per_day": {m: round(float(v.mean()), 3) for m, v in per_day.items()},
                                                    "born_beats_log_twin_share": round(better_share(list(per_day["Born machine"]), list(per_day["log twin"])), 3)}
    seqs = [[days.weekend(d)] + x for d, x in zip(days.dates, days.seqs)]
    runs = {"bond 12": (days.seqs, {"log twin": tn_maker("log twin", k, d=12), "Born machine": tn_maker("born", k, d=12)}),
            "weekday or weekend known": (seqs, {"log twin": tn_maker("log twin", k, grouped=2, skip=1), "Born machine": tn_maker("born", k, grouped=2, skip=1)}),
            "half-hour slots": (Days(path, minutes=30).seqs, {"log twin": tn_maker("log twin", k), "Born machine": tn_maker("born", k)})}
    for name, (data, makers) in runs.items():
        loss, picks, _ = nested(data, makers)
        out[name] = {"surprise_per_day": {m: round(float(np.mean(v)), 3) for m, v in loss.items()}, "born_beats_log_twin_share": round(better_share(loss["Born machine"], loss["log twin"]), 3),
                     "settings_chosen": {m: sorted({str(x) for x in v}) for m, v in picks.items()}}
        print("T3", name, out[name], flush=True)
    return out


def experiment_t_half(path: Path) -> dict:
    half = Days(path, minutes=30)
    makers = {"chain": chain_maker(half.k), "classical twin": tn_maker("twin", half.k), "floored twin": tn_maker("floored twin", half.k), "Born machine": tn_maker("born", half.k)}
    t0 = time.perf_counter()
    loss, picks, _ = nested(half.seqs, makers)
    out = summary(loss, picks, "chain")
    out["born_beats_floored_twin_share"] = round(better_share(loss["Born machine"], loss["floored twin"]), 3)
    out["seconds"] = round(time.perf_counter() - t0)
    print("T half-hour", out["surprise_per_day"], flush=True)
    return out


# =================================================================================================
# Q. Interference with context, next hour
# =================================================================================================


def near_cat(t: datetime) -> int:
    return int(any(timedelta(0) <= c - t <= timedelta(hours=48) for c in CATS))


def hour_rows(days: Days) -> list[tuple[int, int, int, int, int, int]]:
    """(day index, place now, hour, weekend, near a CAT, next place) for every hour of every day."""
    rows = []
    for i, (d, x) in enumerate(zip(days.dates, days.seqs)):
        for t in range(23):
            at = datetime.combine(d, datetime.min.time()) + timedelta(hours=t)
            rows.append((i, x[t], t, days.weekend(d), near_cat(at), x[t + 1]))
    return rows


def dist(counts: dict, key, k: int, alpha: float = 0.5, prior: np.ndarray | None = None) -> np.ndarray:
    c = counts.get(key)
    base = prior if prior is not None else np.full(k, 1 / k)
    v = (c if c is not None else np.zeros(k)) + alpha * k * base
    return v / v.sum()


def sources(train: list, k: int) -> callable:
    """Two pieces of evidence learned from [train]: p from where he is (and the hour band), q from the clock (hour
    and kind of day). Each backs off to a coarser count when its context is thin."""
    cp, cpp, cq, cqq = defaultdict(lambda: np.zeros(k)), defaultdict(lambda: np.zeros(k)), defaultdict(lambda: np.zeros(k)), defaultdict(lambda: np.zeros(k))
    for _, here, t, we, _, nxt in train:
        cp[(here, t // 4)][nxt] += 1
        cpp[here][nxt] += 1
        cq[(t, we)][nxt] += 1
        cqq[t][nxt] += 1
    cp, cpp, cq, cqq = dict(cp), dict(cpp), dict(cq), dict(cqq)

    def get(here: int, t: int, we: int) -> tuple[np.ndarray, np.ndarray]:
        return dist(cp, (here, t // 4), k, prior=dist(cpp, here, k)), dist(cq, (t, we), k, prior=dist(cqq, t, k))

    return get


def combine(kind: str, p: np.ndarray, q: np.ndarray, th: np.ndarray) -> np.ndarray:
    """The rules for joining two pieces of evidence (rows of p and q are the two sources' chances for one hour each).
    Quantum ones add amplitudes, |sqrt p + b e^{i theta} sqrt q|^2 = p + b^2 q + 2 b cos(theta) sqrt(pq), so they can
    cancel; classical ones add or multiply chances. Pairs with the same number of free numbers: mix/phase (1),
    pool/amp (2), bias/full (K+1)."""
    k = p.shape[-1]
    if kind == "mix":
        w = 1 / (1 + math.exp(-th[0]))
        r = w * p + (1 - w) * q
    elif kind == "phase":
        r = p + q + 2 * math.cos(th[0]) * np.sqrt(p * q)
    elif kind == "pool":
        r = np.exp(math.exp(th[0]) * np.log(p) + math.exp(th[1]) * np.log(q))
    elif kind == "amp":
        b = math.exp(th[0])
        r = p + b * b * q + 2 * b * math.cos(th[1]) * np.sqrt(p * q)
    elif kind == "bias":
        w = 1 / (1 + math.exp(-th[0]))
        r = (w * p + (1 - w) * q) * np.exp(th[1 : 1 + k])
    else:  # "full": a phase per place
        b = math.exp(th[0])
        r = p + b * b * q + 2 * b * np.cos(th[1 : 1 + k]) * np.sqrt(p * q)
    r = np.clip(r, 1e-12, None)
    return r / r.sum(axis=-1, keepdims=True)


KINDS = ("mix", "phase", "pool", "amp", "bias", "full")


def neutral(kind: str, k: int) -> np.ndarray:
    return np.zeros({"mix": 1, "phase": 1, "pool": 2, "amp": 2, "bias": 1 + k, "full": 1 + k}[kind])


def fit_combo(kind: str, p: np.ndarray, q: np.ndarray, y: np.ndarray, lam: float, k: int) -> np.ndarray:
    """Most likely numbers for one situation, pulled toward the neutral ones by lam (a prior). Phase models also start
    from full cancellation, so a cancelling answer is always found if it is the better one."""
    zero = neutral(kind, k)
    if len(y) == 0:
        return zero
    rows = np.arange(len(y))

    def f(th: np.ndarray) -> float:
        return -float(np.log(combine(kind, p, q, th)[rows, y]).sum()) + lam * float(np.sum((th - zero) ** 2))

    starts = [zero]
    if kind == "phase":
        starts.append(zero + np.r_[math.pi])
    if kind == "amp":
        starts.append(zero + np.r_[0.0, math.pi])
    if kind == "full":
        starts.append(np.r_[0.0, np.full(k, math.pi)])
    best = min((minimize(f, x0, method="L-BFGS-B") for x0 in starts), key=lambda r: r.fun)
    return best.x


def experiment_q(days: Days) -> dict:
    """5-fold over days. Within training days, p and q for fitting come from the other training days (so they are as
    unsure as on a new day); the situation is (place now, weekday/weekend) or with the CAT window added."""
    k = days.k
    rows = hour_rows(days)
    n_days = len(days.seqs)
    folds = [list(range(i, n_days, 5)) for i in range(5)]
    out: dict = {"hours_scored": len(rows), "hours_in_the_48h_before_a_CAT": sum(r[4] for r in rows)}
    t0 = time.perf_counter()
    for with_cat in (0, 1):
        loss: dict[str, list[float]] = defaultdict(list)
        right: dict[str, list[int]] = defaultdict(list)
        phases: list[float] = []

        def key(r: tuple) -> tuple:
            return (r[1], r[3], r[4] if with_cat else 0)

        for held in folds:
            hs = set(held)
            tr = [r for r in rows if r[0] not in hs]
            te = [r for r in rows if r[0] in hs]
            # cross-fitted evidence for the training rows: each third of the training days read by the other two
            groups: dict[tuple, list] = defaultdict(list)
            train_days = sorted({r[0] for r in tr})
            for g in range(3):
                part = set(train_days[g::3])
                get = sources([r for r in tr if r[0] not in part], k)
                for r in tr:
                    if r[0] in part:
                        p, q = get(r[1], r[2], r[3])
                        groups[key(r)].append((p, q, r[5]))
            fit = {kk: (np.array([g[0] for g in v]), np.array([g[1] for g in v]), np.array([g[2] for g in v])) for kk, v in groups.items()}
            get = sources(tr, k)
            ev = [get(r[1], r[2], r[3]) for r in te]
            tp, tq, ty = np.array([e[0] for e in ev]), np.array([e[1] for e in ev]), np.array([r[5] for r in te])
            for kind in KINDS:
                # the prior's strength by a split of the fitting rows (every third row held back)
                lam_score = {}
                for lam in (0.0, 0.3, 3.0):
                    s = 0.0
                    for p, q, y in fit.values():
                        keep = np.arange(len(y)) % 3 != 0
                        th = fit_combo(kind, p[keep], q[keep], y[keep], lam, k)
                        s -= float(np.log(combine(kind, p[~keep], q[~keep], th)[np.arange((~keep).sum()), y[~keep]]).sum())
                    lam_score[lam] = s
                lam = min(lam_score, key=lam_score.get)
                params = {kk: fit_combo(kind, p, q, y, lam, k) for kk, (p, q, y) in fit.items()}
                if kind == "phase":
                    phases += [float(th[0]) % (2 * math.pi) for th in params.values()]
                for i, r in enumerate(te):
                    pr = combine(kind, tp[i], tq[i], params.get(key(r), neutral(kind, k)))
                    loss[kind].append(-math.log(pr[ty[i]]))
                    right[kind].append(int(np.argmax(pr) == ty[i]))
        name = "with the CAT window" if with_cat else "situation = place now, weekday or weekend"
        res = {kind: {"log_loss": round(float(np.mean(v)), 4), "top_guess_right": round(float(np.mean(right[kind])), 4)} for kind, v in loss.items()}
        res["quantum_beats_classical_share"] = {"phase vs mix": round(better_share(loss["phase"], loss["mix"]), 3), "amp vs pool": round(better_share(loss["amp"], loss["pool"]), 3), "full vs bias": round(better_share(loss["full"], loss["bias"]), 3)}
        res["phases_away_from_zero"] = int(sum(1 for v in phases if 0.3 < v < 2 * math.pi - 0.3))
        res["phases_learned"] = len(phases)
        out[name] = res
        print("Q", name, res, round(time.perf_counter() - t0), flush=True)
    return out


# =================================================================================================
# W. Walks on his place graph
# =================================================================================================


def pair_counts(seqs: list[list[int]], k: int, h: int, hours: range | None = None) -> np.ndarray:
    c = np.zeros((k, k))
    for x in seqs:
        for t in range(len(x) - h):
            if hours is None or t in hours:
                c[x[t], x[t + h]] += 1
    return c


def walk_probs(kind: str, th: np.ndarray, rates: np.ndarray, h: int) -> np.ndarray:
    """P(place in h hours | place now) for each walk; rows sum to 1.
    classical: e^{tau h G}, G = rates with stay-rate multipliers. quantum: |e^{-i tau h H}|^2, H = -(graph) + on-site
    energies. qsw: the quantum stochastic walk, (1-omega) quantum + omega classical, populations read out."""
    k = len(rates)
    eps = 1 / (1 + math.exp(-th[1])) * 0.2
    tau = math.exp(th[0])
    if kind == "classical":
        r = rates * np.exp(th[2 : 2 + k])[:, None]
        g = r - np.diag(r.sum(axis=1))
        p = expm(tau * h * g)
    elif kind == "quantum":
        w = (rates + rates.T) / 2
        hm = -w + np.diag(th[2 : 2 + k])
        u = expm(-1j * tau * h * hm)
        p = (np.abs(u) ** 2).T
    else:
        omega = 1 / (1 + math.exp(-th[2 + k]))
        w = (rates + rates.T) / 2
        hm = -w + np.diag(th[2 : 2 + k])
        r = rates * np.exp(th[3 + k : 3 + 2 * k])[:, None]
        np.fill_diagonal(r, 0)
        eye = np.eye(k)
        # Lindblad jumps L_ij = sqrt(r_ij)|j><i|: sum L rho L^T moves population i -> j at rate r_ij, and the
        # anticommutator with sum L^T L = diag(out-rates) drains it (row-major vec: vec(A rho B) = (A kron B^T) vec rho).
        diss = np.zeros((k * k, k * k))
        pops = np.arange(k) * (k + 1)
        diss[np.ix_(pops, pops)] = r.T
        out_rates = np.diag(r.sum(axis=1))
        diss -= 0.5 * (np.kron(out_rates, eye) + np.kron(eye, out_rates))
        lv = -1j * (1 - omega) * (np.kron(hm, eye) - np.kron(eye, hm.T)) + omega * diss
        e = expm(tau * h * lv)
        p = e[np.ix_(pops, pops)].real.T
    p = np.clip(p, 1e-12, None)
    p = p / p.sum(axis=1, keepdims=True)
    return (1 - eps) * p + eps / k


def walk_size(kind: str, k: int) -> int:
    return {"classical": 2 + k, "quantum": 2 + k, "qsw": 3 + 2 * k}[kind]


def fit_walk(kind: str, counts: dict[int, np.ndarray], rates: np.ndarray) -> np.ndarray:
    k = len(rates)

    def f(th: np.ndarray) -> float:
        return -sum(float(np.sum(c * np.log(walk_probs(kind, th, rates, h)))) for h, c in counts.items()) + 0.01 * float(np.sum(th[2:] ** 2))

    best = None
    bounds = [(-6.0, 4.0), (-10.0, 5.0)] + [(-5.0, 5.0)] * (walk_size(kind, k) - 2)
    if kind == "qsw":
        bounds[2 + k] = (-10.0, 10.0)
    for tau0 in (-1.0, 0.0, 1.0):
        x0 = np.zeros(walk_size(kind, k))
        x0[0], x0[1] = tau0, -2.0
        r = minimize(f, x0, method="L-BFGS-B", bounds=bounds, options={"maxiter": 300})
        if best is None or r.fun < best.fun:
            best = r
    return best.x


def experiment_w(days: Days) -> dict:
    k = days.k
    n = len(days.seqs)
    folds = [list(range(i, n, 5)) for i in range(5)]
    horizons = (1, 2, 3)
    bands = [range(0, 6), range(6, 12), range(12, 17), range(17, 21), range(21, 24)]
    loss: dict[str, dict[int, list[float]]] = defaultdict(lambda: defaultdict(list))
    omegas: list[float] = []
    t0 = time.perf_counter()
    for held in folds:
        hs = set(held)
        tr = [x for i, x in enumerate(days.seqs) if i not in hs]
        te = [x for i, x in enumerate(days.seqs) if i in hs]
        one = pair_counts(tr, k, 1) + 0.5
        rates = one / one.sum(axis=1, keepdims=True)
        np.fill_diagonal(rates, 0)
        counts = {h: pair_counts(tr, k, h) for h in horizons}
        fitted = {kind: fit_walk(kind, counts, rates) for kind in ("classical", "quantum", "qsw")}
        omegas.append(1 / (1 + math.exp(-fitted["qsw"][2 + k])))
        # by band: each band its own rates and walk
        band_fit = {}
        for b, hrs in enumerate(bands):
            one_b = pair_counts(tr, k, 1, hrs) + 0.5
            rb = one_b / one_b.sum(axis=1, keepdims=True)
            np.fill_diagonal(rb, 0)
            cb = {h: pair_counts(tr, k, h, hrs) for h in horizons}
            band_fit[b] = {kind: (fit_walk(kind, cb, rb), rb) for kind in ("classical", "qsw")}
        # the clock-aware chain
        _, trans = chain_probs(tr, k, 0.25)
        probs = {(kind, h): walk_probs(kind, th, rates, h) for kind, th in fitted.items() for h in horizons}
        band_probs = {(kind, b, h): walk_probs(kind, *band_fit[b][kind], h) for b in range(len(bands)) for kind in ("classical", "qsw") for h in horizons}
        for x in te:
            for t in range(24 - max(horizons)):
                b = next(i for i, hrs in enumerate(bands) if t in hrs)
                for h in horizons:
                    y = x[t + h]
                    for kind in fitted:
                        loss[kind][h].append(-math.log(probs[(kind, h)][x[t], y]))
                    for kind in ("classical", "qsw"):
                        loss[kind + ", by hour band"][h].append(-math.log(band_probs[(kind, b, h)][x[t], y]))
                    v = np.eye(k)[x[t]]
                    for u in range(t, t + h):
                        v = v @ trans[u]
                    loss["clock-aware chain"][h].append(-math.log(v[y]))
        print("W fold", len(omegas), round(time.perf_counter() - t0), flush=True)
    out = {"log_loss": {m: {str(h): round(float(np.mean(v)), 4) for h, v in hs.items()} for m, hs in loss.items()},
           "qsw_omega_by_fold": [round(o, 3) for o in omegas],
           "quantum_walk_beats_classical_walk_share": {str(h): round(better_share(loss["quantum"][h], loss["classical"][h]), 3) for h in horizons},
           "qsw_beats_classical_walk_share": {str(h): round(better_share(loss["qsw"][h], loss["classical"][h]), 3) for h in horizons},
           "qsw_by_band_beats_classical_by_band_share": {str(h): round(better_share(loss["qsw, by hour band"][h], loss["classical, by hour band"][h]), 3) for h in horizons},
           "seconds": round(time.perf_counter() - t0)}
    print("W", out, flush=True)
    return out


# =================================================================================================
# B. Bayesian calibration of next-hour predictions (prequential: each day predicted from the days before it)
# =================================================================================================


def ece(preds: list[tuple[np.ndarray, int]], bins: int = 10) -> float:
    tops = [(float(p.max()), int(np.argmax(p) == y)) for p, y in preds]
    total = 0.0
    for b in range(bins):
        lo, hi = b / bins, (b + 1) / bins
        inb = [t for t in tops if lo <= t[0] < hi or (b == bins - 1 and t[0] == 1.0)]
        if inb:
            total += abs(np.mean([t[0] for t in inb]) - np.mean([t[1] for t in inb])) * len(inb)
    return total / len(tops)


def table(rows: list, keyf, k: int) -> dict:
    c: dict = defaultdict(lambda: np.zeros(k))
    for r in rows:
        c[keyf(r)][r[5]] += 1
    return dict(c)


def hier(tables: list[dict], keys: list, k: int, conc: list[float]) -> np.ndarray:
    """A Dirichlet hierarchy: the finest count backs off to the next, with concentration conc[i] at each level."""
    p = np.full(k, 1 / k)
    for tab, key, a in zip(reversed(tables), reversed(keys), reversed(conc)):
        c = tab.get(key, np.zeros(k))
        p = (c + a * p) / (c.sum() + a)
    return p


def temper(p: np.ndarray, temp: float) -> np.ndarray:
    v = np.exp(np.log(np.clip(p, 1e-12, None)) / temp)
    return v / v.sum()


def ece_binary(probs: list[float], happened: list[int], bins: int = 10) -> float:
    """Calibration of a yes/no chance: in each band of stated chance, how far the stated chance is from how often it
    happened, weighted by how many fell in the band."""
    total = 0.0
    for b in range(bins):
        inb = [(p, y) for p, y in zip(probs, happened) if b / bins <= p < (b + 1) / bins or (b == bins - 1 and p == 1.0)]
        if inb:
            total += abs(np.mean([p for p, _ in inb]) - np.mean([y for _, y in inb])) * len(inb)
    return total / len(probs)


def experiment_b(days: Days) -> dict:
    """Each day predicted, hour by hour, only from the days before it (from day 6 on). Every setting a method learns is
    chosen by how well it would have predicted the 7 days before (empirical Bayes)."""
    k = days.k
    rows = hour_rows(days)
    n = len(days.seqs)
    levels = [lambda r: (r[1], r[2], r[3]), lambda r: (r[1], r[2]), lambda r: (r[1], r[2] // 4), lambda r: r[1]]
    by_day = [[r for r in rows if r[0] == d] for d in range(n)]
    tabs_before = [[table([r for r in rows if r[0] < d], f, k) for f in levels] for d in range(n + 1)]
    grid = [0.1, 0.5, 2.0, 8.0]

    def fixed(tb, r):
        return hier([tb[1]], [levels[1](r)], k, [0.5 * k])

    flat = {a: (lambda tb, r, a=a: hier([tb[1]], [levels[1](r)], k, [a])) for a in grid}
    hs = {(b, g): (lambda tb, r, b=b, g=g: hier([tb[1], tb[2], tb[3]], [levels[1](r), levels[2](r), levels[3](r)], k, [b, g, 1.0])) for b in grid for g in grid}
    hw = {(w, b, g): (lambda tb, r, w=w, b=b, g=g: hier([tb[0], tb[1], tb[2], tb[3]], [f(r) for f in levels], k, [w, b, g, 1.0])) for w in grid for b in grid for g in grid}
    depth = {i: (lambda tb, r, i=i: hier([tb[i]], [levels[i](r)], k, [0.5 * k])) for i in range(4)}

    def past(fn, d: int) -> float:
        return sum(-math.log(fn(tabs_before[dd], r)[r[5]]) for dd in range(max(1, d - 7), d) for r in by_day[dd])

    names = ["counts, fixed smoothing (the clock-aware chain)", "counts, smoothing learned (empirical Bayes)", "hierarchy: place+hour > place+band > place",
             "hierarchy + weekday/weekend level", "hierarchy + temperature", "Bayesian mixture of depths"]
    preds: dict[str, list] = defaultdict(list)
    scored_rows: list = []
    t0 = time.perf_counter()
    for d in range(5, n):
        tb = tabs_before[d]
        a = min(grid, key=lambda a: past(flat[a], d))
        bg = min(hs, key=lambda key: past(hs[key], d))
        wbg = min(hw, key=lambda key: past(hw[key], d))
        past_preds = [(hs[bg](tabs_before[dd], r), r[5]) for dd in range(max(1, d - 7), d) for r in by_day[dd]]
        temp = min((0.6, 0.8, 1.0, 1.25, 1.5, 2.0), key=lambda T: sum(-math.log(temper(p, T)[y]) for p, y in past_preds))
        ws = np.array([-past(depth[i], d) for i in range(4)])
        ws = np.exp(ws - ws.max())
        ws /= ws.sum()
        for r in by_day[d]:
            y = r[5]
            preds[names[0]].append((fixed(tb, r), y))
            preds[names[1]].append((flat[a](tb, r), y))
            preds[names[2]].append((hs[bg](tb, r), y))
            preds[names[3]].append((hw[wbg](tb, r), y))
            preds[names[4]].append((temper(hs[bg](tb, r), temp), y))
            preds[names[5]].append((sum(w * depth[i](tb, r) for i, w in enumerate(ws)), y))
            scored_rows.append(r)
    out: dict = {"hours_scored": len(scored_rows), "hours_he_moved": int(sum(r[1] != r[5] for r in scored_rows))}
    for nm in names:
        ps = preds[nm]
        leave = [1 - float(p[r[1]]) for (p, _), r in zip(ps, scored_rows)]
        moved = [int(r[1] != r[5]) for r in scored_rows]
        out[nm] = {"log_loss": round(float(np.mean([-math.log(p[y]) for p, y in ps])), 4), "brier": round(float(np.mean([np.sum((p - np.eye(k)[y]) ** 2) for p, y in ps])), 4),
                   "top_guess_right": round(float(np.mean([int(np.argmax(p) == y) for p, y in ps])), 4), "calibration_gap_top_guess": round(ece(ps), 4),
                   "calibration_gap_he_leaves_within_the_hour": round(ece_binary(leave, moved), 4)}
    base = [-math.log(p[y]) for p, y in preds[names[0]]]
    out["beats_fixed_smoothing_share"] = {nm: round(better_share([-math.log(p[y]) for p, y in preds[nm]], base), 3) for nm in names[1:]}
    out["seconds"] = round(time.perf_counter() - t0)
    print("B", out, flush=True)
    return out


# =================================================================================================
# D. Durations: the next hours from where he is and how long he has been there
# =================================================================================================


def dwell(prefix: list[int]) -> int:
    n = 1
    while n < len(prefix) and prefix[-1 - n] == prefix[-1]:
        n += 1
    return min(n, 6)


def semi_markov(tr: list[list[int]], k: int, beta: float) -> callable:
    """Next hour from (place, hours there so far, hour band), backing off to the clock-aware chain (strength beta).
    Returns a forecaster over horizons by walking (place, dwell) states forward."""
    _, trans = chain_probs(tr, k, 0.25)
    c: dict = defaultdict(lambda: np.zeros(k))
    for x in tr:
        for t in range(23):
            c[(x[t], dwell(x[: t + 1]), t // 4)][x[t + 1]] += 1
    c = dict(c)

    def step_dist(place: int, dw: int, t: int) -> np.ndarray:
        cc = c.get((place, dw, t // 4), np.zeros(k))
        return (cc + beta * trans[t][place]) / (cc.sum() + beta)

    def go(prefix: list[int], horizons: tuple[int, ...]) -> dict[int, np.ndarray]:
        t = len(prefix) - 1
        states = {(prefix[-1], dwell(prefix)): 1.0}
        out = {}
        for h in range(1, max(horizons) + 1):
            if t + h > 23:
                break
            nxt: dict = defaultdict(float)
            for (pl, dw), pr in states.items():
                for j, q in enumerate(step_dist(pl, dw, t + h - 1)):
                    nxt[(j, min(dw + 1, 6) if j == pl else 1)] += pr * q
            states = dict(nxt)
            if h in horizons:
                v = np.zeros(k)
                for (pl, _), pr in states.items():
                    v[pl] += pr
                out[h] = v / v.sum()
        return out

    return go


def experiment_d(days: Days) -> dict:
    k = days.k
    horizons = (1, 2, 3, 6)
    loss: dict[str, dict[int, list[float]]] = defaultdict(lambda: defaultdict(list))
    leave: dict[str, list[float]] = defaultdict(list)
    t0 = time.perf_counter()
    for d in range(14, len(days.seqs)):
        tr, x = days.seqs[:d], days.seqs[d]
        _, trans = chain_probs(tr, k, 0.25)
        # semi-Markov strength: how well each would have predicted the last 5 training days from the days before them
        def past(b: float) -> float:
            s = 0.0
            for j in range(len(tr) - 5, len(tr)):
                f = semi_markov(tr[:j], k, b)
                s -= sum(math.log(f(tr[j][: t + 1], (1,))[1][tr[j][t + 1]]) for t in range(23))
            return s

        beta = min((0.5, 2.0, 8.0, 32.0), key=past)
        sm = semi_markov(tr, k, beta)
        stay = {h: np.mean([xx[t + h] == xx[t] for xx in tr for t in range(24 - h)]) for h in horizons}
        twin = train(build("twin", tr, k, noise=1e-3), tr, 0.001, 20)
        ftwin = train(floored(build("twin", tr, k, noise=1e-3)), tr, 0.001, 20)
        ltwin = train(logged(build("twin", tr, k, noise=1e-3)), tr, 0.003, 10)  # the settings its strict tests chose
        ltwin2 = train(logged(build("twin", tr, k, noise=1e-3)), tr, 0.001, 40)
        born2 = train(build("born", tr, k, noise=1e-3), tr, 0.0003, 40)
        rl, rl2, rb2 = rights(ltwin), rights(ltwin2), rights(born2)
        born = train(build("born", tr, k, noise=1e-3), tr, 0.001, 10)
        rt, rf, rb = rights(twin), rights(ftwin), rights(born)
        for t in range(23):
            pre = x[: t + 1]
            fc = {"semi-Markov (how long he has been there)": sm(pre, horizons), "classical twin (day so far)": forecast(twin, pre, rt, horizons),
                  "floored twin (day so far)": forecast(ftwin, pre, rf, horizons), "log twin (day so far)": forecast(ltwin, pre, rl, horizons),
                  "log twin, other setting": forecast(ltwin2, pre, rl2, horizons), "Born machine (day so far)": forecast(born, pre, rb, horizons),
                  "Born machine, other setting": forecast(born2, pre, rb2, horizons)}
            v = np.eye(k)[x[t]]
            ch = {}
            for h in range(1, max(horizons) + 1):
                if t + h > 23:
                    break
                v = v @ trans[t + h - 1]
                if h in horizons:
                    ch[h] = v.copy()
            fc["clock-aware chain"] = ch
            fc["stays put"] = {h: np.where(np.arange(k) == x[t], stay[h], (1 - stay[h]) / (k - 1)) for h in horizons if t + h <= 23}
            for name, f in fc.items():
                for h, p in f.items():
                    loss[name][h].append(-math.log(max(p[x[t + h]], 1e-12)))
                if 1 in f:
                    gone = 1 - f[1][x[t]]
                    leave[name].append((gone - float(x[t + 1] != x[t])) ** 2)
        print("D day", d, round(time.perf_counter() - t0), flush=True)
    out = {"log_loss": {m: {str(h): round(float(np.mean(v)), 4) for h, v in hs.items()} for m, hs in loss.items()},
           "leaves_within_the_hour_brier": {m: round(float(np.mean(v)), 4) for m, v in leave.items()},
           "beats_chain_share": {m: {str(h): round(better_share(loss[m][h], loss["clock-aware chain"][h]), 3) for h in horizons} for m in loss if m != "clock-aware chain"},
           "born_beats_twin_share": {str(h): round(better_share(loss["Born machine (day so far)"][h], loss["classical twin (day so far)"][h]), 3) for h in horizons},
           "born_beats_floored_twin_share": {str(h): round(better_share(loss["Born machine (day so far)"][h], loss["floored twin (day so far)"][h]), 3) for h in horizons},
           "born_beats_log_twin_share": {str(h): round(better_share(loss["Born machine (day so far)"][h], loss["log twin (day so far)"][h]), 3) for h in horizons},
           "semi_markov_beats_born_share": {str(h): round(better_share(loss["semi-Markov (how long he has been there)"][h], loss["Born machine (day so far)"][h]), 3) for h in horizons},
           "days_scored": len(days.seqs) - 14, "seconds": round(time.perf_counter() - t0)}
    print("D", out, flush=True)
    return out


# =================================================================================================
# S. Surprise: unusual days
# =================================================================================================


def hour_surprise(m: MPS | PlainTT, x: list[int]) -> list[float]:
    """-log P(place at each slot | the slots before it)."""
    out = []
    st = begin(m)
    right = rights(m)
    prev = close(m, st, right[0])
    for t, s in enumerate(x):
        nxt = push(m, st, t, s)
        cur = close(m, nxt, right[t + 1])
        out.append(-math.log(max(cur / prev, 1e-12)) if prev > 0 else -math.log(1e-12))
        if cur <= 0:  # a place the model thinks impossible: scored as such, then not held against the hours after
            nxt = push(m, st, t, None)
            cur = close(m, nxt, right[t + 1])
        st, prev = nxt / cur, 1.0  # renormalised each hour so long days never underflow
    return out


def auc(pos: list[float], neg: list[float]) -> float:
    return float(np.mean([1.0 if a > b else 0.5 if a == b else 0.0 for a in pos for b in neg]))


def experiment_s(days: Days) -> dict:
    k = days.k
    n = len(days.seqs)
    folds = [list(range(i, n, 5)) for i in range(5)]
    rng = np.random.default_rng(11)
    per_day: dict[str, dict[int, list[float]]] = defaultdict(dict)
    planted: dict[str, dict[str, list[float]]] = defaultdict(lambda: defaultdict(list))
    real: dict[str, dict[str, list[float]]] = defaultdict(lambda: defaultdict(list))
    hourly_norm: dict[str, dict[int, list[float]]] = defaultdict(lambda: defaultdict(list))
    for held in folds:
        hs = set(held)
        tr = [x for i, x in enumerate(days.seqs) if i not in hs]
        models = {"chain": build("chain", tr, k, alpha=0.25), "classical twin": train(build("twin", tr, k, noise=1e-3), tr, 0.001, 20), "Born machine": train(build("born", tr, k, noise=1e-3), tr, 0.001, 10)}
        freq = np.array([[sum(x[t] == s for x in tr) for s in range(k)] for t in range(24)])
        for i in held:
            x = days.seqs[i]
            fakes = []
            s0 = int(rng.integers(9, 16))
            odd = list(x)
            for t in range(s0, s0 + 3):
                odd[t] = int(min((s for s in range(k) if s != x[t]), key=lambda s: freq[t][s]))
            fakes.append(("an odd place for 3 hours", odd))
            fakes.append(("the day 3 hours late", [x[0]] * 3 + x[:-3]))
            other = days.seqs[int(rng.choice([j for j in held if j != i] or [i]))]
            fakes.append(("two days spliced at noon", x[:12] + other[12:]))
            for name, m in models.items():
                hsx = hour_surprise(m, x)
                per_day[name][i] = hsx
                for t, v in enumerate(hsx):
                    hourly_norm[name][t].append(v)
                real[name]["whole day"].append(sum(hsx))
                real[name]["worst hour"].append(max(hsx))
                for kind, f in fakes:
                    hf = hour_surprise(m, f)
                    planted[name][kind + " | whole day"].append(sum(hf))
                    planted[name][kind + " | worst hour"].append(max(hf))
    out: dict = {"auc_finding_planted_oddities": {}}
    for name in per_day:
        out["auc_finding_planted_oddities"][name] = {kind: round(auc(v, real[name][kind.split(" | ")[1]]), 3) for kind, v in planted[name].items()}
    totals = {name: {i: sum(v) for i, v in d.items()} for name, d in per_day.items()}
    out["most_unusual_days"] = {name: [(str(days.dates[i]), round(v, 1)) for i, v in sorted(t.items(), key=lambda kv: -kv[1])[:3]] for name, t in totals.items()}
    a, b = np.array([totals["chain"][i] for i in range(n)]), np.array([totals["Born machine"][i] for i in range(n)])
    out["chain_and_born_agree_rank_corr"] = round(float(np.corrcoef(np.argsort(np.argsort(a)), np.argsort(np.argsort(b)))[0, 1]), 3)
    # Today, so far: models trained on all his full days; compared with his held-out days over the same hours.
    upto = len(days.today)
    models = {"chain": build("chain", days.seqs, k, alpha=0.25), "classical twin": train(build("twin", days.seqs, k, noise=1e-3), days.seqs, 0.001, 20), "Born machine": train(build("born", days.seqs, k, noise=1e-3), days.seqs, 0.001, 10)}
    today = {}
    for name, m in models.items():
        hsx = hour_surprise(m, days.today + [days.today[-1]] * (24 - upto))[:upto]
        so_far = sum(hsx)
        usual = [sum(v[:upto]) for v in per_day[name].values()]
        worst = sorted(range(upto), key=lambda t: -hsx[t])[:3]
        today[name] = {"hours_so_far": upto, "surprise_so_far": round(so_far, 2), "share_of_days_less_surprising": round(float(np.mean([u < so_far for u in usual])), 3),
                       "most_surprising_hours": [(f"{t:02d}:00", round(hsx[t], 2), round(float(np.mean([v < hsx[t] for v in hourly_norm[name][t]])), 2)) for t in worst]}
    out["today"] = {"date": str(days.today_date), **today}
    print("S", out, flush=True)
    return out


# =================================================================================================
# M. Replanning a day's offers (model predictive control)
# =================================================================================================

OFFERS = [("revision", 2, 5.0, ("LIBRARY",)), ("gym", 1, 3.0, ("GYM",)), ("reading", 1, 2.0, ("HOME", "LIBRARY")), ("errand", 1, 1.5, ("TOWN",)), ("laundry", 1, 1.2, ("HOME",)), ("walk", 1, 1.0, ("HOME", "CAMPUS"))]
FIRST, LAST = 8, 22  # offers from 08:00, all over by 22:00
MISS = 0.5  # an offer he could not take costs half its value (a wasted interruption)


def plan(ev: dict[tuple[int, int], float], start: int, used: frozenset, exact: bool) -> list[tuple[int, int]]:
    """Blocks (offer, start hour) from [start], each offer once, no overlap, maximising the expected net value
    value * (p - MISS (1 - p)). Exact is a search over every plan (dynamic programming); greedy takes the best block
    first."""
    net = {key: OFFERS[key[0]][2] * (p - MISS * (1 - p)) for key, p in ev.items()}
    if exact:
        memo: dict = {}

        def f(s: int, mask: frozenset) -> tuple[float, tuple]:
            if s >= LAST:
                return 0.0, ()
            key = (s, mask)
            if key in memo:
                return memo[key]
            best = f(s + 1, mask)
            for o, (_, length, _, _) in enumerate(OFFERS):
                if o in mask or s + length > LAST:
                    continue
                v = net.get((o, s), -1.0)
                if v <= 0:
                    continue
                rest = f(s + length, mask | {o})
                if v + rest[0] > best[0]:
                    best = (v + rest[0], ((o, s),) + rest[1])
            memo[key] = best
            return best

        return list(f(start, used)[1])
    chosen: list[tuple[int, int]] = []
    taken: set[int] = set()
    for (o, s), v in sorted(net.items(), key=lambda kv: -kv[1]):
        length = OFFERS[o][1]
        if v <= 0 or o in used or o in {c[0] for c in chosen} or s < start or s + length > LAST:
            continue
        hrs = set(range(s, s + length))
        if hrs & taken:
            continue
        chosen.append((o, s))
        taken |= hrs
    return sorted(chosen, key=lambda c: c[1])


def chances(m: MPS | PlainTT | None, prefix: list[int], right: list | None, fits: list[tuple[int, ...]]) -> dict[tuple[int, int], float]:
    """P(he is somewhere the offer fits for its whole block | his day so far), for every offer and start."""
    out = {}
    h = len(prefix) - 1
    if m is None:
        return {(o, s): 1.0 for o in range(len(OFFERS)) for s in range(max(h, FIRST), LAST)}
    st = begin(m)
    for t, s in enumerate(prefix):
        st = push(m, st, t, s)
    base = close(m, st, right[len(prefix)])
    run = st
    for s in range(h + 1, LAST + 1):
        if s >= FIRST:
            for o, (_, length, _, _) in enumerate(OFFERS):
                if s + length <= LAST:
                    v = run
                    for u in range(s, s + length):
                        v = push(m, v, u, fits[o])
                    out[(o, s)] = close(m, v, right[s + length]) / base
        if s < len(m.a):
            run = push(m, run, s, None)
    # the block starting now: he is already where he is
    for o, (_, length, _, _) in enumerate(OFFERS):
        if h >= FIRST and h + length <= LAST and prefix[-1] in fits[o]:
            v = st
            for u in range(h + 1, h + length):
                v = push(m, v, u, fits[o])
            out[(o, h)] = close(m, v, right[h + length]) / base
    return out


def run_day(x: list[int], m, right, fits, exact: bool, closed: bool) -> tuple[float, int, int, int]:
    done: list[tuple[int, int]] = []
    current: list[tuple[int, int]] = []
    changes = 0
    busy_until = FIRST
    for h in range(FIRST, LAST):
        if closed or h == FIRST:
            used = frozenset(o for o, _ in done)
            ev = chances(m, x[: h + 1], right, fits)
            new = plan(ev, max(h, busy_until), used, exact)
            if h > FIRST and [c for c in new if c[1] > h] != [c for c in current if c[1] > h]:
                changes += 1
            current = new
        for o, s in current:
            if s == h and o not in {d[0] for d in done}:
                done.append((o, s))
                busy_until = s + OFFERS[o][1]
    value = 0.0
    good = 0
    for o, s in done:
        ok = all(x[u] in fits[o] for u in range(s, s + OFFERS[o][1]))
        value += OFFERS[o][2] if ok else -MISS * OFFERS[o][2]
        good += ok
    return value, len(done), good, changes


def experiment_m(days: Days) -> dict:
    k = days.k
    fits = [tuple(days.places.index(p) for p in names if p in days.places) for _, _, _, names in OFFERS]
    res: dict[str, list[tuple]] = defaultdict(list)
    t0 = time.perf_counter()
    for d in range(14, len(days.seqs)):
        tr, x = days.seqs[:d], days.seqs[d]
        chain = build("chain", tr, k, alpha=0.25)
        twin = train(build("twin", tr, k, noise=1e-3), tr, 0.001, 20)
        rc, rt = rights(chain), rights(twin)
        res["no forecast (assume he is free everywhere)"].append(run_day(x, None, None, fits, exact=False, closed=False))
        res["chain forecast, planned once at 08:00, exact"].append(run_day(x, chain, rc, fits, exact=True, closed=False))
        res["chain forecast, replanned hourly, greedy"].append(run_day(x, chain, rc, fits, exact=False, closed=True))
        res["chain forecast, replanned hourly, exact (MPC)"].append(run_day(x, chain, rc, fits, exact=True, closed=True))
        res["twin forecast, replanned hourly, exact (MPC)"].append(run_day(x, twin, rt, fits, exact=True, closed=True))
        hind = {(o, s): float(all(x[u] in fits[o] for u in range(s, s + OFFERS[o][1]))) for o in range(len(OFFERS)) for s in range(FIRST, LAST) if s + OFFERS[o][1] <= LAST}
        best = plan(hind, FIRST, frozenset(), exact=True)
        res["hindsight best (knew his day)"].append((sum(OFFERS[o][2] for o, _ in best), len(best), len(best), 0))
        print("M day", d, round(time.perf_counter() - t0), flush=True)
    top = float(np.mean([r[0] for r in res["hindsight best (knew his day)"]]))
    out = {name: {"value_per_day": round(float(np.mean([r[0] for r in rs])), 2), "of_hindsight_pct": round(100 * float(np.mean([r[0] for r in rs])) / top, 1),
                  "offers_per_day": round(float(np.mean([r[1] for r in rs])), 2), "offers_he_could_take_pct": round(100 * sum(r[2] for r in rs) / max(1, sum(r[1] for r in rs)), 1),
                  "plan_changes_per_day": round(float(np.mean([r[3] for r in rs])), 2)} for name, rs in res.items()}
    v = {name: [r[0] for r in rs] for name, rs in res.items()}
    out["mpc_beats_once_share"] = round(better_share([-a for a in v["chain forecast, replanned hourly, exact (MPC)"]], [-a for a in v["chain forecast, planned once at 08:00, exact"]]), 3)
    out["exact_beats_greedy_share"] = round(better_share([-a for a in v["chain forecast, replanned hourly, exact (MPC)"]], [-a for a in v["chain forecast, replanned hourly, greedy"]]), 3)
    out["twin_beats_chain_share"] = round(better_share([-a for a in v["twin forecast, replanned hourly, exact (MPC)"]], [-a for a in v["chain forecast, replanned hourly, exact (MPC)"]]), 3)
    out["days_scored"] = len(days.seqs) - 14
    out["seconds"] = round(time.perf_counter() - t0)
    print("M", out, flush=True)
    return out


def main() -> None:
    path = Path(sys.argv[1])
    only = set(sys.argv[2:]) or {"t", "t2", "t3", "th", "q", "w", "b", "d", "s", "m"}
    out_file = HERE / "round3_results.json"
    res = json.loads(out_file.read_text(encoding="utf-8")) if out_file.exists() else {}
    days = Days(path)
    res["days"] = len(days.seqs)
    runs = {"q": lambda: experiment_q(days), "w": lambda: experiment_w(days), "b": lambda: experiment_b(days), "d": lambda: experiment_d(days),
            "s": lambda: experiment_s(days), "m": lambda: experiment_m(days), "t": lambda: experiment_t(days), "t2": lambda: experiment_t2(days), "t3": lambda: experiment_t3(days, path), "th": lambda: experiment_t_half(path)}
    for name, run in runs.items():
        if name in only:
            res[name] = run()
            res["run_at"] = datetime.now().isoformat(timespec="seconds")
            out_file.write_text(json.dumps(res, indent=1), encoding="utf-8")
    print("done", flush=True)


if __name__ == "__main__":
    main()
