"""Round 3, the nudge experiments (2026-10-20; Brian allowed exporting his nudge, battery and screen logs to a file
outside the repo). Two questions:

N  When should Skye nudge, and when stay quiet? From his month of CHARGE_NOW and SLEEP_NOW nudges: what a nudge
   actually changed (did he charge, did the screen go off), then a replay of his real moments in which each decision
   rule starts knowing nothing and learns as it goes: never, always, what Skye did, the best current guess (greedy
   Bayes), Thompson sampling, optimism (UCB) and active inference (expected free energy: value plus what the
   answer would teach).
O  Order effects (quantum cognition): does his answer to a nudge depend on which nudge came just before it, and does
   it follow the quantum model's parameter-free prediction (the QQ equality)?

Run:  python research/quantum_spike/round3_nudges.py <recs.txt> <battery.txt> <screen.txt>
Inputs are Dell exports kept outside the repository. The results file holds numbers only.
"""

from __future__ import annotations

import json
import math
import sys
from bisect import bisect_left, bisect_right
from collections import defaultdict
from datetime import datetime, timedelta
from pathlib import Path

import numpy as np

HERE = Path(__file__).parent
STEP = timedelta(minutes=10)
WINDOW = timedelta(minutes=30)
COST_NUDGE, COST_DISMISS = 0.1, 0.2  # an interruption, and an extra cost when he swipes it away


def when(s: str) -> datetime:
    return datetime.fromisoformat(s.strip()[:19])


def load(recs: Path, battery: Path, screen: Path) -> tuple[list, list, list]:
    nudges = []
    for line in recs.read_text(encoding="utf-8").splitlines():
        f = line.split("|")
        if len(f) >= 7 and f[2] == "t" and f[1] in ("CHARGE_NOW", "SLEEP_NOW"):
            nudges.append((when(f[0]), f[1], f[3] == "dismissed"))
    bat = sorted({(when(f[0]), int(f[1]), f[2] == "true") for f in (line.split("|") for line in battery.read_text(encoding="utf-8").splitlines()) if len(f) >= 3 and f[1].isdigit()})
    scr = sorted({(when(f[0]), f[1] == "true") for f in (line.split("|") for line in screen.read_text(encoding="utf-8").splitlines()) if len(f) >= 2 and f[1] in ("true", "false")})
    return nudges, bat, scr


def moments(nudges: list, bat: list, scr: list) -> dict[str, list[dict]]:
    """Every 10 minutes, the moments a nudge could fit: battery at 30% or less and not charging (CHARGE), or the
    screen on between 22:00 and 04:00 (SLEEP). Each with its situation, whether a nudge went out (within 5 minutes)
    and whether the goal happened within 30 minutes (he charged; the screen went off and stayed off 30 minutes)."""
    bt = [b[0] for b in bat]
    st = [s[0] for s in scr]
    sent = defaultdict(list)
    for t, kind, dismissed in nudges:
        sent[kind].append((t, dismissed))
    for kind in sent:
        sent[kind].sort()
    out: dict[str, list[dict]] = {"CHARGE_NOW": [], "SLEEP_NOW": []}
    t = max(bat[0][0], scr[0][0]).replace(second=0, microsecond=0)
    end = min(bat[-1][0], scr[-1][0]) - WINDOW
    while t < end:
        i = bisect_right(bt, t) - 1
        j = bisect_right(st, t) - 1
        if i < 0 or j < 0:
            t += STEP
            continue
        pct, charging = bat[i][1], bat[i][2]
        screen_on = scr[j][1] and t - scr[j][0] <= timedelta(minutes=10)
        hour = t.hour
        band = "night" if hour < 6 else "day" if hour < 18 else "evening"
        for kind in ("CHARGE_NOW", "SLEEP_NOW"):
            if kind == "CHARGE_NOW" and not (pct <= 30 and not charging and t - bat[i][0] <= timedelta(minutes=20)):
                continue
            if kind == "SLEEP_NOW" and not (screen_on and (hour >= 22 or hour < 4)):
                continue
            ts = [s[0] for s in sent[kind]]
            k = bisect_left(ts, t - timedelta(minutes=5))
            nudged = k < len(ts) and ts[k] < t + timedelta(minutes=5)
            dismissed = nudged and sent[kind][k][1]
            if kind == "CHARGE_NOW":
                a, b = bisect_right(bt, t), bisect_right(bt, t + WINDOW)
                goal = any(x[2] for x in bat[a:b])
                cell = (("10 or less" if pct <= 10 else "11-20" if pct <= 20 else "21-30"), band, "screen on" if screen_on else "screen off")
            else:
                a, b = bisect_right(st, t), bisect_right(st, t + WINDOW)
                goal = False
                for x in scr[a:b]:
                    if not x[1]:
                        c, d = bisect_right(st, x[0]), bisect_right(st, x[0] + WINDOW)
                        if not any(y[1] for y in scr[c:d]):
                            goal = True
                            break
                cell = ("22-24" if hour >= 22 else "00-02" if hour < 2 else "02-04", "Fri/Sat night" if (t - timedelta(hours=4)).weekday() in (4, 5) else "school night")
            out[kind].append({"t": t, "cell": cell, "nudged": nudged, "dismissed": dismissed, "goal": goal})
        t += STEP
    return out


def effect(ms: list[dict]) -> dict:
    """What a nudge changed, by situation: the goal's rate with and without one, and how often he swiped it away."""
    by: dict = defaultdict(lambda: {"n_nudged": 0, "goal_nudged": 0, "n_quiet": 0, "goal_quiet": 0, "dismissed": 0})
    for m in ms:
        c = by[" / ".join(m["cell"])]
        if m["nudged"]:
            c["n_nudged"] += 1
            c["goal_nudged"] += m["goal"]
            c["dismissed"] += m["dismissed"]
        else:
            c["n_quiet"] += 1
            c["goal_quiet"] += m["goal"]
    rows = {}
    for cell, c in sorted(by.items()):
        rows[cell] = {"moments_nudged": c["n_nudged"], "moments_quiet": c["n_quiet"],
                      "goal_rate_nudged": round(c["goal_nudged"] / c["n_nudged"], 3) if c["n_nudged"] else None,
                      "goal_rate_quiet": round(c["goal_quiet"] / c["n_quiet"], 3) if c["n_quiet"] else None,
                      "dismissed_rate": round(c["dismissed"] / c["n_nudged"], 3) if c["n_nudged"] else None}
    n1, g1 = sum(m["nudged"] for m in ms), sum(m["goal"] for m in ms if m["nudged"])
    n0, g0 = len(ms) - n1, sum(m["goal"] for m in ms if not m["nudged"])
    # within-situation difference, weighted by how often each situation comes up (a stratified estimate)
    diff, weight = 0.0, 0
    for c in by.values():
        if c["n_nudged"] and c["n_quiet"]:
            w = c["n_nudged"] + c["n_quiet"]
            diff += w * (c["goal_nudged"] / c["n_nudged"] - c["goal_quiet"] / c["n_quiet"])
            weight += w
    return {"moments": len(ms), "nudged": n1, "goal_rate_nudged": round(g1 / max(1, n1), 3), "goal_rate_quiet": round(g0 / max(1, n0), 3),
            "difference_within_situations": round(diff / max(1, weight), 3), "by_situation": rows}


def truth(ms: list[dict]) -> dict:
    """His response model, from the whole month (Beta(1,1) smoothing): the chances the replay draws from."""
    t: dict = defaultdict(lambda: [1, 2, 1, 2, 1, 2])  # goal|nudge (hits, trials), goal|quiet, dismissed|nudge
    for m in ms:
        c = t[m["cell"]]
        if m["nudged"]:
            c[0] += m["goal"]
            c[1] += 1
            c[4] += m["dismissed"]
            c[5] += 1
        else:
            c[2] += m["goal"]
            c[3] += 1
    sent = [m for m in ms if m["nudged"]]
    swipe = (sum(m["dismissed"] for m in sent) + 1) / (len(sent) + 2)
    # a situation where no nudge ever went out is assumed unmoved by one (no invented effect)
    return {cell: ((c[0] / c[1]) if c[1] > 2 else c[2] / c[3], c[2] / c[3], (c[4] / c[5]) if c[5] > 2 else swipe) for cell, c in t.items()}


def bern_h(p: float) -> float:
    p = min(max(p, 1e-12), 1 - 1e-12)
    return -(p * math.log(p) + (1 - p) * math.log(1 - p))


def expected_h(a: float, b: float, draws: np.ndarray) -> float:
    """E[H(Bernoulli(p))] for p ~ Beta(a, b), by a fixed set of draws."""
    p = np.clip(draws, 1e-12, 1 - 1e-12)
    return float(np.mean(-(p * np.log(p) + (1 - p) * np.log(1 - p))))


def replay(ms: list[dict], world: dict, policy: str, seed: int, costs: tuple[float, float] = (COST_NUDGE, COST_DISMISS)) -> tuple[float, int, int]:
    """His real moments in time order; the policy decides, the world (his response model) answers, the policy learns
    from the answer to the action it took. Returns (value per moment, nudges sent, nudges swiped away)."""
    rng = np.random.default_rng(seed)
    cost_nudge, cost_dismiss = costs
    post: dict = defaultdict(lambda: {"n": [1.0, 1.0], "q": [1.0, 1.0], "d": [1.0, 1.0]})  # Beta(a, b) per cell
    pooled = {"n": [1.0, 1.0], "q": [1.0, 1.0], "d": [1.0, 1.0]}  # every situation together, for the shared prior
    weight = 0.25 if "light" in policy else 1.0
    total, sent, swiped = 0.0, 0, 0
    for step, m in enumerate(ms, start=1):
        pn, pq, pd = world[m["cell"]]
        own = post[m["cell"]]
        if "shared" in policy:
            # a situation starts from what all situations together say, worth 4 moments, then learns its own way
            def mix(key: str) -> list[float]:
                pa, pb = pooled[key]
                return [own[key][0] - 1 + 4 * pa / (pa + pb), own[key][1] - 1 + 4 * pb / (pa + pb)]

            b = {key: mix(key) for key in ("n", "q", "d")}
        else:
            b = own
        mean_n, mean_q, mean_d = (b["n"][0] / sum(b["n"]), b["q"][0] / sum(b["q"]), b["d"][0] / sum(b["d"]))
        value_n = mean_n - cost_nudge - cost_dismiss * mean_d
        if policy == "never":
            act = False
        elif policy == "always":
            act = True
        elif policy == "what Skye did":
            act = m["nudged"]
        elif policy == "best guess (greedy Bayes)":
            act = value_n > mean_q
        elif policy == "Thompson sampling":
            act = rng.beta(*b["n"]) - cost_nudge - cost_dismiss * rng.beta(*b["d"]) > rng.beta(*b["q"])
        elif policy == "optimism (UCB)":
            bonus = lambda ab: math.sqrt(2 * math.log(step) / sum(ab))  # noqa: E731
            act = value_n + bonus(b["n"]) > mean_q + bonus(b["q"])
        elif policy == "oracle (knows his response model)":
            act = pn - cost_nudge - cost_dismiss * pd > pq
        else:  # active inference: least expected free energy = most (expected value + expected information gain)
            draws_n = rng.beta(*b["n"], size=64)
            draws_q = rng.beta(*b["q"], size=64)
            gain_n = bern_h(mean_n) - expected_h(*b["n"], draws_n)
            gain_q = bern_h(mean_q) - expected_h(*b["q"], draws_q)
            act = value_n + weight * gain_n > mean_q + weight * gain_q
        if act:
            goal = rng.random() < pn
            dis = rng.random() < pd
            total += goal - cost_nudge - cost_dismiss * dis
            sent += 1
            swiped += dis
            for post_b in (own, pooled):
                post_b["n"][0 if goal else 1] += 1
                post_b["d"][0 if dis else 1] += 1
        else:
            goal = rng.random() < pq
            total += goal
            for post_b in (own, pooled):
                post_b["q"][0 if goal else 1] += 1
    return total / len(ms), sent, swiped


POLICIES = ["never", "always", "what Skye did", "best guess (greedy Bayes)", "best guess, shared prior", "Thompson sampling", "optimism (UCB)",
            "active inference (expected free energy)", "active inference, light curiosity", "active inference, shared prior", "oracle (knows his response model)"]


def experiment_n(ms_by: dict[str, list[dict]]) -> dict:
    out = {}
    for kind, ms in ms_by.items():
        world = truth(ms)
        res = {}
        sens_pols = ("never", "what Skye did", "best guess (greedy Bayes)", "active inference (expected free energy)", "oracle (knows his response model)")
        sens = {}
        for costs in ((0.0, 0.0), (0.05, 0.1), (0.2, 0.4)):
            sens[f"interruption {costs[0]}, swipe {costs[1]}"] = {pol: round(float(np.mean([replay(ms, world, pol, sd, costs)[0] for sd in range(40)])), 4) for pol in sens_pols}
        for pol in POLICIES:
            runs = [replay(ms, world, pol, s) for s in range(100)]
            res[pol] = {"value_per_moment": round(float(np.mean([r[0] for r in runs])), 4), "nudges_per_month": round(float(np.mean([r[1] for r in runs])), 1),
                        "swiped_away": round(float(np.mean([r[2] for r in runs])), 1)}
        best = res["oracle (knows his response model)"]["value_per_moment"]
        base = res["never"]["value_per_moment"]
        for pol in POLICIES:
            gap = best - base
            res[pol]["share_of_the_oracle_gain_pct"] = round(100 * (res[pol]["value_per_moment"] - base) / gap, 1) if abs(gap) > 1e-9 else None
        out[kind] = {"what_a_nudge_changed": effect(ms), "replay": res, "cost_sensitivity": sens,
                     "oracle_nudges_in": [" / ".join(c) for c, (pn, pq, pd) in world.items() if pn - COST_NUDGE - COST_DISMISS * pd > pq]}
        print("N", kind, json.dumps(out[kind]["what_a_nudge_changed"])[:300], {p: res[p]["value_per_moment"] for p in POLICIES}, flush=True)
    return out


def experiment_o(nudges: list, ms_by: dict[str, list[dict]]) -> dict:
    """Back-to-back nudges of different kinds, the second within an hour of the first. 'Yes' = he did it (the goal within 30 minutes of the
    nudge); 'swiped' = he dismissed it. The quantum model of judgement predicts order effects that keep
    p(A yes, B no) + p(A no, B yes) the same whichever came first (the QQ equality)."""
    goal_at = {}
    for kind, ms in ms_by.items():
        for m in ms:
            if m["nudged"]:
                goal_at[(kind, m["t"])] = m["goal"]

    def did(kind: str, t: datetime) -> bool | None:
        near = [g for (k, tt), g in goal_at.items() if k == kind and abs(tt - t) <= timedelta(minutes=5)]
        return near[0] if near else None

    pairs = defaultdict(list)
    ns = sorted(nudges)
    for (t1, k1, d1), (t2, k2, d2) in zip(ns, ns[1:]):
        if k2 != k1 and t2 - t1 <= timedelta(hours=1):
            pairs[(k1, k2)].append(((did(k1, t1), d1), (did(k2, t2), d2)))
    out = {}
    for answer, pick in (("did it", 0), ("swiped it away", 1)):
        res = {}
        for order, ps in pairs.items():
            ok = [(a[pick], b[pick]) for a, b in ps if a[pick] is not None and b[pick] is not None]
            n = len(ok)
            if not n:
                continue
            res[" then ".join(order)] = {"pairs": n, "first_yes": round(sum(a for a, _ in ok) / n, 3), "second_yes": round(sum(b for _, b in ok) / n, 3),
                                         "one_yes_one_no": round(sum(a != b for a, b in ok) / n, 3), "_rows": ok}
        keys = list(res)
        if len(keys) == 2:
            a_rows, b_rows = res[keys[0]].pop("_rows"), res[keys[1]].pop("_rows")
            # each nudge asked first versus second
            res["same nudge, first vs second"] = {keys[0].split(" then ")[0]: [res[keys[0]]["first_yes"], res[keys[1]]["second_yes"]],
                                                   keys[1].split(" then ")[0]: [res[keys[1]]["first_yes"], res[keys[0]]["second_yes"]]}
            both = a_rows + b_rows
            res["second_more_often_yes_p_value"] = round(mcnemar([y for _, y in both], [x for x, _ in both]), 3)
            rng = np.random.default_rng(0)
            gaps = []
            for _ in range(5000):
                ra = [a_rows[i] for i in rng.integers(0, len(a_rows), len(a_rows))]
                rb = [b_rows[i] for i in rng.integers(0, len(b_rows), len(b_rows))]
                gaps.append(np.mean([x != y for x, y in ra]) - np.mean([x != y for x, y in rb]))
            res["qq_gap"] = round(float(np.mean([x != y for x, y in a_rows]) - np.mean([x != y for x, y in b_rows])), 3)
            res["qq_gap_95pct_range"] = [round(float(np.percentile(gaps, 2.5)), 3), round(float(np.percentile(gaps, 97.5)), 3)]
        for v in res.values():
            if isinstance(v, dict):
                v.pop("_rows", None)
        out[answer] = res
    out["pairs_found"] = {" then ".join(k): len(v) for k, v in pairs.items()}
    print("O", out, flush=True)
    return out


def mcnemar(a: list, b: list) -> float:
    n01 = sum(1 for x, y in zip(a, b) if x and not y)
    n10 = sum(1 for x, y in zip(a, b) if y and not x)
    n = n01 + n10
    return 1.0 if n == 0 else min(1.0, 2 * sum(math.comb(n, i) for i in range(min(n01, n10) + 1)) / 2**n)


def main() -> None:
    nudges, bat, scr = load(Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3]))
    ms_by = moments(nudges, bat, scr)
    res = {"nudges_delivered": len(nudges), "n": experiment_n(ms_by), "o": experiment_o(nudges, ms_by)}
    (HERE / "round3_nudges_results.json").write_text(json.dumps(res, indent=1), encoding="utf-8")
    print("done", flush=True)


if __name__ == "__main__":
    main()
