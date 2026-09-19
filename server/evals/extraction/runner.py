"""Scoring the live extraction pipeline against the gold set.

Reads what the system stored for each labelled paper — ``past_paper_questions``
and their ``question_topics`` — reduces every row to what is scored, and hands
the rows to ``benchmark.score_paper``. By default it scores what is already in
the database, so a run costs nothing and says how the *stored* extraction
compares with the labels. ``extract=True`` re-runs extraction (and, where the
unit has an approved taxonomy, classification) first; that is the run to do
after a prompt or model change.

``suggest`` is the labelling aid: it writes the system's current rows as a
draft paper with ``approved: false``. A human corrects it. The runner never
scores a draft, for the same reason the RAG benchmark never scores a candidate
its own model wrote.
"""

from __future__ import annotations

from dataclasses import dataclass, field

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.papers import (
    TaxonomyNotApproved,
    classify_questions,
    extract_questions,
)
from app.brain.provider import BrainProvider
from app.models import Course, Document, PastPaperQuestion, QuestionTopic
from evals.extraction.benchmark import (
    ExtractedRow,
    GoldPaper,
    GoldQuestion,
    PaperScore,
    Report,
    Suite,
    score_paper,
)


@dataclass
class RunLog:
    """What the run could and could not do, beside the scores."""

    report: Report = field(default_factory=Report)
    skipped: dict[str, str] = field(default_factory=dict)
    notes: list[str] = field(default_factory=list)


async def find_document(session: AsyncSession, user_id: str, filename: str) -> Document | None:
    """The live document with this filename. Deleted rows never count."""
    return (
        await session.scalars(
            select(Document)
            .where(
                Document.user_id == user_id,
                Document.filename == filename,
                Document.deleted_at.is_(None),
            )
            .order_by(Document.created_at.desc())
        )
    ).first()


async def stored_rows(session: AsyncSession, document: Document) -> list[ExtractedRow]:
    """The system's rows for one paper, topics most confident first."""
    questions = list(
        (
            await session.scalars(
                select(PastPaperQuestion)
                .where(
                    PastPaperQuestion.document_id == document.id,
                    PastPaperQuestion.deleted_at.is_(None),
                )
                .order_by(PastPaperQuestion.page_no, PastPaperQuestion.question_number)
            )
        ).all()
    )
    if not questions:
        return []
    mappings = (
        await session.scalars(
            select(QuestionTopic)
            .where(
                QuestionTopic.question_id.in_([q.id for q in questions]),
                QuestionTopic.deleted_at.is_(None),
            )
            .order_by(QuestionTopic.confidence.desc())
        )
    ).all()
    topics: dict[str, list[str]] = {}
    for mapping in mappings:
        topics.setdefault(mapping.question_id, []).append(mapping.topic_id)
    return [
        ExtractedRow(
            number=q.question_number,
            subpart=q.subpart,
            marks=q.marks,
            page=q.page_no,
            topics=topics.get(q.id, []),
        )
        for q in questions
    ]


async def extract_paper(
    session: AsyncSession,
    user_id: str,
    document: Document,
    brain: BrainProvider,
    *,
    read_print: bool = True,
) -> list[str]:
    """Run the live pipeline on one paper. Returns what it could not do.

    This is the only caller of ``papers.extract_questions`` outside the Phase 6
    fixture script: nothing in production runs the past-paper pipeline yet, so
    a real paper's rows have to be produced here before they can be scored.
    ``read_print=False`` measures the model on its own.
    """
    notes: list[str] = []
    questions = await extract_questions(
        session, user_id, document, brain=brain, read_print=read_print
    )
    if document.course_id is None:
        notes.append(f"{document.filename}: no unit, so topics were not classified")
        return notes
    try:
        await classify_questions(session, user_id, document.course_id, questions, brain=brain)
    except TaxonomyNotApproved:
        notes.append(f"{document.filename}: unit has no approved taxonomy; topics not scored")
    return notes


async def run(
    session: AsyncSession,
    suite: Suite,
    *,
    user_id: str,
    brain: BrainProvider | None = None,
    extract: bool = False,
    read_print: bool = True,
) -> RunLog:
    """Score every approved paper the database has a document for."""
    log = RunLog()
    for paper in suite.approved:
        document = await find_document(session, user_id, paper.filename)
        if document is None:
            log.skipped[paper.id] = f"no document named {paper.filename!r}"
            continue
        if extract:
            if brain is None:
                raise ValueError("extract=True needs a brain")
            log.notes.extend(
                await extract_paper(session, user_id, document, brain, read_print=read_print)
            )
            await session.commit()
        rows = await stored_rows(session, document)
        if not rows:
            log.skipped[paper.id] = "no extracted rows stored (run with --extract)"
            continue
        log.report.scores.append(score_paper(paper, rows))
    return log


async def suggest(
    session: AsyncSession,
    user_id: str,
    filename: str,
    *,
    paper_id: str | None = None,
    brain: BrainProvider | None = None,
) -> GoldPaper | None:
    """A draft gold paper from the system's own rows, marked as such.

    The draft carries the topic ids the model chose. That is the wrong thing to
    score against and the right thing to hand a labeller: correcting a list is
    faster than writing one. With a ``brain`` the pipeline runs first, so a
    paper that has never been extracted can still be drafted.
    """
    document = await find_document(session, user_id, filename)
    if document is None:
        return None
    if brain is not None:
        await extract_paper(session, user_id, document, brain)
        await session.commit()
    rows = await stored_rows(session, document)
    unit = ""
    if document.course_id is not None:
        course = await session.get(Course, document.course_id)
        unit = course.code if course is not None else ""
    return GoldPaper(
        id=paper_id or _slug(filename),
        filename=filename,
        unit=unit,
        notes="DRAFT from the system's own output — check every row against the paper.",
        approved=False,
        source="suggested",
        questions=[
            GoldQuestion(
                number=row.number,
                subpart=row.subpart,
                marks=row.marks,
                page=row.page,
                topics=row.topics,
            )
            for row in rows
        ],
    )


def _slug(filename: str) -> str:
    stem = filename.rsplit(".", 1)[0].lower()
    return "-".join(part for part in "".join(c if c.isalnum() else " " for c in stem).split())


def render_markdown(log: RunLog, suite: Suite) -> str:
    metrics = log.report.metrics()
    lines = ["# Extraction eval", ""]
    lines.append(
        f"{len(log.report.scores)} paper(s) scored, {len(suite.pending)} draft(s) pending."
    )
    lines.append("")
    lines.append("| metric | value |")
    lines.append("|---|---|")
    for name, value in metrics.items():
        rendered = "n/a" if value is None else f"{value * 100:.1f}%"
        lines.append(f"| {name} | {rendered} |")
    lines.append("")
    for paper_id, detail in log.report.by_paper().items():
        f1 = detail["f1"]
        lines.append(f"## {paper_id} — F1 {'n/a' if f1 is None else f'{f1 * 100:.1f}%'}")
        if detail["missed"]:
            lines.append(f"- missed: {', '.join(detail['missed'])}")
        if detail["invented"]:
            lines.append(f"- invented: {', '.join(detail['invented'])}")
        lines.append("")
    for paper_id, reason in log.skipped.items():
        lines.append(f"- skipped {paper_id}: {reason}")
    for note in log.notes:
        lines.append(f"- {note}")
    return "\n".join(lines).rstrip() + "\n"


__all__ = [
    "PaperScore",
    "RunLog",
    "extract_paper",
    "find_document",
    "render_markdown",
    "run",
    "stored_rows",
    "suggest",
]
