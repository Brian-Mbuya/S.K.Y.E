"""Revision drills: Jarvis asks his past-paper questions and marks his answers against his notes.

2026-10-11, Brian: "currently I need him mainly for school work". The Dell already held 496
questions from his past papers and 134 passages of his notes, and none had ever been asked
(0 attempts). A drill picks one (due for review first, then one he got wrong, then one never
tried, short ones first because they are said aloud); he answers by voice or typing; the P4
marks it like an examiner against the passages from his own notes, says what he got and what
he missed, and the answer feeds the same FSRS schedule and topic ratings the study pages use.

What Python vouches for: the score is clamped to the question's marks, and an answer said to
come "from your notes" must come with at least one passage; otherwise it is labelled as the
model's own.
"""

from __future__ import annotations

import logging
import math
import random
import re
from collections.abc import Callable
from datetime import UTC, datetime
from typing import Annotated, Any

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel, Field
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.setup_service import AcademicError, resolve_course
from app.auth.jwt import get_current_user_id
from app.brain.model_config import build_brain, load_models, unavailable_reason
from app.config import Settings, get_settings
from app.db import get_session
from app.memory.embeddings import get_embedder
from app.models import Attempt, Course, Question, ReviewState
from app.retrieval.corpus import Passage, search
from app.study.fsrs import schedule_review
from app.study.ratings import update_topic_rating
from app.study.service import record_attempt

logger = logging.getLogger(__name__)

# Under /jarvis, beside talking: the v5 study tower (/study, /questions …) stays unmounted;
# this is the one door into it that Brian asked for (2026-10-11).
router = APIRouter(prefix="/jarvis/drill", tags=["jarvis"])

ROLE = "default"
# Said aloud, a 20-mark essay is a monologue: short questions first.
SHORT_MARKS = 8
DEFAULT_MARKS = 5


class NextIn(BaseModel):
    unit: str | None = None
    # Asked already this sitting: not again.
    avoid: list[str] = Field(default_factory=list)


class Asked(BaseModel):
    question_id: str
    text: str
    marks: int
    unit: str | None
    why: str


class GradeIn(BaseModel):
    question_id: str
    answer: str = Field(max_length=4000)


class Marking(BaseModel):
    """The examiner's marking, as the model writes it."""

    score: int = Field(ge=0)
    got: list[str] = Field(default_factory=list, description="points he made that earn marks")
    missed: list[str] = Field(default_factory=list, description="points the marking scheme wanted")
    model_answer: str = Field(description="a full-marks answer, short")
    from_notes: bool = Field(description="true only when the passages cover the answer")
    say: str = Field(
        description="one or two sentences to him, as Jarvis: the score and the one thing to fix"
    )


EXAMINER = """\
You are J.A.R.V.I.S., marking Brian's revision answer like a fair university examiner.
- Score out of the marks given. Award a mark for each correct, relevant point; spelling and
  grammar do not matter; a spoken answer is brief, so credit the idea, not the wording.
- got: the points he made that earn marks. missed: the main points he left out (at most 4).
- model_answer: a short full-marks answer. Build it from the passages of his notes when they
  cover the question, and then set from_notes true. Otherwise use your own knowledge and set
  from_notes false. Questions from his past papers are context only: they are not answers.
- say: one or two sentences to him, in the voice of a British butler ("sir"): the score, then
  the single most useful thing to add. No praise beyond the facts.
- If his answer is empty or "I don't know", score 0 and teach the answer in say.
Answer as JSON only."""


def clean(text: str) -> str:
    return " ".join(text.split())[:700]


def marks_of(q: Question) -> int:
    return q.marks if q.marks and q.marks > 0 else DEFAULT_MARKS


def passed(score: int, marks: int) -> bool:
    """Half the marks or more: correct, for the schedule."""
    return score >= math.ceil(marks / 2)


def render(
    question: str,
    marks: int,
    answer: str,
    passages: list[Passage],
    papers: list[Passage] | None = None,
) -> list[dict[str, str]]:
    notes = (
        "\n\n".join(
            f"[{i}] {p.document_title} p.{p.page_no}\n<<<\n{p.text[:1200]}\n>>>"
            for i, p in enumerate(passages, start=1)
        )
        or "(none of his notes cover this)"
    )
    related = "\n".join(
        f"- {p.document_title}: {' '.join(p.text.split())[:240]}" for p in (papers or [])[:3]
    )
    return [
        {"role": "system", "content": EXAMINER},
        {
            "role": "user",
            "content": (
                f"Question ({marks} marks): {question}\n\n"
                f"Passages from his notes:\n{notes}\n\n"
                + (f"Related questions from his past papers:\n{related}\n\n" if related else "")
                + f"His answer: {answer.strip() or '(no answer)'}"
            ),
        },
    ]


def short(say: str, sentences: int = 2, limit: int = 260) -> str:
    """What Jarvis says after marking: its first [sentences] sentences, as the prompt asked."""
    parts = re.split(r"(?<=[.!?])\s+", " ".join(say.split()))
    return " ".join(parts[:sentences])[:limit].strip()


def vouched(m: Marking, marks: int, passages: list[Passage]) -> Marking:
    """What Python can check: the score within the marks, "from your notes" only with notes."""
    return m.model_copy(
        update={
            "score": max(0, min(m.score, marks)),
            "from_notes": m.from_notes and bool(passages),
            "got": [g for g in m.got if g.strip()][:6],
            "missed": [x for x in m.missed if x.strip()][:4],
        }
    )


NOTES = "notes"
PAPERS = "past_paper"


async def _material(
    session: AsyncSession, user_id: str, q: Question, settings: Settings, doc_type: str
) -> list[Passage]:
    """Passages of his material of one type for [q]'s unit; none when there is none or no index."""
    try:
        return await search(
            session,
            user_id,
            q.text,
            embedder=get_embedder(settings),
            course_id=q.course_id,
            doc_type=doc_type,
            limit=4,
        )
    except Exception as exc:  # no material is not a failure: the model marks from what it knows
        logger.info("drill: no %s passages (%s)", doc_type, exc)
        return []


async def _course_id(session: AsyncSession, user_id: str, unit: str | None) -> str | None:
    if not unit:
        return None
    try:
        return (await resolve_course(session, user_id, unit)).id
    except AcademicError as exc:
        raise HTTPException(status.HTTP_404_NOT_FOUND, str(exc)) from exc


def pick(
    pool: list[Question],
    due: set[str],
    wrong: set[str],
    tried: set[str],
    avoid: set[str],
    rng: random.Random,
) -> tuple[Question, str] | None:
    """Due first, then got wrong, then never tried, then anything: short questions first in each."""
    left = [q for q in pool if q.id not in avoid and len(q.text.strip()) > 15]
    order: list[tuple[str, Callable[[Question], bool]]] = [
        ("due for review", lambda q: q.id in due),
        ("you missed it last time", lambda q: q.id in wrong),
        ("not tried yet", lambda q: q.id not in tried),
        ("for practice", lambda q: True),
    ]
    for why, keep in order:
        group = [q for q in left if keep(q)]
        if not group:
            continue
        short = [q for q in group if marks_of(q) <= SHORT_MARKS] or group
        return rng.choice(short), why
    return None


@router.post("/next", response_model=Asked)
async def next_question(
    body: NextIn,
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> Asked:
    course_id = await _course_id(session, user_id, body.unit)
    stmt = select(Question).where(Question.user_id == user_id)
    if course_id:
        stmt = stmt.where(Question.course_id == course_id)
    pool = list((await session.execute(stmt)).scalars().all())
    if not pool:
        raise HTTPException(
            status.HTTP_404_NOT_FOUND, "No questions for that unit yet. Upload a past paper."
        )
    now = datetime.now(UTC)
    due = set(
        (
            await session.execute(
                select(ReviewState.question_id).where(
                    ReviewState.user_id == user_id, ReviewState.due_at <= now
                )
            )
        )
        .scalars()
        .all()
    )
    last = (
        select(Attempt.question_id, func.max(Attempt.created_at).label("at"))
        .where(Attempt.user_id == user_id)
        .group_by(Attempt.question_id)
        .subquery()
    )
    latest = (
        await session.execute(
            select(Attempt.question_id, Attempt.is_correct).join(
                last,
                (Attempt.question_id == last.c.question_id) & (Attempt.created_at == last.c.at),
            )
        )
    ).all()
    tried = {qid for qid, _ in latest}
    wrong = {qid for qid, ok in latest if not ok}
    chosen = pick(pool, due, wrong, tried, set(body.avoid), random.Random())
    if chosen is None:
        raise HTTPException(
            status.HTTP_404_NOT_FOUND,
            "You've been through every question in that unit this sitting.",
        )
    q, why = chosen
    course = await session.get(Course, q.course_id) if q.course_id else None
    code = course.code if course else None
    return Asked(question_id=q.id, text=clean(q.text), marks=marks_of(q), unit=code, why=why)


@router.post("/grade")
async def grade(
    body: GradeIn,
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
    settings: Annotated[Settings, Depends(get_settings)],
) -> dict[str, Any]:
    q = await session.get(Question, body.question_id)
    if q is None or q.user_id != user_id:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "No such question.")
    models = await load_models(session, settings)
    if (why := unavailable_reason(models, settings, ROLE)) is not None:
        raise HTTPException(status.HTTP_503_SERVICE_UNAVAILABLE, why)
    marks = marks_of(q)
    # His notes (lecture notes he uploaded) back an answer; his past papers are only questions.
    # On 2026-10-11 every document he had uploaded was a past paper, so marking is the model's own.
    passages = await _material(session, user_id, q, settings, NOTES)
    papers = [
        p
        for p in await _material(session, user_id, q, settings, PAPERS)
        if q.text[:40] not in p.text
    ]
    brain = await build_brain(session, settings)
    try:
        marking, _usage, _cost = await brain.reason_structured(
            render(q.text, marks, body.answer, passages, papers),
            response_model=Marking,
            role=ROLE,
        )
    except Exception as exc:
        logger.warning("drill marking failed: %s", exc)
        raise HTTPException(
            status.HTTP_503_SERVICE_UNAVAILABLE, f"model error: {type(exc).__name__}"
        ) from exc
    m = vouched(marking, marks, passages)
    ok = passed(m.score, marks)
    await record_attempt(session, user_id=user_id, question_id=q.id, is_correct=ok, confidence=None)
    await schedule_review(session, user_id, q.id, is_correct=ok)
    await update_topic_rating(session, user_id, q.id, is_correct=ok)
    await session.commit()
    return {
        "score": m.score,
        "marks": marks,
        "passed": ok,
        "got": m.got,
        "missed": m.missed,
        "model_answer": m.model_answer,
        "from_notes": m.from_notes,
        "say": short(m.say),
        "sources": sorted({f"{p.document_title} p.{p.page_no}" for p in passages})
        if m.from_notes
        else [],
    }
