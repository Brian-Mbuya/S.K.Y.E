"""The shared golden set (`shared/evals/messages/golden.jsonl`) and its scoring.

One file, three runners (this one, the phone's rules floor, the phone's model on the device),
the same metrics in each — see `shared/evals/messages/README.md`. Pure: no database, no model.
"""

from __future__ import annotations

import json
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[3]
GOLDEN_PATH = ROOT / "shared" / "evals" / "messages" / "golden.jsonl"
TIMETABLE_PATH = ROOT / "shared" / "evals" / "messages" / "timetable.json"
MANIFEST_PATH = Path(__file__).parent / "MANIFEST.json"

FIELDS = ("unit", "date", "time", "venue")
ANY = "*"
# applyModel acts on nothing below this confidence (MessageIntake.applyModel).
ACTS_AT = 0.4


@dataclass(frozen=True)
class Case:
    id: str
    split: str
    chat: str
    group: bool
    sender: str | None
    text: str
    now: str
    kinds: tuple[str, ...]
    expect: dict[str, Any]
    abstain_ok: bool
    before: str | None = None


@dataclass(frozen=True)
class Reading:
    """What a brain made of one line; ``None`` kind is no reading at all."""

    kind: str | None
    confidence: float = 0.0
    unit: str | None = None
    date: str | None = None
    time: str | None = None
    venue: str | None = None
    seconds: float = 0.0


@dataclass
class Score:
    n: int = 0
    kind_right: int = 0
    fields_right: int = 0
    fields_scored: int = 0
    abstained: int = 0
    wrong_confident: int = 0
    seconds: list[float] = field(default_factory=list)
    misses: list[str] = field(default_factory=list)

    def row(self) -> dict[str, Any]:
        lat = sorted(self.seconds)

        def pct(p: float) -> float:
            return lat[min(len(lat) - 1, int(p * len(lat)))] if lat else 0.0

        return {
            "n": self.n,
            "kind": _ratio(self.kind_right, self.n),
            "fields": _ratio(self.fields_right, self.fields_scored),
            "abstain": _ratio(self.abstained, self.n),
            "wrong_confident": _ratio(self.wrong_confident, self.n),
            "p50_s": round(pct(0.5), 2),
            "p95_s": round(pct(0.95), 2),
        }


def _ratio(a: int, b: int) -> str:
    return f"{a}/{b}" if b else "—"


def load(path: Path = GOLDEN_PATH) -> list[Case]:
    cases = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        o = json.loads(line)
        cases.append(
            Case(
                id=o["id"],
                split=o["split"],
                chat=o["chat"],
                group=o["group"],
                sender=o.get("sender"),
                text=o["text"],
                now=o["now"],
                kinds=tuple(o["expect"]["kind"]),
                expect={f: o["expect"].get(f) for f in FIELDS},
                abstain_ok=bool(o.get("abstain_ok")),
                before=o.get("before"),
            )
        )
    return cases


def timetable(path: Path = TIMETABLE_PATH) -> list[dict[str, Any]]:
    slots: list[dict[str, Any]] = json.loads(path.read_text(encoding="utf-8"))["slots"]
    return slots


def check(cases: list[Case]) -> list[str]:
    """Problems that make the set unscoreable or break its own rules."""
    problems = []
    ids = [c.id for c in cases]
    if len(set(ids)) != len(ids):
        problems.append("duplicate ids")
    if len(cases) < 60:
        problems.append(f"only {len(cases)} cases (want 60+)")
    held = sum(c.split == "heldout" for c in cases)
    if not 0.4 <= held / max(1, len(cases)) <= 0.65:
        problems.append(f"{held} held out of {len(cases)}: roughly half")
    for c in cases:
        if c.split not in ("dev", "heldout"):
            problems.append(f"{c.id}: split {c.split!r}")
        if not c.kinds:
            problems.append(f"{c.id}: no acceptable kind")
    return problems


def _norm(field_name: str, value: str | None) -> str | None:
    if value is None:
        return None
    v = value.strip()
    if field_name in ("unit", "venue"):
        return "".join(v.upper().split())
    return v[:5] if field_name == "time" else v[:10]


def score_one(case: Case, r: Reading, s: Score) -> None:
    s.n += 1
    s.seconds.append(r.seconds)
    abstained = r.kind is None or r.confidence < ACTS_AT
    if abstained:
        s.abstained += 1
    kind_ok = (r.kind in case.kinds) or (abstained and case.abstain_ok)
    if kind_ok:
        s.kind_right += 1
    else:
        got = f"{r.kind} ({r.confidence:.2f})"
        want = list(case.kinds)
        s.misses.append(f"{case.id} [{case.split}] {case.text[:48]!r}: {got} want {want}")
    if not kind_ok and r.kind not in (None, "fyi") and r.confidence >= ACTS_AT:
        s.wrong_confident += 1
    for f in FIELDS:
        want = case.expect.get(f)
        if want == ANY:
            continue
        s.fields_scored += 1
        if _norm(f, getattr(r, f)) == _norm(f, want):
            s.fields_right += 1


def score(cases: list[Case], readings: dict[str, Reading]) -> dict[str, Score]:
    """Scores by split ("dev", "heldout") and over all ("all")."""
    out = {"all": Score(), "dev": Score(), "heldout": Score()}
    for c in cases:
        r = readings.get(c.id, Reading(kind=None))
        score_one(c, r, out["all"])
        score_one(c, r, out[c.split])
    return out
