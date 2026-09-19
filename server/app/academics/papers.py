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
import re
from dataclasses import dataclass
from datetime import UTC, datetime

from pydantic import BaseModel, Field
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.provider import BrainProvider
from app.models import (
    Document,
    DocumentPage,
    PaperSection,
    PastPaperQuestion,
    QuestionTopic,
    TopicTaxonomy,
    UnitTopic,
)
from app.retrieval.scope import CorpusScope, document_filter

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
    section: str | None = Field(
        default=None, description='Section label if the paper has them: "A", "B". Null otherwise.'
    )


class ExtractedSection(BaseModel):
    """A section, and how much of it the candidate has to answer."""

    name: str = Field(description='The label as printed: "A", "B".')
    questions_offered: int = Field(description="How many questions the section contains.")
    questions_required: int = Field(
        description="How many must be answered. Equal to offered when the section is compulsory."
    )
    marks_per_question: int | None = Field(
        default=None, description="Marks per question when uniform. Null when they differ."
    )


class ExtractedPaper(BaseModel):
    year: int | None = Field(default=None, description="Exam year, if printed.")
    exam_type: str | None = Field(
        default=None, description='e.g. "final", "CAT", "supplementary". Null if unclear.'
    )
    sections: list[ExtractedSection] = Field(default_factory=list)
    questions: list[ExtractedQuestion] = Field(default_factory=list)


_EXTRACT = """You are transcribing an exam paper into structured rows.

Rules:
- One row per question OR subpart. If Question Three has parts a to d, that is
  four rows, all with question_number "Three".
- Copy the text verbatim. Do not summarise, correct, or complete it.
- marks is the number of marks for THAT row, written beside it — "[6 Marks]",
  "(4 marks)", "[4]". Read it off the row; do not infer it from a total and do
  not leave it null when it is printed.
- A bracket is not always marks. "[COSC434-T09 Execution Environments]" is a
  topic tag and "[Page 3 of 3]" is page furniture; neither is a mark count.
- Leave marks null only when that row genuinely has no number of its own —
  for instance when a question states one total and its subparts do not.
- Record the page each row appears on.
- Ignore headers, rubrics, instructions and page furniture. Only questions.
- If a page has no questions, return none for it. Never invent a question to
  fill a gap.
- Record the sections and their rules. "Answer any three" in a section of five
  means questions_offered 5 and questions_required 3; a compulsory section has
  them equal. This matters: a paper can print more marks than any candidate can
  attempt, and treating the printed total as the exam's weight overstates every
  optional question.
- A marking guide or model answer repeats the questions. Do not extract those
  repeats as additional questions.
"""


_SECTION_OK = re.compile(r"^[A-Za-z0-9 ]{1,12}$")


def clean_section(raw: str | None) -> str | None:
    """A section label is a short token: "A", "B", "Section A".

    The extraction model occasionally folds another field into it — one run
    produced "B,subpart: d" — and a malformed label silently breaks the
    attempt-weight lookup, which is keyed on it.
    """
    value = (raw or "").strip()
    if not value or not _SECTION_OK.match(value):
        return None
    return value


def _fingerprint(text: str) -> str:
    return " ".join(text.lower().split())[:200]


async def _store_sections(
    session: AsyncSession, user_id: str, document_id: str, sections: list[ExtractedSection]
) -> None:
    """Record each section's attempt rule, updating rather than duplicating."""
    existing = {
        row.name: row
        for row in (
            await session.scalars(
                select(PaperSection).where(
                    PaperSection.document_id == document_id,
                    PaperSection.deleted_at.is_(None),
                )
            )
        ).all()
    }
    for section in sections:
        name = section.name.strip()
        if not name:
            continue
        row = existing.get(name)
        if row is None:
            row = PaperSection(user_id=user_id, document_id=document_id, name=name)
            session.add(row)
        row.questions_offered = max(0, section.questions_offered)
        # Required can never exceed what is offered; a model that says otherwise
        # would push the attemptable total above the printed one.
        row.questions_required = max(0, min(section.questions_required, section.questions_offered))
        row.marks_per_question = section.marks_per_question
    await session.flush()


async def extract_questions(
    session: AsyncSession,
    user_id: str,
    document: Document,
    *,
    brain: BrainProvider,
    read_print: bool = True,
) -> list[PastPaperQuestion]:
    """Pull the questions out of one paper and store them, unverified.

    The print is read first (``segment``): a typeset paper says everything the
    rows need, and reading it costs nothing and is right. The model is the
    fallback for a paper the print did not yield — a scan, an unusual layout.
    ``read_print=False`` forces the model path, so the eval can measure it.

    Idempotent: re-extracting updates rows in place rather than adding a second
    copy, which would double the marks behind every signal.
    """
    # Local import: ``segment`` builds this module's output types.
    from app.academics import segment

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

    review: frozenset[str] = frozenset()
    reading = (
        segment.read_paper([(page.page_no, page.text or "") for page in pages])
        if read_print
        else None
    )
    if reading is not None:
        result = reading.paper
        review = reading.verdict.review
        logger.info("papers: %s read from print: %s", document.filename, reading.verdict.summary)
    else:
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

    await _store_sections(session, user_id, document.id, result.sections)
    optional_sections = {
        section.name.strip(): section.questions_required < section.questions_offered
        for section in result.sections
    }

    stored: list[PastPaperQuestion] = []
    # One paper cannot ask the same question twice. When it looks as though it
    # does, either the model garbled a row or it re-extracted the marking
    # guide's copy — both of which would double that question's marks.
    seen_text: set[tuple[str, str]] = set()
    for question in result.questions:
        if not question.text.strip():
            continue
        key = (question.question_number.strip(), (question.subpart or "").strip() or None)
        signature = (key[0], _fingerprint(question.text))
        if signature in seen_text:
            logger.info("papers: dropped a repeated question %s%s", key[0], key[1] or "")
            continue
        seen_text.add(signature)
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
        row.section = clean_section(question.section)
        row.optional = optional_sections.get(row.section or "", False)
        # A question with no marks cannot carry weight in the signal, so it is
        # flagged for a human rather than silently counted as zero — as is one
        # whose printed parts did not add up to its printed total.
        row.needs_review = question.marks is None or key[0] in review
        stored.append(row)

    # Rows the new pass did not produce are retired rather than left behind.
    # Extraction is not deterministic: a re-run can return a different set of
    # keys, and without this the leftovers accumulate and inflate every count
    # and mark total derived from the paper. Soft-deleted, so a mistaken
    # re-extraction is recoverable.
    now = datetime.now(UTC)
    produced = {(row.question_number, row.subpart) for row in stored}
    superseded = 0
    for key, row in existing.items():
        if key not in produced and row.deleted_at is None:
            row.deleted_at = now
            superseded += 1

    await session.flush()
    logger.info(
        "papers: %d question(s) from %s (%d superseded)",
        len(stored),
        document.filename,
        superseded,
    )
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

Give the topic the question *primarily* examines first, with the highest
confidence. Then add any further topic whose concept a candidate must actually
use to earn the marks — not every topic the wording brushes past.

A question that spans two topics needs both. "Explain why bytecode verification
does not establish operational readiness, and state the correct readiness
behaviour" examines the runtime topic and the deployment topic: answering it
requires both, so returning one is an incomplete classification, and returning
five because they were mentioned is a useless one.

Confidence is how sure you are that the topic is genuinely examined, not how
central it feels.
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
    # Marks the topic carries as printed on the papers.
    printed_weight: float
    # Marks a candidate can actually expect to face. These differ whenever a
    # section offers more questions than it requires: five optional questions
    # of twenty marks, three attempted, means any one of them is worth 0.6 of
    # its printed value in expectation. Reporting only the printed figure
    # overstates every optional topic — on the fixture paper, by 40%.
    attemptable_weight: float
    question_count: int
    compulsory_questions: int
    papers_seen: int
    latest_year: int | None

    @property
    def mark_weight(self) -> float:
        """The figure to rank by: what the student is likely to meet."""
        return self.attemptable_weight

    @property
    def per_paper(self) -> float:
        return self.attemptable_weight / self.papers_seen if self.papers_seen else 0.0

    @property
    def optionality_discount(self) -> float:
        """How much of the printed weight is only reachable by choice."""
        if not self.printed_weight:
            return 0.0
        return 1.0 - (self.attemptable_weight / self.printed_weight)


async def papers_analysed(
    session: AsyncSession,
    user_id: str,
    course_id: str,
    *,
    scope: CorpusScope = CorpusScope.PRODUCTION,
) -> int:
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
                    document_filter(scope),
                    PastPaperQuestion.course_id == course_id,
                    PastPaperQuestion.verified_by_user.is_(True),
                    PastPaperQuestion.deleted_at.is_(None),
                )
                .distinct()
            )
        ).all()
    )
    return len({group_id or document_id for document_id, group_id in rows})


async def attempt_weights(
    session: AsyncSession, user_id: str, *, scope: CorpusScope = CorpusScope.PRODUCTION
) -> dict[tuple[str, str], float]:
    """How likely a question in each (document, section) is to be attempted.

    Keyed by section because optionality is a property of the section, not the
    question: "answer any three of the five in Section B" applies to all five
    equally. A section nobody recorded weighs 1.0, so an unstructured paper
    behaves exactly as it did before this existed.
    """
    rows = list(
        (
            await session.execute(
                select(PaperSection)
                .join(Document, Document.id == PaperSection.document_id)
                .where(
                    PaperSection.user_id == user_id,
                    PaperSection.deleted_at.is_(None),
                    Document.deleted_at.is_(None),
                    document_filter(scope),
                )
            )
        ).scalars()
    )
    return {(row.document_id, row.name): row.attempt_weight for row in rows}


async def topic_signals(
    session: AsyncSession,
    user_id: str,
    course_id: str,
    *,
    scope: CorpusScope = CorpusScope.PRODUCTION,
) -> list[TopicSignal]:
    """What the papers say each topic is worth.

    Weighted by marks rather than by how often a topic is mentioned, because a
    four-mark definition and a twenty-mark design question are not equal
    evidence — and then weighted again by whether a candidate could avoid the
    question at all.

    Reads only rows a human has verified, on both sides of the join, and only
    documents the scope admits. An unverified extraction is a suggestion, and
    suggestions must not become statistics.
    """
    total_papers = await papers_analysed(session, user_id, course_id, scope=scope)
    weights = await attempt_weights(session, user_id, scope=scope)

    rows = list(
        (
            await session.execute(
                select(
                    UnitTopic.id,
                    UnitTopic.name,
                    PastPaperQuestion.id,
                    PastPaperQuestion.document_id,
                    PastPaperQuestion.section,
                    PastPaperQuestion.optional,
                    func.coalesce(PastPaperQuestion.marks, 0),
                    QuestionTopic.confidence,
                    PastPaperQuestion.year,
                )
                .join(QuestionTopic, QuestionTopic.topic_id == UnitTopic.id)
                .join(PastPaperQuestion, PastPaperQuestion.id == QuestionTopic.question_id)
                .join(Document, Document.id == PastPaperQuestion.document_id)
                .where(
                    UnitTopic.user_id == user_id,
                    UnitTopic.course_id == course_id,
                    UnitTopic.deleted_at.is_(None),
                    QuestionTopic.deleted_at.is_(None),
                    QuestionTopic.verified_by_user.is_(True),
                    PastPaperQuestion.deleted_at.is_(None),
                    PastPaperQuestion.verified_by_user.is_(True),
                    Document.deleted_at.is_(None),
                    document_filter(scope),
                )
            )
        ).all()
    )

    accumulated: dict[str, TopicSignal] = {}
    for topic_id, name, _qid, document_id, section, optional, marks, confidence, year in rows:
        signal = accumulated.get(topic_id)
        if signal is None:
            signal = TopicSignal(
                topic_id=topic_id,
                topic=name,
                printed_weight=0.0,
                attemptable_weight=0.0,
                question_count=0,
                compulsory_questions=0,
                papers_seen=total_papers,
                latest_year=None,
            )
            accumulated[topic_id] = signal

        printed = float(marks or 0) * float(confidence or 0.0)
        weight = weights.get((document_id, section or ""), 1.0) if optional else 1.0
        signal.printed_weight += printed
        signal.attemptable_weight += printed * weight
        signal.question_count += 1
        if not optional:
            signal.compulsory_questions += 1
        if year is not None and (signal.latest_year is None or year > signal.latest_year):
            signal.latest_year = year

    signals = list(accumulated.values())
    signals.sort(key=lambda s: s.attemptable_weight, reverse=True)
    return signals


@dataclass
class PaperMarks:
    """The two totals a paper has, which are not always the same number."""

    printed: int
    attemptable: int

    @property
    def optional_marks(self) -> int:
        return self.printed - self.attemptable


async def paper_marks(session: AsyncSession, user_id: str, document_id: str) -> PaperMarks:
    """Marks printed on a paper, and marks a candidate must actually attempt.

    The synthetic fixture is the clearest case: 140 printed, 100 attemptable,
    because Section B offers five twenty-mark questions and requires three.
    Quoting 140 as "what the exam is worth" is wrong in a way that would
    propagate into every revision priority derived from it.
    """
    questions = list(
        (
            await session.scalars(
                select(PastPaperQuestion).where(
                    PastPaperQuestion.user_id == user_id,
                    PastPaperQuestion.document_id == document_id,
                    PastPaperQuestion.deleted_at.is_(None),
                )
            )
        ).all()
    )
    sections = list(
        (
            await session.scalars(
                select(PaperSection).where(
                    PaperSection.user_id == user_id,
                    PaperSection.document_id == document_id,
                    PaperSection.deleted_at.is_(None),
                )
            )
        ).all()
    )
    printed = sum(q.marks or 0 for q in questions)

    # Attemptable is computed from the section rules where they exist, since a
    # section states its own arithmetic ("any three of five at 20") more
    # reliably than summing subpart marks that may not have been captured.
    by_name = {section.name: section for section in sections}
    attemptable = 0
    counted_sections: set[str] = set()
    for question in questions:
        section = by_name.get(question.section or "")
        if section is None:
            attemptable += question.marks or 0
            continue
        if section.name in counted_sections:
            continue
        counted_sections.add(section.name)
        if section.marks_per_question is not None:
            attemptable += section.questions_required * section.marks_per_question
        else:
            marks_here = sum(q.marks or 0 for q in questions if q.section == section.name)
            attemptable += int(round(marks_here * section.attempt_weight))

    return PaperMarks(printed=printed, attemptable=attemptable)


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
    session: AsyncSession,
    user_id: str,
    course_id: str,
    *,
    scope: CorpusScope = CorpusScope.PRODUCTION,
) -> ExtractionConfidence:
    questions = list(
        (
            await session.scalars(
                select(PastPaperQuestion)
                .join(Document, Document.id == PastPaperQuestion.document_id)
                .where(
                    PastPaperQuestion.user_id == user_id,
                    PastPaperQuestion.course_id == course_id,
                    PastPaperQuestion.deleted_at.is_(None),
                    Document.deleted_at.is_(None),
                    document_filter(scope),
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


@dataclass
class PaperRead:
    """One paper as Jarvis has it: read, checked, or still waiting for a human."""

    document_id: str
    filename: str
    year: int | None
    rows: int
    needs_review: int
    verified: int
    marks: int


async def papers_read(
    session: AsyncSession,
    user_id: str,
    course_id: str,
    *,
    scope: CorpusScope = CorpusScope.PRODUCTION,
) -> list[PaperRead]:
    """Every paper of the unit and what was read from it, newest sitting first.

    A paper with no rows was ingested but not read — a scan the print did not
    yield and the model could not either, or one still processing. It is listed
    so the gap is visible rather than the paper quietly not counting.
    """
    documents = list(
        (
            await session.scalars(
                select(Document)
                .where(
                    Document.user_id == user_id,
                    Document.course_id == course_id,
                    Document.doc_type.in_(("past_paper", "cat")),
                    Document.deleted_at.is_(None),
                    document_filter(scope),
                )
                .order_by(Document.year.desc().nulls_last(), Document.created_at.desc())
            )
        ).all()
    )
    if not documents:
        return []
    questions = list(
        (
            await session.scalars(
                select(PastPaperQuestion).where(
                    PastPaperQuestion.document_id.in_([d.id for d in documents]),
                    PastPaperQuestion.deleted_at.is_(None),
                )
            )
        ).all()
    )
    by_document: dict[str, list[PastPaperQuestion]] = {}
    for question in questions:
        by_document.setdefault(question.document_id, []).append(question)
    return [
        PaperRead(
            document_id=document.id,
            filename=document.filename,
            year=document.year or max((q.year for q in rows if q.year), default=None),
            rows=len(rows),
            needs_review=sum(1 for q in rows if q.needs_review),
            verified=sum(1 for q in rows if q.verified_by_user),
            marks=sum(q.marks or 0 for q in rows),
        )
        for document in documents
        for rows in [by_document.get(document.id, [])]
    ]


async def review_queue(
    session: AsyncSession,
    user_id: str,
    course_id: str,
    *,
    limit: int = 50,
    scope: CorpusScope = CorpusScope.PRODUCTION,
) -> list[tuple[QuestionTopic, PastPaperQuestion, UnitTopic]]:
    """Mappings the model was unsure about, worst first. Uncertainty is shown."""
    rows = list(
        (
            await session.execute(
                select(QuestionTopic, PastPaperQuestion, UnitTopic)
                .join(PastPaperQuestion, PastPaperQuestion.id == QuestionTopic.question_id)
                .join(UnitTopic, UnitTopic.id == QuestionTopic.topic_id)
                .join(Document, Document.id == PastPaperQuestion.document_id)
                .where(
                    QuestionTopic.user_id == user_id,
                    PastPaperQuestion.course_id == course_id,
                    Document.deleted_at.is_(None),
                    document_filter(scope),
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
