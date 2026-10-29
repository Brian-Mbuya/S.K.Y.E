"""Scoring the P4's reading of his days (Brief v2, milestone 2: the reflection eval, 2026-10-14).

Pure: no database, no model. A run is one digest through one model once; the runner repeats each
digest to measure consistency. What is measured, per model:

- grounding: the share of summary sentences ``vouch()`` keeps, and of the model's guesses it keeps
  (an open key this day speaks to, a value from the closed list);
- the two failures the first real run showed: a block of the clock said as a stay ("at home from
  08:00 to 12:00"), and a guess filed under another kind of day ("band:classday|…" on a Saturday);
- on the synthetic fixtures only, where the day makes the answer plain: guesses that match it, and
  restraint (no guess on a day that does not support one);
- consistency: the same digest read three times gives the same kept guesses;
- cost: seconds per digest, failures. VRAM and temperature come from the runner.
"""

from __future__ import annotations

import json
from collections import defaultdict
from dataclasses import dataclass, field
from pathlib import Path
from statistics import median, quantiles
from typing import Any

from app.learning.reflect import (
    _SENTENCE,
    Digest,
    Reflection,
    block_as_stay,
    choices,
    evidenced,
    vouch,
)

FIXTURES_PATH = Path(__file__).parent / "fixtures.jsonl"


@dataclass(frozen=True)
class Fixture:
    id: str
    digest: Digest
    # The answers the day makes plain, by open key; an empty dict on a fixture with ``restraint``
    # means no guess is supported. Real days carry no expectations.
    expect: dict[str, tuple[str, ...]] = field(default_factory=dict)
    restraint: bool = False
    real: bool = False
    note: str = ""


@dataclass(frozen=True)
class Run:
    fixture: str
    seconds: float
    raw: Reflection | None
    error: str | None = None


@dataclass
class Score:
    runs: int = 0
    failed: int = 0
    sentences: int = 0
    kept: int = 0
    empty: int = 0
    block_stay: int = 0
    guesses: int = 0
    guesses_kept: int = 0
    wrong_day: int = 0
    expected_scored: int = 0
    expected_right: int = 0
    restraint_scored: int = 0
    restrained: int = 0
    consistent: int = 0
    repeated: int = 0
    seconds: list[float] = field(default_factory=list)

    def row(self) -> dict[str, str]:
        def frac(a: int, b: int) -> str:
            return f"{a}/{b}" if b else "–"

        p95 = (
            round(quantiles(self.seconds, n=20)[-1], 1)
            if len(self.seconds) >= 2
            else (round(self.seconds[0], 1) if self.seconds else "–")
        )
        return {
            "runs": str(self.runs),
            "failed": frac(self.failed, self.runs),
            "sentences_kept": frac(self.kept, self.sentences),
            "empty_summary": frac(self.empty, self.runs - self.failed),
            "block_as_stay": frac(self.block_stay, self.runs - self.failed),
            "guesses_kept": frac(self.guesses_kept, self.guesses),
            "wrong_day": frac(self.wrong_day, self.guesses),
            "plain_answer": frac(self.expected_right, self.expected_scored),
            "restraint": frac(self.restrained, self.restraint_scored),
            "consistent": frac(self.consistent, self.repeated),
            "p50_s": str(round(median(self.seconds), 1)) if self.seconds else "–",
            "p95_s": str(p95),
        }


def day_type(d: Digest) -> str | None:
    """The kind of day its home blocks are filed under ("classday", "weekend", "free")."""
    kinds = {h.key.partition("|")[0] for h in d.home}
    return next(iter(kinds)) if len(kinds) == 1 else None


def judge(f: Fixture, r: Reflection, s: Score) -> list[tuple[str, str]]:
    """Add one run to ``s``; return the guesses Python kept, as (key, value)."""
    d = f.digest
    sentences = [x.strip() for x in _SENTENCE.findall(r.summary) if x.strip()]
    summary, kept = vouch(r, d)
    s.sentences += len(sentences)
    s.kept += len([x for x in _SENTENCE.findall(summary) if x.strip()])
    s.empty += not summary
    s.block_stay += any(block_as_stay(x, d) for x in sentences)
    kind = day_type(d)
    for p in r.proposals:
        s.guesses += 1
        key = p.key.strip()
        if key.startswith("band:") and kind and not key[5:].startswith(kind + "|"):
            s.wrong_day += 1
    s.guesses_kept += len(kept)
    pairs = [(q["key"], q["value"]) for q in kept]
    if f.restraint:
        s.restraint_scored += 1
        s.restrained += not pairs
    for key, values in f.expect.items():
        s.expected_scored += 1
        s.expected_right += any(k == key and v in values for k, v in pairs)
    return pairs


def score(fixtures: list[Fixture], runs: list[Run]) -> dict[str, Score]:
    """By source ("fixtures", "real", "all"): each run judged, consistency across repeats."""
    by_id = {f.id: f for f in fixtures}
    out = {"fixtures": Score(), "real": Score(), "all": Score()}
    kept: dict[str, list[frozenset[tuple[str, str]]]] = defaultdict(list)
    for run in runs:
        f = by_id[run.fixture]
        for name in ("real" if f.real else "fixtures", "all"):
            s = out[name]
            s.runs += 1
            if run.raw is None:
                s.failed += 1
                continue
            s.seconds.append(run.seconds)
            pairs = judge(f, run.raw, s)
            if name == "all":
                kept[f.id].append(frozenset(pairs))
    for fid, sets in kept.items():
        if len(sets) < 2:
            continue
        same = all(x == sets[0] for x in sets)
        for name in ("real" if by_id[fid].real else "fixtures", "all"):
            out[name].repeated += 1
            out[name].consistent += same
    return out


def fixture(row: dict[str, Any], real: bool = False) -> Fixture:
    return Fixture(
        id=str(row["id"]),
        digest=Digest.model_validate(row["digest"]),
        expect={k: tuple(v) for k, v in row.get("expect", {}).items()},
        restraint=bool(row.get("restraint", False)),
        real=real,
        note=str(row.get("note", "")),
    )


def load(path: Path = FIXTURES_PATH, real: bool = False) -> list[Fixture]:
    rows = [json.loads(x) for x in path.read_text(encoding="utf-8").splitlines() if x.strip()]
    return [fixture(r, real) for r in rows]


def check(fixtures: list[Fixture]) -> list[str]:
    """What would make a fixture unscoreable: an expected key it does not leave open or speak to,
    or an expected value not in the key's list."""
    problems = []
    seen = set()
    for f in fixtures:
        if f.id in seen:
            problems.append(f"{f.id}: duplicate id")
        seen.add(f.id)
        here = evidenced(f.digest)
        for key, values in f.expect.items():
            if key not in f.digest.open or key not in here:
                problems.append(f"{f.id}: {key} is not open on this day")
            bad = [v for v in values if v not in choices(key)]
            if bad:
                problems.append(f"{f.id}: {key} has unlisted values {bad}")
        if f.restraint and f.expect:
            problems.append(f"{f.id}: restraint with expectations")
    return problems
