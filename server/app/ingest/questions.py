"""Reading the questions out of a past paper is part of ingesting it.

Jarvis should not need to be asked. A paper that has finished OCR is read for
its questions, marks and sections the same way it is indexed for search:
automatically, best-effort, and recorded on the ingestion job so the phone can
say what happened. When the unit has an approved topic list the questions are
classified onto it as well; when it does not, that step waits for the list
rather than guessing one.

The past-paper rows are the source of truth — the signals, the review queue
and the planner read them. The phone's correction and attempt flows still read
the older ``questions`` table, so those rows are projected from this reading
rather than produced by a second model call.
"""

from __future__ import annotations

import logging
from dataclasses import dataclass

from sqlalchemy.ext.asyncio import AsyncSession

from app.academics import papers
from app.brain.provider import BrainProvider
from app.models import Document, IngestionJob
from app.questions.service import project_questions

logger = logging.getLogger(__name__)

# Document types that carry exam questions. Classification may relabel an
# upload as one of these after OCR, so the check happens after that stage.
PAPER_TYPES = frozenset({"past_paper", "cat"})


@dataclass(frozen=True)
class PaperReading:
    """What one ingest read, in the terms a person would ask about."""

    rows: int
    needs_review: int
    # None when the unit has no approved topic list yet.
    topics_classified: int | None
    projected: int

    def summary(self) -> str:
        parts = [f"{self.rows} question row(s)"]
        if self.needs_review:
            parts.append(f"{self.needs_review} to check")
        if self.topics_classified is None:
            parts.append("topics not classified (no approved topic list)")
        else:
            parts.append(f"{self.topics_classified} topic mapping(s)")
        return ", ".join(parts)


def is_paper(document: Document) -> bool:
    return document.doc_type in PAPER_TYPES


async def read_past_paper(
    session: AsyncSession,
    document: Document,
    *,
    brain: BrainProvider,
    job: IngestionJob | None = None,
) -> PaperReading:
    """Read one paper's questions, classify them where possible, project them."""
    rows = await papers.extract_questions(session, document.user_id, document, brain=brain)

    classified: int | None = None
    if document.course_id is not None and rows:
        try:
            classified = await papers.classify_questions(
                session, document.user_id, document.course_id, rows, brain=brain
            )
        except papers.TaxonomyNotApproved:
            classified = None

    projected = await project_questions(session, document, rows)
    if job is not None:
        job.stage = "questions"
    await session.commit()

    reading = PaperReading(
        rows=len(rows),
        needs_review=sum(1 for row in rows if row.needs_review),
        topics_classified=classified,
        projected=len(projected),
    )
    logger.info("read %s: %s", document.filename, reading.summary())
    return reading
