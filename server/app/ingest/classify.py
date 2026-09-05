"""Classify an ingested document (type) and link it to a course when possible.

One cheap structured call over the first page of text. If the course can't be
matched with reasonable confidence the document is left unlinked — the UI then
asks the user to pick the unit rather than guessing wrong.
"""

from __future__ import annotations

import logging
from typing import Any, Literal

from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.provider import BrainProvider
from app.models import Course, Document, DocumentPage

logger = logging.getLogger(__name__)

DocType = Literal[
    "course_outline", "lecture_notes", "past_paper", "cat", "assignment", "timetable", "other"
]

_PROMPT = (
    "Classify this university document. Choose exactly one doc_type from: "
    "course_outline, lecture_notes, past_paper, cat, assignment, timetable, other. "
    "Then, from the list of the student's courses, identify which course this document "
    "belongs to and return its exact code in course_code (empty string if you can't tell). "
    "Set course_confidence 0..1. Judge only from the text; do not invent a course."
)


class DocumentClassification(BaseModel):
    doc_type: DocType = "other"
    course_code: str = ""
    course_confidence: float = Field(default=0.0, ge=0.0, le=1.0)


def _normalize_code(code: str) -> str:
    return "".join(code.split()).upper()


async def _match_course(session: AsyncSession, user_id: str, code: str) -> Course | None:
    if not code.strip():
        return None
    courses = (
        (await session.execute(select(Course).where(Course.user_id == user_id))).scalars().all()
    )
    target = _normalize_code(code)
    for course in courses:
        if _normalize_code(course.code) == target:
            return course
    # Fall back to a looser containment match on code.
    for course in courses:
        if target and (
            target in _normalize_code(course.code) or _normalize_code(course.code) in target
        ):
            return course
    return None


async def classify_document(
    session: AsyncSession, document: Document, *, brain: BrainProvider
) -> None:
    """Set document.doc_type and, if confidently matched and not already linked,
    document.course_id. Never overrides an explicit course link."""
    pages = (
        (
            await session.execute(
                select(DocumentPage)
                .where(DocumentPage.document_id == document.id)
                .order_by(DocumentPage.page_no)
                .limit(3)
            )
        )
        .scalars()
        .all()
    )
    text = "\n".join(p.text for p in pages).strip()[:3000]
    if not text:
        return

    courses = (
        (await session.execute(select(Course).where(Course.user_id == document.user_id)))
        .scalars()
        .all()
    )
    course_list = "\n".join(f"{c.code} — {c.title}" for c in courses) or "(no courses on file)"
    messages: list[dict[str, Any]] = [
        {
            "role": "user",
            "content": f"{_PROMPT}\n\nCourses:\n{course_list}\n\nDocument text:\n{text}",
        }
    ]
    result = await brain.reason(messages, response_model=DocumentClassification, role="extraction")

    document.doc_type = result.doc_type
    if document.course_id is None and result.course_confidence >= 0.5:
        match = await _match_course(session, document.user_id, result.course_code)
        if match is not None:
            document.course_id = match.id
    await session.flush()
