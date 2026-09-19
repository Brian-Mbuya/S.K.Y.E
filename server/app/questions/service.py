"""The phone's view of a paper's questions, and a deterministic F1 evaluation.

The rows the phone lists, corrects and attempts live in ``questions`` — the
table the FSRS review states and attempt analytics key on. They used to be
produced by a separate model call over the page text, which could not split a
question into its parts. Since 2026-09-18 they are a *projection* of the
past-paper reading (``papers.extract_questions``: the print first, a model
only as fallback), so the phone sees the same rows the topic signals and the
planner use, and the reading happens once.

Rows are written unverified; a human confirms or corrects them before they
count anywhere. Verified rows survive a re-read.

``evaluate_extraction`` is the text-level F1 kept for the older question texts;
the structural eval lives in ``evals/extraction``.
"""

from __future__ import annotations

import logging
import re

from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics import papers
from app.academics.segment import display_number
from app.brain.provider import BrainProvider
from app.models import Document, PastPaperQuestion, Question

logger = logging.getLogger(__name__)


async def extract_questions(
    session: AsyncSession, document: Document, *, brain: BrainProvider
) -> list[Question]:
    """Read ``document`` and store its questions for the phone, unverified.

    Runs the past-paper pipeline and mirrors its rows here. Re-running is safe:
    previously extracted *unverified* rows are replaced, while human-verified
    or corrected rows are preserved.
    """
    rows = await papers.extract_questions(session, document.user_id, document, brain=brain)
    return await project_questions(session, document, rows)


async def project_questions(
    session: AsyncSession, document: Document, rows: list[PastPaperQuestion]
) -> list[Question]:
    """Mirror past-paper rows into the phone's table.

    A verified row is a human's word and is kept; the projection skips any row
    that would duplicate it, so a re-read never shadows a correction with the
    machine's original.
    """
    verified = {
        q.number
        for q in (
            await session.scalars(
                select(Question).where(
                    Question.document_id == document.id, Question.verified_by_user.is_(True)
                )
            )
        ).all()
    }
    await session.execute(
        delete(Question).where(
            Question.document_id == document.id, Question.verified_by_user.is_(False)
        )
    )

    created: list[Question] = []
    for row in rows:
        number = display_number(row.question_number, row.subpart)[:32]
        if number in verified or not row.text.strip():
            continue
        question = Question(
            user_id=document.user_id,
            document_id=document.id,
            course_id=document.course_id,
            number=number,
            text=row.text.strip(),
            marks=row.marks,
            page_no=row.page_no,
            verified_by_user=False,
        )
        session.add(question)
        created.append(question)
    await session.flush()
    return created


# --- F1 evaluation -------------------------------------------------------------


_WORD = re.compile(r"[a-z0-9]+")


def _tokens(text: str) -> set[str]:
    # Alphanumeric tokens only, so trailing punctuation and OCR noise (e.g.
    # "tree." vs "tree") don't spuriously break an otherwise-matching pair.
    return set(_WORD.findall(text.lower()))


def _similar(a: str, b: str, threshold: float) -> bool:
    ta, tb = _tokens(a), _tokens(b)
    if not ta or not tb:
        return False
    jaccard = len(ta & tb) / len(ta | tb)
    return jaccard >= threshold


def evaluate_extraction(
    predicted: list[str], gold: list[str], *, threshold: float = 0.6
) -> dict[str, float | int]:
    """Precision / recall / F1 of predicted question texts vs a gold set.

    A predicted question is a true positive if it matches an as-yet-unmatched gold
    question by token-overlap (Jaccard) at or above ``threshold`` (greedy 1:1).
    """
    matched_gold: set[int] = set()
    true_positives = 0
    for prediction in predicted:
        for index, gold_text in enumerate(gold):
            if index in matched_gold:
                continue
            if _similar(prediction, gold_text, threshold):
                matched_gold.add(index)
                true_positives += 1
                break

    false_positives = len(predicted) - true_positives
    false_negatives = len(gold) - true_positives
    precision = true_positives / (true_positives + false_positives) if predicted else 0.0
    recall = true_positives / (true_positives + false_negatives) if gold else 0.0
    f1 = 2 * precision * recall / (precision + recall) if (precision + recall) else 0.0
    return {
        "precision": precision,
        "recall": recall,
        "f1": f1,
        "true_positives": true_positives,
        "false_positives": false_positives,
        "false_negatives": false_negatives,
    }
