"""Question extraction and a deterministic F1 evaluation.

Extraction reads a document's page text and asks the model (extraction role, a
structured Instructor call) for the list of questions. Rows are written
unverified; a human confirms or corrects them before they count anywhere.

``evaluate_extraction`` is the FYP's quality measure: precision/recall/F1 of
predicted question texts against a hand-labelled gold set, matched by token
overlap so minor OCR/whitespace differences don't break a true match.
"""

from __future__ import annotations

import logging
import re
from typing import Any

from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.provider import BrainProvider
from app.models import Document, DocumentPage, Question
from app.questions.schemas import ExtractedQuestions

logger = logging.getLogger(__name__)

_PROMPT = (
    "You are extracting exam questions from the text of a past paper. Return each "
    "distinct question a student must answer, in order. Keep sub-parts (1a, 1b) as "
    "separate questions. Copy the question text verbatim; never include answers, "
    "instructions, headers, or rubric. If marks are shown (e.g. '(10 marks)'), set "
    "them; otherwise leave marks null. If there are no questions, return an empty list."
)

# A page needs at least this much text to be worth an extraction call.
_MIN_PAGE_CHARS = 15


async def _extract(brain: BrainProvider, text: str) -> ExtractedQuestions:
    messages: list[dict[str, Any]] = [{"role": "user", "content": _PROMPT + "\n\n---\n" + text}]
    return await brain.reason(messages, response_model=ExtractedQuestions, role="extraction")


async def extract_questions(
    session: AsyncSession, document: Document, *, brain: BrainProvider
) -> list[Question]:
    """Extract questions from ``document`` and store them unverified.

    Re-running is safe: previously extracted *unverified* rows are cleared first,
    while human-verified/corrected rows are preserved.
    """
    pages = list(
        (
            await session.execute(
                select(DocumentPage)
                .where(DocumentPage.document_id == document.id)
                .order_by(DocumentPage.page_no)
            )
        )
        .scalars()
        .all()
    )
    text = "\n\n".join(
        f"[page {p.page_no}]\n{p.text}" for p in pages if len(p.text.strip()) >= _MIN_PAGE_CHARS
    )
    if not text.strip():
        return []

    await session.execute(
        delete(Question).where(
            Question.document_id == document.id,
            Question.verified_by_user.is_(False),
        )
    )

    result = await _extract(brain, text)
    created: list[Question] = []
    for item in result.questions:
        if not item.text.strip():
            continue
        question = Question(
            user_id=document.user_id,
            document_id=document.id,
            course_id=document.course_id,
            number=item.number.strip()[:32],
            text=item.text.strip(),
            marks=item.marks,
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
