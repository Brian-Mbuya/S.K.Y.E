"""The gold set and the scoring rules for question extraction (M6).

`scripts/validate_phase6.py` checks counts — seven questions, twenty-eight
subparts, every question totals twenty — against the synthetic pack's answer
key. That says whether extraction is roughly right. It cannot say that a prompt
change moved recall from 0.93 to 0.86, and the M6 write-up needs exactly that
number: precision, recall and F1 against papers a human labelled.

Four numbers, reported separately, because they fail for different reasons:

- **segmentation** — were the right question/subpart rows found? Precision
  falls when the model invents subparts; recall falls when it merges them.
- **marks** — over the rows it found, did it read the printed marks? A missing
  mark is wrong, never treated as zero (the same rule the signals use).
- **page** — over the rows it found, is the page right? Citations depend on it.
- **topic** — over the rows it found that the labeller assigned topics to, did
  classification agree? Primary topic exactly; the full set as F1.

Everything here is pure: no database, no model. The runner feeds it rows.

``gold.json`` is edited by hand and frozen by ``MANIFEST.json`` exactly like
JarvisMemEval. A paper counts only when ``approved`` — a draft written by
``suggest`` from the system's own output is a candidate, and scoring against it
would measure the system against itself.
"""

from __future__ import annotations

import hashlib
import json
import re
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from pydantic import BaseModel, Field

GOLD_PATH = Path(__file__).parent / "gold.json"
MANIFEST_PATH = Path(__file__).parent / "MANIFEST.json"

# Papers print question numbers as words as often as digits. Both are the same
# key, so "Question One (a)" and "1a" match.
_WORDS = {
    word: str(index)
    for index, word in enumerate(
        (
            "zero one two three four five six seven eight nine ten eleven twelve "
            "thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty"
        ).split()
    )
}
_NUMBER_PREFIX = re.compile(r"^(question|qn|q)\s*\.?\s*", re.IGNORECASE)
_SUBPART_JUNK = re.compile(r"[().\s]")

Key = tuple[str, str | None]


def normalise_number(raw: str) -> str:
    """``"Question One"``, ``"Q1"``, ``"1."`` and ``"one"`` all become ``"1"``."""
    text = _NUMBER_PREFIX.sub("", raw.strip().lower()).rstrip(".:)").strip()
    return _WORDS.get(text, text)


def normalise_subpart(raw: str | None) -> str | None:
    """``"(a)"``, ``"a."``, ``"A"`` and ``"a"`` are one subpart; blank is none."""
    if raw is None:
        return None
    text = _SUBPART_JUNK.sub("", raw).lower()
    return text or None


def key_of(number: str, subpart: str | None) -> Key:
    return normalise_number(number), normalise_subpart(subpart)


class GoldQuestion(BaseModel):
    """One row as a human read it off the paper."""

    number: str = Field(min_length=1, description='As printed: "One", "3".')
    subpart: str | None = None
    marks: int | None = Field(default=None, ge=0)
    page: int | None = Field(default=None, ge=1)
    # Canonical topic ids from the unit's approved taxonomy. The first is the
    # primary topic; the rest are secondary. Empty when the labeller did not
    # assign topics, which measures nothing rather than scoring as wrong.
    topics: list[str] = Field(default_factory=list)

    @property
    def key(self) -> Key:
        return key_of(self.number, self.subpart)


class GoldPaper(BaseModel):
    """One labelled paper. ``filename`` is how the runner finds its document."""

    id: str = Field(min_length=1)
    filename: str = Field(min_length=1)
    unit: str = ""
    notes: str = ""
    approved: bool = False
    source: str = "hand"  # or "suggested": drafted from the system's own output
    questions: list[GoldQuestion] = Field(default_factory=list)

    def check(self) -> list[str]:
        problems: list[str] = []
        if self.approved and not self.questions:
            problems.append(f"{self.id}: approved but has no questions")
        seen: set[Key] = set()
        for question in self.questions:
            if question.key in seen:
                number, subpart = question.key
                problems.append(f"{self.id}: duplicate row {number}{subpart or ''}")
            seen.add(question.key)
        return problems


class Suite(BaseModel):
    version: str = "1.0"
    built_against: str = ""
    papers: list[GoldPaper] = Field(default_factory=list)

    @property
    def approved(self) -> list[GoldPaper]:
        return [p for p in self.papers if p.approved]

    @property
    def pending(self) -> list[GoldPaper]:
        return [p for p in self.papers if not p.approved]

    def check(self) -> list[str]:
        problems = [p for paper in self.papers for p in paper.check()]
        seen: set[str] = set()
        for paper in self.papers:
            if paper.id in seen:
                problems.append(f"duplicate paper id {paper.id!r}")
            seen.add(paper.id)
        return problems


class ExtractedRow(BaseModel):
    """One row as the system produced it, reduced to what is scored."""

    number: str
    subpart: str | None = None
    marks: int | None = None
    page: int | None = None
    # Topic ids the system mapped, most confident first.
    topics: list[str] = Field(default_factory=list)

    @property
    def key(self) -> Key:
        return key_of(self.number, self.subpart)


# --- scoring -------------------------------------------------------------------


@dataclass
class Tally:
    """Numerator and denominator, kept apart so papers can be pooled."""

    hit: int = 0
    total: int = 0

    def add(self, ok: bool) -> None:
        self.hit += int(ok)
        self.total += 1

    def __iadd__(self, other: Tally) -> Tally:
        self.hit += other.hit
        self.total += other.total
        return self

    @property
    def rate(self) -> float | None:
        return None if self.total == 0 else self.hit / self.total


@dataclass
class PaperScore:
    paper_id: str
    true_positive: int = 0
    false_positive: int = 0
    false_negative: int = 0
    marks: Tally = field(default_factory=Tally)
    marks_missing: int = 0
    page: Tally = field(default_factory=Tally)
    primary_topic: Tally = field(default_factory=Tally)
    # Set overlap for topics, pooled across rows: each gold topic is a
    # recall opportunity, each predicted topic a precision opportunity.
    topic_hit: int = 0
    topic_predicted: int = 0
    topic_expected: int = 0
    # What was missed and what was invented, for the report.
    missed: list[str] = field(default_factory=list)
    invented: list[str] = field(default_factory=list)

    @property
    def precision(self) -> float | None:
        found = self.true_positive + self.false_positive
        return None if found == 0 else self.true_positive / found

    @property
    def recall(self) -> float | None:
        expected = self.true_positive + self.false_negative
        return None if expected == 0 else self.true_positive / expected

    @property
    def f1(self) -> float | None:
        return _f1(self.precision, self.recall)


def _f1(precision: float | None, recall: float | None) -> float | None:
    if precision is None or recall is None:
        return None
    if precision + recall == 0:
        return 0.0
    return 2 * precision * recall / (precision + recall)


def _label(key: Key) -> str:
    number, subpart = key
    return f"{number}{subpart or ''}"


def score_paper(paper: GoldPaper, rows: list[ExtractedRow]) -> PaperScore:
    """Match extracted rows to gold rows by (number, subpart) and tally."""
    gold = {q.key: q for q in paper.questions}
    got: dict[Key, ExtractedRow] = {}
    result = PaperScore(paper_id=paper.id)
    for row in rows:
        if row.key in got:
            # A second row with the same key is an invented duplicate.
            result.false_positive += 1
            result.invented.append(_label(row.key))
            continue
        got[row.key] = row

    for key, expected in gold.items():
        found = got.get(key)
        if found is None:
            result.false_negative += 1
            result.missed.append(_label(key))
            continue
        result.true_positive += 1

        if expected.marks is not None:
            if found.marks is None:
                result.marks_missing += 1
            result.marks.add(found.marks == expected.marks)
        if expected.page is not None:
            result.page.add(found.page == expected.page)
        if expected.topics:
            primary = found.topics[0] if found.topics else None
            result.primary_topic.add(primary == expected.topics[0])
            wanted = set(expected.topics)
            predicted = set(found.topics)
            result.topic_hit += len(wanted & predicted)
            result.topic_expected += len(wanted)
            result.topic_predicted += len(predicted)

    for key in got:
        if key not in gold:
            result.false_positive += 1
            result.invented.append(_label(key))
    return result


@dataclass
class Report:
    scores: list[PaperScore] = field(default_factory=list)

    def metrics(self) -> dict[str, float | None]:
        """Pooled over every approved paper. ``None`` means nothing measured it."""
        tp = sum(s.true_positive for s in self.scores)
        fp = sum(s.false_positive for s in self.scores)
        fn = sum(s.false_negative for s in self.scores)
        precision = None if tp + fp == 0 else tp / (tp + fp)
        recall = None if tp + fn == 0 else tp / (tp + fn)

        marks, page, primary = Tally(), Tally(), Tally()
        for score in self.scores:
            marks += score.marks
            page += score.page
            primary += score.primary_topic
        topic_hit = sum(s.topic_hit for s in self.scores)
        topic_predicted = sum(s.topic_predicted for s in self.scores)
        topic_expected = sum(s.topic_expected for s in self.scores)
        topic_precision = None if topic_predicted == 0 else topic_hit / topic_predicted
        topic_recall = None if topic_expected == 0 else topic_hit / topic_expected

        return {
            "segmentation_precision": precision,
            "segmentation_recall": recall,
            "segmentation_f1": _f1(precision, recall),
            "marks_accuracy": marks.rate,
            "marks_missing_rate": None
            if marks.total == 0
            else (sum(s.marks_missing for s in self.scores) / marks.total),
            "page_accuracy": page.rate,
            "primary_topic_accuracy": primary.rate,
            "topic_f1": _f1(topic_precision, topic_recall),
        }

    def by_paper(self) -> dict[str, dict[str, Any]]:
        return {
            s.paper_id: {
                "precision": s.precision,
                "recall": s.recall,
                "f1": s.f1,
                "missed": s.missed,
                "invented": s.invented,
            }
            for s in self.scores
        }


# --- the freeze ------------------------------------------------------------------

# The one metric measured as harm: a printed mark the system left blank. It may
# only fall. Everything else may only rise.
MUST_NOT_RISE = frozenset({"marks_missing_rate"})


def fingerprint(raw: bytes) -> str:
    return hashlib.sha256(raw).hexdigest()


def load(path: Path = GOLD_PATH) -> Suite:
    return Suite.model_validate_json(path.read_text(encoding="utf-8"))


def load_manifest(path: Path = MANIFEST_PATH) -> dict[str, Any]:
    return json.loads(path.read_text(encoding="utf-8"))


def current_fingerprint(path: Path = GOLD_PATH) -> str:
    return fingerprint(path.read_bytes())


def is_frozen(gold_path: Path = GOLD_PATH, manifest_path: Path = MANIFEST_PATH) -> tuple[bool, str]:
    """Whether the gold set still matches the manifest it was frozen at."""
    recorded = str(load_manifest(manifest_path).get("gold_sha256", ""))
    actual = current_fingerprint(gold_path)
    return recorded == actual, actual
