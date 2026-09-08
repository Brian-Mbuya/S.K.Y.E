"""The benchmark format.

One JSON file, editable by hand, versioned in git. It is deliberately plain:
the point is that a question and its expected answer survive being read six
months later, not that the format is clever.

The rule that shapes everything here is ``approved``. A question suggested by a
model is a *candidate*, not ground truth — scoring against unapproved cases
would be measuring the system against its own guesses. The runner refuses them
until a human has said yes.
"""

from __future__ import annotations

import json
from datetime import UTC, datetime
from pathlib import Path

from pydantic import BaseModel, Field


class Case(BaseModel):
    """One question and what a correct response to it looks like."""

    id: str
    question: str

    # False for questions the material genuinely cannot answer. Roughly a fifth
    # of a useful set should be these: a system that never abstains is not
    # grounded, it is just confident.
    answerable: bool = True

    # What a correct answer has to convey. Not exact wording — the judge checks
    # whether each point is made, not how.
    expected_key_points: list[str] = Field(default_factory=list)

    # Filenames, matched case-insensitively on the stored document title.
    expected_documents: list[str] = Field(default_factory=list)
    expected_pages: list[int] = Field(default_factory=list)

    # Scope hints passed to retrieval, mirroring what a user would narrow by.
    unit: str | None = None
    doc_type: str | None = None

    notes: str = ""

    # Ground truth only once a human has approved it. Suggested cases arrive
    # False and are skipped by the runner until reviewed.
    approved: bool = False
    source: str = "human"  # "human" or "suggested"

    def check(self) -> list[str]:
        """Problems that would make this case unscoreable."""
        problems: list[str] = []
        if not self.question.strip():
            problems.append("empty question")
        if self.answerable:
            if not self.expected_documents:
                problems.append("answerable case with no expected document")
            if not self.expected_key_points:
                problems.append("answerable case with no expected key points")
        else:
            if self.expected_documents or self.expected_pages:
                problems.append("unanswerable case should not expect a source")
            if self.expected_key_points:
                problems.append("unanswerable case should not expect key points")
        return problems


class Benchmark(BaseModel):
    name: str = "jarvis-school-rag"
    description: str = ""
    created_at: str = Field(default_factory=lambda: datetime.now(UTC).isoformat())
    cases: list[Case] = Field(default_factory=list)

    @property
    def approved(self) -> list[Case]:
        return [case for case in self.cases if case.approved]

    @property
    def pending(self) -> list[Case]:
        return [case for case in self.cases if not case.approved]

    def summary(self) -> str:
        answerable = sum(1 for c in self.approved if c.answerable)
        unanswerable = len(self.approved) - answerable
        return (
            f"{len(self.approved)} approved "
            f"({answerable} answerable, {unanswerable} unanswerable), "
            f"{len(self.pending)} awaiting review"
        )


def load(path: Path) -> Benchmark:
    return Benchmark.model_validate_json(path.read_text(encoding="utf-8"))


def save(benchmark: Benchmark, path: Path) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(
        json.dumps(benchmark.model_dump(), indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )


def merge_candidates(existing: Benchmark, candidates: list[Case]) -> tuple[Benchmark, int]:
    """Add suggested cases without touching anything already reviewed.

    Re-running suggestion must never overwrite an approved case or silently
    change a question a human has already judged.
    """
    known = {case.question.strip().lower() for case in existing.cases}
    added = [case for case in candidates if case.question.strip().lower() not in known]
    existing.cases.extend(added)
    return existing, len(added)
