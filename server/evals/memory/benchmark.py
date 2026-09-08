"""JarvisMemEval: the case format, and the freeze that keeps it honest.

This benchmark exists to answer one question — *did the new memory architecture
make Jarvis better?* — and it can only answer it if the questions were written
before the architecture was. A suite authored alongside a new schema measures
how well that schema does the things its author was already thinking about. It
congratulates the design.

So the cases are **frozen**: ``MANIFEST.json`` records a SHA-256 over the case
file and the baseline the current system scores against it. A test compares the
hash on every run, so editing a case is impossible to do quietly — it fails CI
and shows up in a diff as a deliberate re-freeze with a new baseline.

A case is a small world: some turns that happened on given days, some facts that
were true from given days, and a question asked on a later one. That shape is
what makes the nasty cases expressible —

    day 1   "I go to the gym Monday mornings."
    day 8   "I stopped doing morning gym."
    day 20  "What was my routine two weeks ago?"

— where the right answer is the historical truth, not the newest row.
"""

from __future__ import annotations

import hashlib
import json
from pathlib import Path
from typing import Any

from pydantic import BaseModel, Field

CASES_PATH = Path(__file__).parent / "cases.json"
MANIFEST_PATH = Path(__file__).parent / "MANIFEST.json"

# The categories the suite must cover. A frozen set: dropping one silently would
# narrow the benchmark to whatever the implementation happens to be good at.
CATEGORIES = (
    "durable_fact",
    "changing_fact",
    "contradiction",
    "supersession",
    "temporal",
    "relative_time",
    "entity_association",
    "multi_hop",
    "source_attribution",
    "correction",
    "expired_fact",
    "unsupported",
    "abstention",
    "stated_vs_extracted",
)


class Turn(BaseModel):
    """Something said, on a given day of the scenario."""

    day: int
    role: str = "user"
    text: str


class Fact(BaseModel):
    """A durable memory as the system would hold it.

    ``superseded_on`` is the day it stopped being true. A superseded fact is not
    deleted — it is exactly what a question about the past should still reach.
    """

    key: str
    content: str
    from_day: int
    superseded_on: int | None = None
    # Which turn produced it, and whether the user said it or a model inferred it.
    source_day: int | None = None
    relation: str = "stated"
    importance: int = 5


class Expectation(BaseModel):
    """What a correct system must and must not surface for this question."""

    # Fact keys that must come back. For a historical question this includes
    # superseded facts, which is the whole point of asking it.
    must_recall: list[str] = Field(default_factory=list)
    # Fact keys that must NOT be presented as currently true. A superseded fact
    # returned as current is a false memory, not a retrieval near-miss.
    must_not_assert_current: list[str] = Field(default_factory=list)
    # Days whose conversation turns must be reachable for the answer.
    must_reach_days: list[int] = Field(default_factory=list)
    # The fact key whose provenance must resolve, for source-attribution cases.
    must_trace: str | None = None
    # True when the honest answer is "I don't know" — nothing supports it.
    abstain: bool = False


class Case(BaseModel):
    id: str
    category: str
    question: str
    ask_on_day: int
    timeline: list[Turn] = Field(default_factory=list)
    facts: list[Fact] = Field(default_factory=list)
    expect: Expectation = Field(default_factory=Expectation)
    notes: str = ""
    # Ground truth only once a human has said yes, exactly as the RAG suite does.
    approved: bool = False

    def check(self) -> list[str]:
        """Problems that would make this case unscoreable."""
        problems: list[str] = []
        if self.category not in CATEGORIES:
            problems.append(f"{self.id}: unknown category {self.category!r}")
        keys = {f.key for f in self.facts}
        for key in [*self.expect.must_recall, *self.expect.must_not_assert_current]:
            if key not in keys:
                problems.append(f"{self.id}: expectation names unknown fact {key!r}")
        if self.expect.must_trace and self.expect.must_trace not in keys:
            problems.append(f"{self.id}: must_trace names unknown fact {self.expect.must_trace!r}")
        days = {t.day for t in self.timeline}
        for day in self.expect.must_reach_days:
            if day not in days:
                problems.append(f"{self.id}: must_reach_days names empty day {day}")
        if self.expect.abstain and (self.expect.must_recall or self.expect.must_reach_days):
            problems.append(f"{self.id}: an abstention case cannot also require recall")
        if not self.expect.abstain and not (
            self.expect.must_recall or self.expect.must_reach_days or self.expect.must_trace
        ):
            problems.append(f"{self.id}: nothing is expected, so nothing is measured")
        return problems


class Suite(BaseModel):
    version: str = "1.0"
    built_against: str = ""
    cases: list[Case] = Field(default_factory=list)

    @property
    def approved(self) -> list[Case]:
        return [c for c in self.cases if c.approved]

    @property
    def pending(self) -> list[Case]:
        return [c for c in self.cases if not c.approved]

    def check(self) -> list[str]:
        problems = [p for case in self.cases for p in case.check()]
        seen: set[str] = set()
        for case in self.cases:
            if case.id in seen:
                problems.append(f"duplicate case id {case.id!r}")
            seen.add(case.id)
        covered = {c.category for c in self.approved}
        for category in CATEGORIES:
            if category not in covered:
                problems.append(f"no approved case covers {category!r}")
        return problems


def fingerprint(raw: bytes) -> str:
    """SHA-256 of the case file exactly as it sits on disk."""
    return hashlib.sha256(raw).hexdigest()


def load(path: Path = CASES_PATH) -> Suite:
    return Suite.model_validate_json(path.read_text(encoding="utf-8"))


def load_manifest(path: Path = MANIFEST_PATH) -> dict[str, Any]:
    return json.loads(path.read_text(encoding="utf-8"))


def current_fingerprint(path: Path = CASES_PATH) -> str:
    return fingerprint(path.read_bytes())


def is_frozen(
    cases_path: Path = CASES_PATH, manifest_path: Path = MANIFEST_PATH
) -> tuple[bool, str]:
    """Whether the cases still match the manifest they were frozen at."""
    manifest = load_manifest(manifest_path)
    recorded = str(manifest.get("cases_sha256", ""))
    actual = current_fingerprint(cases_path)
    if recorded == actual:
        return True, actual
    return False, actual
