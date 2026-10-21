# mypy: disable-error-code="no-any-return, arg-type"
# (numpy returns Any to mypy; the maths here is checked by its tests.)
"""The models of the one-week trial, ported from research/quantum_spike (rounds 2 and 3).

Hourly days are lists of 24 place indices. Every model starts as the smoothed Markov chain and
is scored on days it never saw. The tensor networks are the classical twin trained in log space
(weights only add) and the Born machine (amplitudes that can cancel); the walks are the classical
continuous-time walk and the quantum stochastic walk (classical at omega = 1). See RECORD.md.
"""

from __future__ import annotations

import math
from collections import defaultdict
from collections.abc import Callable
from itertools import product
from typing import Any

import numpy as np
from scipy.linalg import expm  # type: ignore[import-untyped]
from scipy.optimize import minimize  # type: ignore[import-untyped]

Day = list[int]


# --- the chain ------------------------------------------------------------------------------


def chain_probs(train: list[Day], k: int, alpha: float) -> tuple[np.ndarray, list[np.ndarray]]:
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


def chain_loss(first: np.ndarray, trans: list[np.ndarray], x: Day) -> float:
    s = -math.log(first[x[0]])
    for t in range(1, len(x)):
        s -= math.log(trans[t - 1][x[t - 1], x[t]])
    return s


# --- tensor networks ------------------------------------------------------------------------


def _adam(
    params: list[np.ndarray], grads: list[np.ndarray], lr: float, state: dict[str, Any]
) -> None:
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


class TN:
    """A chain of 24 tensors. born=True: P(day) = psi^2 / Z; else the log-space classical twin."""

    def __init__(self, train: list[Day], k: int, born: bool, rng: np.random.Generator) -> None:
        self.k, self.born = k, born
        first, trans = chain_probs(train, k, 0.5)
        a = [np.zeros((k, k, k)) for _ in range(len(train[0]))]
        for s in range(k):
            a[0][0, s, s] = first[s]
        for t, tr in enumerate(trans, start=1):
            for i, s in product(range(k), range(k)):
                a[t][i, s, s] = tr[i, s]
        self.l, self.r = np.eye(k)[0], np.ones(k)
        if born:
            self.a = [np.sqrt(x) + 1e-3 * rng.standard_normal(x.shape) for x in a]
        else:
            self.a = [np.maximum(x + 1e-3 * np.abs(rng.standard_normal(x.shape)), 1e-4) for x in a]
            self.theta = [np.log(x) for x in self.a]

    def push(self, st: np.ndarray, t: int, s: int | None) -> np.ndarray:
        a = self.a[t]
        pick = range(self.k) if s is None else (s,)
        if self.born:
            return sum(a[:, j, :].T @ st @ a[:, j, :] for j in pick)
        return st @ a[:, list(pick), :].sum(axis=1)

    def begin(self) -> np.ndarray:
        return np.outer(self.l, self.l) if self.born else self.l.copy()

    def close(self, st: np.ndarray, right: np.ndarray) -> float:
        return float(np.sum(st * right)) if self.born else float(st @ right)

    def rights(self) -> list[np.ndarray]:
        out = [np.outer(self.r, self.r) if self.born else self.r.copy()]
        for t in range(len(self.a) - 1, -1, -1):
            a = self.a[t]
            if self.born:
                out.append(sum(a[:, j, :] @ out[-1] @ a[:, j, :].T for j in range(self.k)))
            else:
                out.append(a.sum(axis=1) @ out[-1])
        return out[::-1]

    def loss(self, x: Day) -> float:
        right = self.rights()
        z = self.close(self.begin(), right[0])
        st = self.begin()
        for t, s in enumerate(x):
            st = self.push(st, t, s)
        return -math.log(max(self.close(st, right[len(x)]), 1e-300) / z)

    def forecast(self, prefix: Day, right: list[np.ndarray]) -> np.ndarray:
        """P(place next hour | the day so far)."""
        st = self.begin()
        for t, s in enumerate(prefix):
            st = self.push(st, t, s)
        u = len(prefix)
        p = np.array([self.close(self.push(st, u, j), right[u + 1]) for j in range(self.k)])
        p = np.clip(p, 1e-12, None)
        return p / p.sum()

    def _grads(self, data: list[Day]) -> list[np.ndarray]:
        n = len(self.a)
        grads = [np.zeros_like(a) for a in self.a]
        if self.born:
            m = [np.outer(self.l, self.l)]
            for t in range(n):
                m.append(
                    sum(self.a[t][:, s, :].T @ m[-1] @ self.a[t][:, s, :] for s in range(self.k))
                )
            nn = [np.outer(self.r, self.r)]
            for t in range(n - 1, -1, -1):
                nn.append(
                    sum(self.a[t][:, s, :] @ nn[-1] @ self.a[t][:, s, :].T for s in range(self.k))
                )
            nn = nn[::-1]
            z = float(np.trace(m[n] @ nn[n]))
        else:
            sums = [a.sum(axis=1) for a in self.a]
            lz = [self.l]
            for t in range(n):
                lz.append(lz[-1] @ sums[t])
            rz = [self.r]
            for t in range(n - 1, -1, -1):
                rz.append(sums[t] @ rz[-1])
            rz = rz[::-1]
            z = float(lz[-1] @ self.r)
        for x in data:
            lefts = [self.l]
            for t in range(n):
                lefts.append(lefts[-1] @ self.a[t][:, x[t], :])
            rights = [self.r]
            for t in range(n - 1, -1, -1):
                rights.append(self.a[t][:, x[t], :] @ rights[-1])
            rights = rights[::-1]
            p = float(lefts[-1] @ self.r)
            g = (2.0 if self.born else 1.0) / p / len(data)
            for t in range(n):
                grads[t][:, x[t], :] -= g * np.outer(lefts[t], rights[t + 1])
        for t in range(n):
            if self.born:
                for s in range(self.k):
                    grads[t][:, s, :] += 2 * m[t] @ self.a[t][:, s, :] @ nn[t + 1] / z
            else:
                grads[t] += (np.outer(lz[t], rz[t + 1]) / z)[:, None, :]
        return grads

    def train(self, data: list[Day], lr: float, steps: int) -> TN:
        state: dict[str, Any] = {}
        for _ in range(steps):
            g = self._grads(data)
            if self.born:
                _adam(self.a, g, lr, state)
                for t in range(len(self.a)):
                    self.a[t] /= max(1.0, np.abs(self.a[t]).max())
            else:
                _adam(
                    self.theta, [gi * ai for gi, ai in zip(g, self.a, strict=True)], lr * 10, state
                )
                for t in range(len(self.a)):
                    self.theta[t] -= self.theta[t].max()
                    self.a[t] = np.exp(self.theta[t])
        return self


# --- next hour, by counting ------------------------------------------------------------------


def hierarchy(
    train: list[Day], k: int, b: float = 2.0, g: float = 2.0
) -> Callable[[int, int], np.ndarray]:
    """P(next hour | place, hour) backing off to (place, part of day) and then to place."""
    by_hour: dict[tuple[int, int], np.ndarray] = defaultdict(lambda: np.zeros(k))
    by_band: dict[tuple[int, int], np.ndarray] = defaultdict(lambda: np.zeros(k))
    by_place: dict[int, np.ndarray] = defaultdict(lambda: np.zeros(k))
    for x in train:
        for t in range(len(x) - 1):
            by_hour[(x[t], t)][x[t + 1]] += 1
            by_band[(x[t], t // 4)][x[t + 1]] += 1
            by_place[x[t]][x[t + 1]] += 1

    def p(place: int, t: int) -> np.ndarray:
        c = by_place.get(place, np.zeros(k))
        q = (c + 1.0 / k) / (c.sum() + 1.0)
        c = by_band.get((place, t // 4), np.zeros(k))
        q = (c + g * q) / (c.sum() + g)
        c = by_hour.get((place, t), np.zeros(k))
        return (c + b * q) / (c.sum() + b)

    return p


def dwell(prefix: Day) -> int:
    n = 1
    while n < len(prefix) and prefix[-1 - n] == prefix[-1]:
        n += 1
    return min(n, 6)


def semi_markov(train: list[Day], k: int, beta: float = 8.0) -> Callable[[Day], np.ndarray]:
    """P(next hour | place, hours there so far, part of day), backing off to the clock-aware
    chain."""
    _, trans = chain_probs(train, k, 0.25)
    c: dict[tuple[int, int, int], np.ndarray] = defaultdict(lambda: np.zeros(k))
    for x in train:
        for t in range(len(x) - 1):
            c[(x[t], dwell(x[: t + 1]), t // 4)][x[t + 1]] += 1

    def p(prefix: Day) -> np.ndarray:
        t = len(prefix) - 1
        cc = c.get((prefix[-1], dwell(prefix), t // 4), np.zeros(k))
        return (cc + beta * trans[t][prefix[-1]]) / (cc.sum() + beta)

    return p


def interfere(p: np.ndarray, q: np.ndarray, theta: float) -> np.ndarray:
    r = np.clip(p + q + 2 * math.cos(theta) * np.sqrt(p * q), 1e-12, None)
    return r / r.sum()


# --- walks ----------------------------------------------------------------------------------


def walk_probs(kind: str, th: np.ndarray, rates: np.ndarray, h: int) -> np.ndarray:
    k = len(rates)
    eps = 1 / (1 + math.exp(-th[1])) * 0.2
    tau = math.exp(th[0])
    if kind == "classical":
        r = rates * np.exp(th[2 : 2 + k])[:, None]
        p = expm(tau * h * (r - np.diag(r.sum(axis=1))))
    else:
        omega = 1 / (1 + math.exp(-th[2 + k]))
        hm = -(rates + rates.T) / 2 + np.diag(th[2 : 2 + k])
        r = rates * np.exp(th[3 + k : 3 + 2 * k])[:, None]
        np.fill_diagonal(r, 0)
        eye = np.eye(k)
        diss = np.zeros((k * k, k * k))
        pops = np.arange(k) * (k + 1)
        diss[np.ix_(pops, pops)] = r.T
        out_rates = np.diag(r.sum(axis=1))
        diss -= 0.5 * (np.kron(out_rates, eye) + np.kron(eye, out_rates))
        lv = -1j * (1 - omega) * (np.kron(hm, eye) - np.kron(eye, hm.T)) + omega * diss
        p = expm(tau * h * lv)[np.ix_(pops, pops)].real.T
    p = np.clip(p, 1e-12, None)
    p = p / p.sum(axis=1, keepdims=True)
    return (1 - eps) * p + eps / k


def fit_walk(kind: str, train: list[Day], k: int) -> tuple[np.ndarray, np.ndarray, float]:
    """The walk's numbers fitted on [train]; returns (params, rates, omega or 1.0)."""
    one = np.full((k, k), 0.5)
    counts = {h: np.zeros((k, k)) for h in (1, 2, 3)}
    for x in train:
        for t in range(len(x) - 1):
            one[x[t], x[t + 1]] += 1
        for h in (1, 2, 3):
            for t in range(len(x) - h):
                counts[h][x[t], x[t + h]] += 1
    rates = one / one.sum(axis=1, keepdims=True)
    np.fill_diagonal(rates, 0)
    size = 2 + k if kind == "classical" else 3 + 2 * k
    bounds = [(-6.0, 4.0), (-10.0, 5.0)] + [(-5.0, 5.0)] * (size - 2)
    if kind != "classical":
        bounds[2 + k] = (-10.0, 10.0)

    def f(th: np.ndarray) -> float:
        nll = -sum(
            float(np.sum(c * np.log(walk_probs(kind, th, rates, h)))) for h, c in counts.items()
        )
        return nll + 0.01 * float(np.sum(th[2:] ** 2))

    best = None
    for tau0 in (-1.0, 0.0, 1.0):
        x0 = np.zeros(size)
        x0[0], x0[1] = tau0, -2.0
        r = minimize(f, x0, method="L-BFGS-B", bounds=bounds, options={"maxiter": 200})
        if best is None or r.fun < best.fun:
            best = r
    assert best is not None
    omega = 1.0 if kind == "classical" else 1 / (1 + math.exp(-best.x[2 + k]))
    return best.x, rates, omega
