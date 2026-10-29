# ruff: noqa: E501  (markdown tables and their headers are kept on one line each)
"""Eval set v2 (R0, 2026-10-21): the golden set, the 20 Oct speech-act lines, the pack and 154 new
synthetic lines, scored with a cost next to the plain count, per-kind precision and recall, and a
held-out split that is safe against near-duplicates.

    uv run python -m evals.messages.v2 validate              # well formed, no held-out leaks
    uv run python -m evals.messages.v2 score <readings.jsonl> --name "<reader>"   # a phone run
    uv run python -m evals.messages.v2 run [--model <litellm>] [--name ...]      # the Dell (read only)

A phone run writes one JSON line per case (id, kind, confidence, unit, date, time, venue, ms) from
DeviceBrainTest.v2Set; `score` turns it into the same table as the Dell's run. Results append to
shared/evals/messages/RESULTS.md.

The cost (lower is better) weighs what hurts him, not every miss alike:
- a junk task (a task made where none was wanted) costs 3;
- a missed class change (a move, cancel or room change read as anything else) costs 3;
- an invented date, time or room (a field the line does not hold, on a reading that acts) costs 5;
- any other wrong kind costs 1.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import re
import sys
from collections import defaultdict
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path

from evals.messages.benchmark import ACTS_AT, ANY, Case, Reading, load

ROOT = Path(__file__).resolve().parents[3]
SET = ROOT / "shared" / "evals" / "messages"
RESULTS = SET / "RESULTS.md"
CLASS_KINDS = {"move", "cancel", "venue"}
INVENTED = ("date", "time", "venue")
NEAR = 0.5

# Where a few-shot example lives: a held-out line must not be like any of them.
PROMPTS = {
    "phone reader": ROOT / "android/app/src/main/java/com/jarvis/app/ai/MessageMind.kt",
    "phone bar": ROOT / "android/app/src/main/java/com/jarvis/app/ai/BarMind.kt",
    "Dell reader": ROOT / "server/app/messages/understand.py",
}


def cases() -> list[Case]:
    """The whole v2 set. The speech-act lines and the pack were looked at while building the
    readers, so they are dev; golden and v2 keep their own splits."""
    out = load(SET / "golden.jsonl")
    for name in ("acts.jsonl", "pack.jsonl"):
        out += [_as_dev(c) for c in load(SET / name)]
    return out + load(SET / "v2.jsonl")


def _as_dev(c: Case) -> Case:
    return Case(**{**c.__dict__, "split": "dev"})


def words(text: str) -> set[str]:
    return {w for w in re.findall(r"[^\W_]+", text.lower()) if len(w) > 1}


def near(a: str, b: str) -> bool:
    """The same line in other clothes: the same words, or most of them (Jaccard >= 0.5)."""
    wa, wb = words(a), words(b)
    if not wa or not wb:
        return a.strip() == b.strip()
    return len(wa & wb) / len(wa | wb) >= NEAR


def examples() -> dict[str, list[str]]:
    """The few-shot lines each reader's prompt carries."""
    out: dict[str, list[str]] = {}
    for name, path in PROMPTS.items():
        src = path.read_text(encoding="utf-8")
        if path.suffix == ".kt":
            blocks = re.findall(r"EXAMPLES\s*=\s*listOf\((.*?)\n\s*\)", src, re.S)
            out[name] = [
                m for b in blocks for m in re.findall(r'"((?:[^"\\]|\\.)*)"\s+to\s+"\w+"', b)
            ]
        else:
            out[name] = re.findall(r'^"(.*)" -> \w+(?:""")?$', src, re.M)
    return out


def leaks(all_cases: list[Case]) -> list[str]:
    """Held-out lines like a dev line or a prompt example: they would be scored as unseen while
    the reader has, in effect, seen them."""
    dev = [c for c in all_cases if c.split == "dev"]
    shots = examples()
    out = []
    for c in all_cases:
        if c.split != "heldout":
            continue
        for d in dev:
            if near(c.text, d.text):
                out.append(f"{c.id} is like dev {d.id}: {c.text[:40]!r} ~ {d.text[:40]!r}")
        for where, lines in shots.items():
            for e in lines:
                if near(c.text, e):
                    out.append(f"{c.id} is like a {where} example: {c.text[:40]!r} ~ {e[:40]!r}")
    return out


def problems(all_cases: list[Case]) -> list[str]:
    out = []
    ids = [c.id for c in all_cases]
    if len(set(ids)) != len(ids):
        out.append("duplicate ids")
    held = sum(c.split == "heldout" for c in all_cases)
    if not 0.4 <= held / max(1, len(all_cases)) <= 0.65:
        out.append(f"{held} held out of {len(all_cases)}: roughly half")
    for c in all_cases:
        if c.split not in ("dev", "heldout"):
            out.append(f"{c.id}: split {c.split!r}")
        if not c.kinds:
            out.append(f"{c.id}: no acceptable kind")
    return out + leaks(all_cases)


@dataclass
class Tally:
    n: int = 0
    right: int = 0
    abstained: int = 0
    wrong_confident: int = 0
    junk_tasks: int = 0
    missed_changes: int = 0
    invented: int = 0
    other_misses: int = 0
    fields_right: int = 0
    fields_scored: int = 0
    seconds: list[float] = field(default_factory=list)
    misses: list[str] = field(default_factory=list)
    predicted: dict[str, int] = field(default_factory=lambda: defaultdict(int))
    predicted_right: dict[str, int] = field(default_factory=lambda: defaultdict(int))
    primary: dict[str, int] = field(default_factory=lambda: defaultdict(int))
    primary_right: dict[str, int] = field(default_factory=lambda: defaultdict(int))

    @property
    def cost(self) -> int:
        return 3 * self.junk_tasks + 3 * self.missed_changes + 5 * self.invented + self.other_misses


def _norm(f: str, v: str | None) -> str | None:
    if v is None:
        return None
    v = v.strip()
    if f in ("unit", "venue"):
        return "".join(v.upper().split())
    return v[:5] if f == "time" else v[:10]


def tally(c: Case, r: Reading, t: Tally) -> None:
    t.n += 1
    t.seconds.append(r.seconds)
    acts = r.kind is not None and r.confidence >= ACTS_AT
    if not acts:
        t.abstained += 1
    ok = (r.kind in c.kinds) or (not acts and c.abstain_ok)
    first = c.kinds[0]
    t.primary[first] += 1
    if ok:
        t.right += 1
        t.primary_right[first] += 1
    if acts and r.kind:
        t.predicted[r.kind] += 1
        if r.kind in c.kinds:
            t.predicted_right[r.kind] += 1
    if not ok:
        t.misses.append(
            f"{c.id} [{c.split}] {c.text[:50]!r}: {r.kind} ({r.confidence:.2f}) want {list(c.kinds)}"
        )
        if acts and r.kind not in (None, "fyi"):
            t.wrong_confident += 1
        if acts and r.kind == "task":
            t.junk_tasks += 1
        elif first in CLASS_KINDS:
            t.missed_changes += 1
        else:
            t.other_misses += 1
    for f in ("unit", *INVENTED):
        want = c.expect.get(f)
        if want == ANY:
            continue
        got = getattr(r, f)
        t.fields_scored += 1
        if _norm(f, got) == _norm(f, want):
            t.fields_right += 1
        elif f in INVENTED and want is None and got is not None and acts:
            t.invented += 1


def table(name: str, all_cases: list[Case], readings: dict[str, Reading], note: str = "") -> str:
    by = {"all": Tally(), "dev": Tally(), "heldout": Tally()}
    for c in all_cases:
        r = readings.get(c.id, Reading(kind=None))
        tally(c, r, by["all"])
        tally(c, r, by[c.split])

    def p50(t: Tally) -> str:
        lat = sorted(t.seconds)
        return f"{lat[len(lat) // 2]:.1f} s" if lat else "—"

    h, a = by["heldout"], by["all"]
    lines = [
        f"## {name} — {datetime.now().strftime('%Y-%m-%d %H:%M')}",
        "",
        note,
        "",
        "| | kind right | cost (lower is better) | junk tasks ×3 | missed class changes ×3 | invented date/time/room ×5 | other misses ×1 | wrong & confident | abstained | fields | p50 |",
        "|---|---|---|---|---|---|---|---|---|---|---|",
    ]
    for label, t in (("held out", h), ("all", a)):
        lines.append(
            f"| {label} | {t.right}/{t.n} | **{t.cost}** | {t.junk_tasks} | {t.missed_changes} | {t.invented} | {t.other_misses} "
            f"| {t.wrong_confident} | {t.abstained} | {t.fields_right}/{t.fields_scored} | {p50(t)} |"
        )
    lines += [
        "",
        "Per kind, over all lines (precision: of the readings of this kind that acted, how many were right; recall: of the lines whose first kind is this, how many were read acceptably):",
        "",
        "| kind | precision | recall |",
        "|---|---|---|",
    ]
    for k in sorted(set(a.predicted) | set(a.primary)):
        prec = f"{a.predicted_right[k]}/{a.predicted[k]}" if a.predicted[k] else "—"
        rec = f"{a.primary_right[k]}/{a.primary[k]}" if a.primary[k] else "—"
        lines.append(f"| {k} | {prec} | {rec} |")
    lines += [
        "",
        "<details><summary>Misses</summary>",
        "",
        *[f"- {m}" for m in a.misses],
        "",
        "</details>",
        "",
    ]
    return "\n".join(lines)


def readings_from(path: Path) -> dict[str, Reading]:
    out = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        o = json.loads(line)
        out[o["id"]] = Reading(
            kind=o.get("kind"),
            confidence=float(o.get("confidence") or 0.0),
            unit=o.get("unit"),
            date=o.get("date"),
            time=o.get("time"),
            venue=o.get("venue"),
            seconds=float(o.get("ms", 0)) / 1000,
        )
    return out


async def _dell(model: str | None, role: str) -> dict[str, Reading]:
    from app.brain.model_config import ModelSpec, load_models, resolve
    from app.brain.provider import BrainProvider
    from app.config import get_settings
    from app.db import SessionLocal
    from evals.messages.benchmark import timetable
    from evals.messages.runner import read

    settings = get_settings()
    async with SessionLocal() as session:
        models = await load_models(session, settings)
    spec = resolve(models, role)
    if model:
        models = {**models, role: ModelSpec(model, dict(spec.params))}
    brain = BrainProvider(models=models, api_key=settings.gemini_api_key)
    slots = timetable()
    out = {}
    for i, c in enumerate(cases(), start=1):
        out[c.id] = await read(brain, c, slots, role=role)
        if i % 25 == 0:
            print(f"  {i} read", flush=True)
    return out


def main() -> int:
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("validate")
    s = sub.add_parser("score")
    s.add_argument("readings", type=Path)
    s.add_argument("--name", required=True)
    s.add_argument("--note", default="")
    r = sub.add_parser("run")
    r.add_argument("--model")
    r.add_argument("--role", default="extraction")
    r.add_argument("--name", default="Dell")
    r.add_argument("--note", default="")
    args = ap.parse_args()
    all_cases = cases()
    if args.cmd == "validate":
        found = problems(all_cases)
        for p in found:
            print("  !", p)
        held = sum(c.split == "heldout" for c in all_cases)
        print(f"{len(all_cases)} lines, {held} held out, {len(found)} problems")
        return 1 if found else 0
    readings = (
        readings_from(args.readings)
        if args.cmd == "score"
        else asyncio.run(_dell(args.model, args.role))
    )
    text = table(args.name, all_cases, readings, args.note)
    with RESULTS.open("a", encoding="utf-8", newline="\n") as f:
        f.write("\n" + text)
    print(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
