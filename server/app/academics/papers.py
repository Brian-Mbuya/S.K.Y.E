"""Past-paper intelligence: questions out of papers, marks onto topics.

Two separate jobs, deliberately kept apart.

**Extraction** turns a paper's pages into rows: question number, subpart, text,
marks, page. It needs no taxonomy and no model judgement about meaning, so it
can run the moment a paper is uploaded.

**Classification** maps those questions onto the unit's canonical topics. It
cannot run until a human has approved a taxonomy, and it may only choose from
that list — a model that can invent a topic mid-run produces analytics nobody
can check, and a topic that exists because one question mentioned it will
report itself as important forever.

Everything downstream reads only rows a human has verified. That is enforced
here, in the query layer, rather than left to whoever writes the next report.
"""

from __future__ import annotations

import logging
from dataclasses import dataclass
from datetime import UTC, datetime

from pydantic import BaseModel, Field
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.provider import BrainProvider
from app.models import (
    Document,
    DocumentPage,
    PastPaperQuestion,
    QuestionTopic,
    TopicTaxonomy,
    UnitTopic,
)

logger = logging.getLogger(__name__)

# A mapping below this is shown as uncertain rather than used or discarded.
REVIEW_BELOW = 0.6


class TaxonomyNotApproved(RuntimeError):
    """Classification was attempted before a canonical topic list existed."""


# --- extraction -------------------------------------------------------------


class ExtractedQuestion(BaseModel):
    """One question or subpart, exactly as printed."""

    question_number: str = Field(description='As printed: "One", "Three", "2".')
    subpart: str | None = Field(default=None, description='The letter: "a", "b". Null if none.')
    text: str = Field(description="The question text, verbatim.")
    marks: int | None = Field(default=None, description="Marks in brackets, if stated.")
    page_no: int = Field(default=1, description="The page it appears on.")


class ExtractedPaper(BaseModel):
    year: int | None = Field(default=None, description="Exam year, if printed.")
    exam_type: str | None = Field(
        default=None, description='e.g. "final", "CAT", "supplementary". Null if unclear.'
    )
    questions: list[ExtractedQuestion] = Field(default_factory=list)


_EXTRACT = """You are transcribing an exam paper into structured rows.

Rules:
- One row per question OR subpart. If Question Three has parts a to d, that is
  four rows, all with question_number "Three".
- Copy the text verbatim. Do not summarise, correct, or complete it.
- marks is the number in brackets for THAT row. If only the whole question has
  a total and the subparts do not, leave the subparts null.
- Record the page each row appears on.
- Ignore headers, rubrics, instructions and page furniture. Only questions.
- If a page has no questions, return none for it. Never invent a question to
  fill a gap.
"""


async def extract_questions(
    session: AsyncSession,
    user_id: str,
    document: Document,
    *,
    brain: BrainProvider,
) -> list[PastPaperQuestion]:
    """Pull the questions out of one paper and store them, unverified.

    Idempotent: re-extracting updates rows in place rather than adding a second
    copy, which would double the marks behind every signal.
    """
    pages = list(
        (
            await session.scalars(
                select(DocumentPage)
                .where(DocumentPage.document_id == document.id)
                .order_by(DocumentPage.page_no)
            )
        ).all()
    )
    if not pages:
        return []

    body = "\n\n".join(f"[Page {page.page_no}]\n{page.text}" for page in pages if page.text)
    if not body.strip():
        return []

    result = await brain.reason(
        [
            {"role": "system", "content": _EXTRACT},
            {"role": "user", "content": f"Paper: {document.filename}\n\n{body[:40000]}"},
        ],
        response_model=ExtractedPaper,
        role="extraction",
    )

    existing = {
        (row.question_number, row.subpart): row
        for row in (
            await session.scalars(
                select(PastPaperQuestion).where(
                    PastPaperQuestion.document_id == document.id,
                    PastPaperQuestion.deleted_at.is_(None),
                )
            )
        ).all()
    }

    stored: list[PastPaperQuestion] = []
    for question in result.questions:
        if not question.text.strip():
            continue
        key = (question.question_number.strip(), (question.subpart or "").strip() or None)
        row = existing.get(key)
        if row is None:
            row = PastPaperQuestion(
                user_id=user_id,
                document_id=document.id,
                course_id=document.course_id,
                question_number=key[0],
                subpart=key[1],
            )
            session.add(row)
        row.text = question.text.strip()
        row.marks = question.marks
        row.page_no = question.page_no
        row.year = result.year
        row.exam_type = result.exam_type
        # A question with no marks cannot carry weight in the signal, so it is
        # flagged for a human rather than silently counted as zero.
        row.needs_review = question.marks is None
        stored.append(row)

    await session.flush()
    logger.info("papers: %d question(s) from %s", len(stored), document.filename)
    return stored


# --- classification ---------------------------------------------------------


class TopicGuess(BaseModel):
    topic_id: str = Field(description="An id from the canonical list. Never a new one.")
    confidence: float = Field(ge=0.0, le=1.0, description="0 to 1.")


class QuestionClassification(BaseModel):
    question_id: str
    topics: list[TopicGuess] = Field(default_factory=list)


class Classification(BaseModel):
    results: list[QuestionClassification] = Field(default_factory=list)


_CLASSIFY = """You map exam questions onto a unit's canonical topic list.

The list below is complete and closed. Use only the topic ids given. You may
not invent a topic, rename one, or map to a topic that is not listed — if a
question fits nothing on the list, return no topics for it and say so by
leaving its topics empty. A missing mapping is a fixable gap; an invented topic
silently corrupts every number computed afterwards.

A question may map to more than one topic. Confidence is how sure you are that
the topic is genuinely what the question examines, not how central it feels.
"""


async def approved_taxonomy(
    session: AsyncSession, user_id: str, course_id: str
) -> TopicTaxonomy | None:
    return (
        await session.scalars(
            select(TopicTaxonomy).where(
                TopicTaxonomy.user_id == user_id,
                TopicTaxonomy.course_id == course_id,
                TopicTaxonomy.status == "approved",
                TopicTaxonomy.superseded_at.is_(None),
            )
        )
    ).one_or_none()


async def topics_of(session: AsyncSession, taxonomy_id: str) -> list[UnitTopic]:
    return list(
        (
            await session.scalars(
                select(UnitTopic)
                .where(UnitTopic.taxonomy_id == taxonomy_id, UnitTopic.deleted_at.is_(None))
                .order_by(UnitTopic.ordinal, UnitTopic.name)
            )
        ).all()
    )


async def classify_questions(
    session: AsyncSession,
    user_id: str,
    course_id: str,
    questions: list[PastPaperQuestion],
    *,
    brain: BrainProvider,
) -> int:
    """Map questions onto the unit's approved topics.

    Raises if no taxonomy has been approved. Refusing is the correct behaviour:
    classifying against a provisional list would produce signals that quietly
    change meaning the moment the list is edited.
    """
    taxonomy = await approved_taxonomy(session, user_id, course_id)
    if taxonomy is None:
        raise TaxonomyNotApproved(
            "This unit has no approved topic list yet, so questions cannot be "
            "classified. Approve a taxonomy first."
        )
    topics = await topics_of(session, taxonomy.id)
    if not topics or not questions:
        return 0

    listing = "\n".join(
        f"- {topic.id}: {topic.name}" + (f" — {topic.description}" if topic.description else "")
        for topic in topics
    )
    asked = "\n".join(
        f"[{q.id}] Q{q.question_number}{q.subpart or ''} ({q.marks or '?'} marks): {q.text[:400]}"
        for q in questions
    )
    result = await brain.reason(
        [
            {"role": "system", "content": _CLASSIFY},
            {"role": "user", "content": f"Canonical topics:\n{listing}\n\nQuestions:\n{asked}"},
        ],
        response_model=Classification,
        role="extraction",
    )

    valid_topics = {topic.id for topic in topics}
    by_question = {q.id: q for q in questions}
    existing = {
        (row.question_id, row.topic_id): row
        for row in (
            await session.scalars(
                select(QuestionTopic).where(
                    QuestionTopic.question_id.in_(list(by_question)),
                    QuestionTopic.deleted_at.is_(None),
                )
            )
        ).all()
    }

    applied = 0
    for entry in result.results:
        if entry.question_id not in by_question:
            continue
        for guess in entry.topics:
            if guess.topic_id not in valid_topics:
                # The one thing the prompt forbids. Dropped and logged rather
                # than stored, so an invented topic can never reach a signal.
                logger.warning("papers: dropped mapping to unknown topic %s", guess.topic_id)
                continue
            row = existing.get((entry.question_id, guess.topic_id))
            if row is None:
                row = QuestionTopic(
                    user_id=user_id,
                    question_id=entry.question_id,
                    topic_id=guess.topic_id,
                )
                session.add(row)
            if row.verified_by_user:
                continue  # a human has ruled on this one; the model does not override
            row.confidence = guess.confidence
            row.source = "model"
            applied += 1

    await session.flush()
    return applied


# --- signals ----------------------------------------------------------------


@dataclass
class TopicSignal:
    topic_id: str
    topic: str
    mark_weight: float
    question_count: int
    papers_seen: int
    latest_year: int | None

    @property
    def per_paper(self) -> float:
        return self.mark_weight / self.papers_seen if self.papers_seen else 0.0


async def papers_analysed(session: AsyncSession, user_id: str, course_id: str) -> int:
    """How many distinct papers back the signal.

    Distinct *papers*, not documents: two scans of one sitting are grouped, and
    counting them separately would halve every per-paper number while looking
    like more evidence.
    """
    rows = list(
        (
            await session.execute(
                select(Document.id, Document.duplicate_group_id)
                .join(PastPaperQuestion, PastPaperQuestion.document_id == Document.id)
                .where(
                    Document.user_id == user_id,
                    Document.deleted_at.is_(None),
                    PastPaperQuestion.course_id == course_id,
                    PastPaperQuestion.verified_by_user.is_(True),
                    PastPaperQuestion.deleted_at.is_(None),
                )
                .distinct()
            )
        ).all()
    )
    return len({group_id or document_id for document_id, group_id in rows})


async def topic_signals(session: AsyncSession, user_id: str, course_id: str) -> list[TopicSignal]:
    """What the papers say each topic is worth.

    ``mark_weight = Σ(question marks × topic confidence)`` — weighted by marks
    rather than by how often a topic is mentioned, because a four-mark
    definition and a twenty-mark design question are not equal evidence.

    Reads only rows a human has verified, on both sides of the join. An
    unverified extraction is a suggestion, and suggestions must not become
    statistics.
    """
    total_papers = await papers_analysed(session, user_id, course_id)

    rows = list(
        (
            await session.execute(
                select(
                    UnitTopic.id,
                    UnitTopic.name,
                    func.sum(func.coalesce(PastPaperQuestion.marks, 0) * QuestionTopic.confidence),
                    func.count(func.distinct(PastPaperQuestion.id)),
                    func.count(func.distinct(PastPaperQuestion.document_id)),
                    func.max(PastPaperQuestion.year),
                )
                .join(QuestionTopic, QuestionTopic.topic_id == UnitTopic.id)
                .join(PastPaperQuestion, PastPaperQuestion.id == QuestionTopic.question_id)
                .where(
                    UnitTopic.user_id == user_id,
                    UnitTopic.course_id == course_id,
                    UnitTopic.deleted_at.is_(None),
                    QuestionTopic.deleted_at.is_(None),
                    QuestionTopic.verified_by_user.is_(True),
                    PastPaperQuestion.deleted_at.is_(None),
                    PastPaperQuestion.verified_by_user.is_(True),
                )
                .group_by(UnitTopic.id, UnitTopic.name)
            )
        ).all()
    )

    signals = [
        TopicSignal(
            topic_id=topic_id,
            topic=name,
            mark_weight=float(weight or 0.0),
            question_count=int(questions or 0),
            papers_seen=total_papers,
            latest_year=year,
        )
        for topic_id, name, weight, questions, _documents, year in rows
    ]
    signals.sort(key=lambda s: s.mark_weight, reverse=True)
    return signals


@dataclass
class ExtractionConfidence:
    """What the correction UI needs to show, including what it does not know."""

    questions: int
    verified_questions: int
    with_marks: int
    marks_captured: int
    mappings: int
    verified_mappings: int
    low_confidence: int

    @property
    def needs_attention(self) -> int:
        return (self.questions - self.verified_questions) + self.low_confidence


async def extraction_confidence(
    session: AsyncSession, user_id: str, course_id: str
) -> ExtractionConfidence:
    questions = list(
        (
            await session.scalars(
                select(PastPaperQuestion).where(
                    PastPaperQuestion.user_id == user_id,
                    PastPaperQuestion.course_id == course_id,
                    PastPaperQuestion.deleted_at.is_(None),
                )
            )
        ).all()
    )
    mappings = list(
        (
            await session.scalars(
                select(QuestionTopic).where(
                    QuestionTopic.user_id == user_id,
                    QuestionTopic.question_id.in_([q.id for q in questions] or [""]),
                    QuestionTopic.deleted_at.is_(None),
                )
            )
        ).all()
    )
    return ExtractionConfidence(
        questions=len(questions),
        verified_questions=sum(1 for q in questions if q.verified_by_user),
        with_marks=sum(1 for q in questions if q.marks is not None),
        marks_captured=sum(q.marks or 0 for q in questions),
        mappings=len(mappings),
        verified_mappings=sum(1 for m in mappings if m.verified_by_user),
        low_confidence=sum(
            1 for m in mappings if not m.verified_by_user and m.confidence < REVIEW_BELOW
        ),
    )


async def review_queue(
    session: AsyncSession, user_id: str, course_id: str, *, limit: int = 50
) -> list[tuple[QuestionTopic, PastPaperQuestion, UnitTopic]]:
    """Mappings the model was unsure about, worst first. Uncertainty is shown."""
    rows = list(
        (
            await session.execute(
                select(QuestionTopic, PastPaperQuestion, UnitTopic)
                .join(PastPaperQuestion, PastPaperQuestion.id == QuestionTopic.question_id)
                .join(UnitTopic, UnitTopic.id == QuestionTopic.topic_id)
                .where(
                    QuestionTopic.user_id == user_id,
                    PastPaperQuestion.course_id == course_id,
                    QuestionTopic.verified_by_user.is_(False),
                    QuestionTopic.deleted_at.is_(None),
                    PastPaperQuestion.deleted_at.is_(None),
                )
                .order_by(QuestionTopic.confidence)
                .limit(limit)
            )
        ).all()
    )
    return [(mapping, question, topic) for mapping, question, topic in rows]


async def approve_taxonomy(session: AsyncSession, user_id: str, taxonomy_id: str) -> TopicTaxonomy:
    """Make a draft canonical, retiring whatever it replaces."""
    taxonomy = await session.get(TopicTaxonomy, taxonomy_id)
    if taxonomy is None or taxonomy.user_id != user_id:
        raise ValueError("No such taxonomy.")

    current = await approved_taxonomy(session, user_id, taxonomy.course_id)
    now = datetime.now(UTC)
    if current is not None and current.id != taxonomy.id:
        current.status = "superseded"
        current.superseded_at = now
    taxonomy.status = "approved"
    taxonomy.approved_at = now
    await session.flush()
    return taxonomy
