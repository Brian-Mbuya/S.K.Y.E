# mypy: disable-error-code="no-any-return"
# (numpy returns Any to mypy; the maths here is checked by its tests.)
"""The one-week trial, scored every day (2026-10-21, Brian: "implement everything, we'll take them
for a one week test run").

The phone runs round 3's winners (calibrated, duration-aware "where next", the unusual-day score,
nudges that learn with a random hold-back). Each night the Dell scores yesterday, on his real
place log, with every model trained only on the days before it: the old ways, the winners, and the
quantum models that lost in research, running in shadow (they steer nothing). The week ends with
a verdict from fresh data. Results: GET /learning/trial.
"""

from __future__ import annotations

import logging
import math
from bisect import bisect_right
from collections import defaultdict
from datetime import UTC, date, datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo

import numpy as np
from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.learning import trial_models as tm
from app.messages.understand import _pref, _put
from app.models import ContextEvent, Recommendation

logger = logging.getLogger(__name__)
router = APIRouter(tags=["learning"])

ZONE = ZoneInfo("Africa/Nairobi")
TRIAL_FROM = date(2026, 10, 21)
TRIAL_DAYS = 7
KEY = "trial.days"
MIN_TRAIN_DAYS = 14
WINDOW = timedelta(minutes=30)


# --- his days -------------------------------------------------------------------------------


async def readings(
    session: AsyncSession, user_id: str, since: datetime
) -> list[tuple[datetime, str]]:
    rows = (
        await session.execute(
            select(ContextEvent.occurred_at, ContextEvent.features)
            .where(
                ContextEvent.user_id == user_id,
                ContextEvent.source == "place",
                ContextEvent.occurred_at >= since,
            )
            .order_by(ContextEvent.occurred_at)
        )
    ).all()
    out = []
    for at, features in rows:
        place = (features or {}).get("place") if isinstance(features, dict) else None
        if place and place != "UNKNOWN":
            out.append((at.astimezone(ZONE).replace(tzinfo=None), str(place)))
    return out


def stays(rows: list[tuple[datetime, str]]) -> list[tuple[str, datetime]]:
    """Readings to stays: a new stay once a different place has held five minutes."""
    out: list[tuple[str, datetime]] = []
    cand: tuple[str, datetime] | None = None
    for when, place in rows:
        if out and place == out[-1][0]:
            cand = None
            continue
        if cand is None or cand[0] != place:
            cand = (place, when)
        if (when - cand[1]).total_seconds() >= 300 or not out:
            out.append(cand)
            cand = None
    return out


def hourly(vs: list[tuple[str, datetime]], idx: dict[str, int], day: date) -> list[int]:
    times = [t for _, t in vs]
    home = idx.get("HOME", 0)
    row = []
    for h in range(24):
        i = bisect_right(times, datetime.combine(day, datetime.min.time()) + timedelta(hours=h)) - 1
        row.append(idx[vs[i][0]] if i >= 0 else home)
    return row


# --- next place, the old way and the trial's way --------------------------------------------


def _daypart(h: int) -> str:
    return (
        "morning" if 5 <= h <= 11 else "afternoon" if h <= 16 else "evening" if h <= 21 else "night"
    )


def moves(vs: list[tuple[str, datetime]]) -> list[tuple[str, str, datetime]]:
    return [
        (vs[i - 1][0], vs[i][0], vs[i][1]) for i in range(1, len(vs)) if vs[i - 1][0] != vs[i][0]
    ]


def _w(at: datetime, now: datetime) -> float:
    return 0.5 ** (max((now - at).total_seconds(), 0) / 86400 / 21.0)


def old_next(
    mv: list[tuple[str, str, datetime]], frm: str, now: datetime, places: list[str]
) -> dict[str, float]:
    """Skye's predictor before the trial: the most specific pool with four moves, its share as
    the chance."""
    here = [m for m in mv if m[0] == frm and m[2] < now]
    dp = [m for m in here if _daypart(m[2].hour) == _daypart(now.hour)]
    day = [m for m in dp if (m[2].weekday() >= 5) == (now.weekday() >= 5)]
    pool = next((p for p in (day, dp, here) if len(p) >= 4), None)
    if pool is None:
        return {}
    w: dict[str, float] = defaultdict(float)
    for m in pool:
        w[m[1]] += _w(m[2], now)
    total = sum(w.values())
    top = max(w, key=lambda k: w[k])
    rest = [p for p in places if p not in (top, frm)]
    out = {p: (1 - w[top] / total) / max(1, len(rest)) for p in rest}
    out[top] = w[top] / total
    return out


def new_next(
    mv: list[tuple[str, str, datetime]],
    frm: str,
    now: datetime,
    places: list[str],
    b: float = 2.0,
    c: float = 2.0,
) -> dict[str, float]:
    """The trial's: a Bayesian hierarchy (this kind of day and part of day > part of day > here >
    anywhere)."""
    others = [p for p in places if p != frm]
    if not others:
        return {}
    past = [m for m in mv if m[2] < now]

    def counts(rows: list[tuple[str, str, datetime]]) -> dict[str, float]:
        d: dict[str, float] = defaultdict(float)
        for m in rows:
            d[m[1]] += _w(m[2], now)
        return d

    allc = counts([m for m in past if m[1] != frm])
    n = sum(allc.values())
    base = {p: (allc[p] + 0.5) / (n + 0.5 * len(others)) for p in others}

    def level(
        rows: list[tuple[str, str, datetime]], prior: dict[str, float], s: float
    ) -> dict[str, float]:
        k = counts(rows)
        tot = sum(k.values())
        return {p: (k[p] + s * prior[p]) / (tot + s) for p in others}

    here = [m for m in past if m[0] == frm]
    dp = [m for m in here if _daypart(m[2].hour) == _daypart(now.hour)]
    day = [m for m in dp if (m[2].weekday() >= 5) == (now.weekday() >= 5)]
    if len(here) < 4:
        return {}
    return level(day, level(dp, level(here, base, 1.0), b), c)


# --- nudges -----------------------------------------------------------------------------------


async def nudge_day(session: AsyncSession, user_id: str, day: date) -> dict[str, Any]:
    """Each nag kind that day: said, held as a holdout, held as learned-quiet; and how often the
    goal followed within 30 minutes (he plugged in; the screen went off and stayed off), said and
    held back."""
    start = datetime.combine(day, datetime.min.time(), tzinfo=ZONE)
    end = start + timedelta(days=1)
    recs = (
        await session.execute(
            select(
                Recommendation.decided_at,
                Recommendation.action,
                Recommendation.delivered,
                Recommendation.suppressed_by,
            ).where(
                Recommendation.user_id == user_id,
                Recommendation.decided_at >= start,
                Recommendation.decided_at < end,
                Recommendation.action.in_(["CHARGE_NOW", "SLEEP_NOW"]),
            )
        )
    ).all()
    events = (
        await session.execute(
            select(ContextEvent.occurred_at, ContextEvent.source, ContextEvent.features)
            .where(
                ContextEvent.user_id == user_id,
                ContextEvent.source.in_(["device", "screen"]),
                ContextEvent.occurred_at >= start,
                ContextEvent.occurred_at < end + timedelta(hours=2),
            )
            .order_by(ContextEvent.occurred_at)
        )
    ).all()
    charging = [
        at
        for at, src, f in events
        if src == "device" and isinstance(f, dict) and f.get("charging") is True
    ]
    screen = [
        (at, bool(f.get("screen_on")))
        for at, src, f in events
        if src == "screen" and isinstance(f, dict) and "screen_on" in f
    ]

    def goal(action: str, at: datetime) -> bool:
        if action == "CHARGE_NOW":
            return any(at < c <= at + WINDOW for c in charging)
        for t, on in screen:
            if at < t <= at + WINDOW and not on:
                return not any(t < t2 <= t + WINDOW and on2 for t2, on2 in screen)
        return False

    out: dict[str, Any] = {}
    for action in ("CHARGE_NOW", "SLEEP_NOW"):
        said = [r for r in recs if r.action == action and r.delivered]
        held = [r for r in recs if r.action == action and r.suppressed_by == "holdout"]
        quiet = [r for r in recs if r.action == action and r.suppressed_by == "learned_quiet"]
        out[action] = {
            "said": len(said),
            "holdout": len(held),
            "learned_quiet": len(quiet),
            "goal_after_said": sum(goal(action, r.decided_at) for r in said),
            "goal_after_holdout": sum(goal(action, r.decided_at) for r in held),
        }
    return out


# --- one day ----------------------------------------------------------------------------------


def _ll(p: np.ndarray | dict[str, float], y: Any) -> float:
    v = p[y] if not isinstance(p, dict) else p.get(y, 0.0)
    return -math.log(max(float(v), 1e-9))


def score_day(
    days: list[list[int]],
    dates: list[date],
    vs: list[tuple[str, datetime]],
    places: list[str],
    target: date,
) -> dict[str, Any] | None:
    """Every model on [target], trained on the days before it."""
    if target not in dates:
        return None
    i = dates.index(target)
    tr, x = days[:i], days[i]
    if len(tr) < MIN_TRAIN_DAYS:
        return None
    k = len(places)
    rng = np.random.default_rng(7)
    out: dict[str, Any] = {"train_days": len(tr)}
    # Whole day: how surprised each model is by it (nats; lower is better).
    first, trans = tm.chain_probs(tr, k, 0.25)
    twin = tm.TN(tr, k, born=False, rng=rng).train(tr, 0.003, 10)
    born = tm.TN(tr, k, born=True, rng=rng).train(tr, 0.001, 10)
    out["day_surprise"] = {
        "chain": tm.chain_loss(first, trans, x),
        "classical twin": twin.loss(x),
        "Born machine (shadow)": born.loss(x),
    }
    # How unusual the day was against the training days, by the chain.
    others = [tm.chain_loss(first, trans, d) for d in tr[-28:]]
    out["unusual_share"] = sum(o < out["day_surprise"]["chain"] for o in others) / len(others)
    # Next hour, through the day.
    hier = tm.hierarchy(tr, k)
    semi = tm.semi_markov(tr, k)
    rt, rb = twin.rights(), born.rights()
    # Interference (shadow): p from where he is, q from the clock; one phase against one weight,
    # both fitted on the training days.
    qc: dict[tuple[int, int], np.ndarray] = defaultdict(lambda: np.zeros(k))
    for d, day in zip(dates[:i], tr, strict=True):
        for t in range(23):
            qc[(t, int(d.weekday() >= 5))][day[t + 1]] += 1

    def q_of(t: int, we: int) -> np.ndarray:
        c = qc.get((t, we), np.zeros(k))
        return (c + 0.5) / (c.sum() + 0.5 * k)

    fit_rows = [
        (hier(day[t], t), q_of(t, int(d.weekday() >= 5)), day[t + 1])
        for d, day in zip(dates[:i], tr, strict=True)
        for t in range(23)
    ]
    grid = np.linspace(0, math.pi, 13)
    theta = min(grid, key=lambda th: sum(_ll(tm.interfere(p, q, th), y) for p, q, y in fit_rows))
    weights = np.linspace(0, 1, 11)
    w = min(weights, key=lambda ww: sum(_ll(ww * p + (1 - ww) * q, y) for p, q, y in fit_rows))
    nh: dict[str, list[float]] = defaultdict(list)
    we = int(target.weekday() >= 5)
    for t in range(23):
        y = x[t + 1]
        p = hier(x[t], t)
        q = q_of(t, we)
        nh["chain"].append(_ll(trans[t][x[t]], y))
        nh["hierarchy (trial)"].append(_ll(p, y))
        nh["semi-Markov (trial)"].append(_ll(semi(x[: t + 1]), y))
        nh["classical twin, day so far"].append(_ll(twin.forecast(x[: t + 1], rt), y))
        nh["Born machine, day so far (shadow)"].append(_ll(born.forecast(x[: t + 1], rb), y))
        nh["classical mix"].append(_ll(w * p + (1 - w) * q, y))
        nh["interference (shadow)"].append(_ll(tm.interfere(p, q, theta), y))
    out["next_hour"] = {m: float(np.mean(v)) for m, v in nh.items()}
    out["interference_phase"] = float(theta)
    # Walks, 1 to 3 hours ahead (shadow: the quantum stochastic walk).
    walks: dict[str, list[float]] = defaultdict(list)
    fitted = {kind: tm.fit_walk(kind, tr, k) for kind in ("classical", "qsw")}
    probs = {
        (kind, h): tm.walk_probs(kind, f[0], f[1], h)
        for kind, f in fitted.items()
        for h in (1, 2, 3)
    }
    for t in range(21):
        for h in (1, 2, 3):
            walks[f"classical walk {h}h"].append(_ll(probs[("classical", h)][x[t]], x[t + h]))
            walks[f"quantum stochastic walk {h}h (shadow)"].append(
                _ll(probs[("qsw", h)][x[t]], x[t + h])
            )
    out["walks"] = {m: float(np.mean(v)) for m, v in walks.items()}
    out["qsw_omega"] = fitted["qsw"][2]
    # Next place at each move he made that day: the old predictor against the trial's.
    mv = moves(vs)
    np_: dict[str, list[float]] = defaultdict(list)
    right: dict[str, int] = defaultdict(int)
    n_moves = 0
    for frm, to, at in mv:
        if at.date() != target:
            continue
        old = old_next(mv, frm, at, places)
        new = new_next(mv, frm, at, places)
        if not old or not new:
            continue
        n_moves += 1
        for name, dist in (("old predictor", old), ("trial hierarchy", new)):
            np_[name].append(_ll(dist, to))
            right[name] += int(max(dist, key=lambda p: dist[p]) == to)
    out["next_place"] = {
        "moves": n_moves,
        **{m: {"log_loss": float(np.mean(v)), "top_right": right[m]} for m, v in np_.items()},
    }
    return out


async def score(session: AsyncSession, user_id: str, target: date) -> dict[str, Any] | None:
    since = datetime.combine(target - timedelta(days=60), datetime.min.time(), tzinfo=ZONE)
    rows = await readings(session, user_id, since)
    vs = stays(rows)
    if len(vs) < 20:
        return None
    places = sorted({p for p, _ in vs})
    idx = {p: i for i, p in enumerate(places)}
    first = vs[0][1].date() + timedelta(days=1)
    dates = [first + timedelta(days=n) for n in range((target - first).days + 1)]
    days = [hourly(vs, idx, d) for d in dates]
    out = score_day(days, dates, vs, places, target)
    if out is None:
        return None
    out["nudges"] = await nudge_day(session, user_id, target)
    out["scored_at"] = datetime.now(UTC).isoformat()
    return out


async def run(session: AsyncSession, user_id: str, today: date | None = None) -> list[str]:
    """Score every trial day up to yesterday that is not scored yet."""
    today = today or datetime.now(ZONE).date()
    row = await _pref(session, user_id, KEY)
    have = dict(row.value) if row is not None and isinstance(row.value, dict) else {}
    done = []
    for n in range(TRIAL_DAYS + 3):
        d = TRIAL_FROM + timedelta(days=n)
        if d >= today or d.isoformat() in have:
            continue
        result = await score(session, user_id, d)
        if result is not None:
            have[d.isoformat()] = result
            done.append(d.isoformat())
    if done:
        await _put(session, user_id, KEY, have)
    return done


def summary(days: dict[str, Any]) -> dict[str, Any]:
    """The week so far: each model's mean over the scored days (lower is better), and the nudges
    added up."""

    def mean_of(section: str) -> dict[str, float]:
        acc: dict[str, list[float]] = defaultdict(list)
        for d in days.values():
            for m, v in (d.get(section) or {}).items():
                if isinstance(v, int | float):
                    acc[m].append(float(v))
        return {m: round(sum(v) / len(v), 4) for m, v in acc.items()}

    nudges: dict[str, defaultdict[str, int]] = {}
    for d in days.values():
        for action, counts in (d.get("nudges") or {}).items():
            tot = nudges.setdefault(action, defaultdict(int))
            for k, v in counts.items():
                tot[k] += int(v)
    return {
        "days_scored": len(days),
        "day_surprise": mean_of("day_surprise"),
        "next_hour": mean_of("next_hour"),
        "walks": mean_of("walks"),
        "nudges": {a: dict(v) for a, v in nudges.items()},
    }


@router.get("/learning/trial")
async def trial(
    user_id: str = Depends(get_current_user_id), session: AsyncSession = Depends(get_session)
) -> dict[str, Any]:
    row = await _pref(session, user_id, KEY)
    days = dict(row.value) if row is not None and isinstance(row.value, dict) else {}
    return {"from": TRIAL_FROM.isoformat(), "days": days, "summary": summary(days)}
