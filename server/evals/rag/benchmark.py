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


class AcceptedSource(BaseModel):
    """One place the answer genuinely is: a document *and* the page in it."""

    document: str
    page: int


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

    # Where the answer actually is, as (document, page) pairs.
    #
    # Some facts are genuinely in several places: five sittings of the same
    # COSC 434 paper ask the same question, and citing any of them is correct.
    # Scoring those against a single expected document marked right answers
    # wrong. But documents × pages as independent lists is worse than useless
    # — it accepts combinations nobody verified, like the right paper at the
    # wrong page. So the pairing is explicit, and each pair is one place a
    # human confirmed the answer to be.
    #
    # Set this and it is authoritative. Left empty, the older
    # expected_documents/expected_pages fields still apply, so cases written
    # before this existed keep working.
    accepted_sources: list[AcceptedSource] = Field(default_factory=list)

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
            if not self.expected_documents and not self.accepted_sources:
                problems.append("answerable case with no expected document")
            if not self.expected_key_points:
                problems.append("answerable case with no expected key points")
        else:
            if self.expected_documents or self.expected_pages or self.accepted_sources:
                problems.append("unanswerable case should not expect a source")
            if self.expected_key_points:
                problems.append("unanswerable case should not expect key points")
        return problems

    def sources(self) -> list[AcceptedSource]:
        """Every (document, page) this case accepts.

        Falls back to the cross-product of the older two fields, which is
        exactly why the paired form exists: the cross-product is only correct
        when there is one page, and silently wrong otherwise.
        """
        if self.accepted_sources:
            return list(self.accepted_sources)
        if not self.expected_pages:
            return [AcceptedSource(document=d, page=0) for d in self.expected_documents]
        return [
            AcceptedSource(document=document, page=page)
            for document in self.expected_documents
            for page in self.expected_pages
        ]

    def accepts(self, title: str, page: int | None) -> bool:
        """Whether citing this document and page is evidentially supported."""
        lowered = title.lower()
        for source in self.sources():
            if source.document.strip().lower() not in lowered:
                continue
            # page 0 means the case never pinned a page down.
            if source.page == 0 or page is None or page == source.page:
                return True
        return False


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
