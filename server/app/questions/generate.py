"""Generate NEW practice questions grounded in a course's material.

This is not extraction: the model writes original questions that mirror the topic
coverage, mark allocation, and phrasing of the user's uploaded past papers and
notes, without copying any verbatim. When there's little material we say so and
produce general practice instead — and we never claim to "match lecturer style".
"""

from __future__ import annotations

from typing import Any, Literal

from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.provider import BrainProvider
from app.models import Course, Document, DocumentPage, Question

_MAX_CONTEXT_CHARS = 5000


class GeneratedQuestion(BaseModel):
    number: str = ""
    text: str
    marks: int | None = None
    difficulty: Literal["easy", "medium", "hard"] = "medium"


class GeneratedPaper(BaseModel):
    questions: list[GeneratedQuestion] = Field(default_factory=list)


async def _context(session: AsyncSession, user_id: str, course_id: str) -> str:
    """Source material for grounding: the unit's document text + example questions."""
    doc_ids = list(
        (
            await session.execute(
                select(Document.id).where(
                    Document.user_id == user_id, Document.course_id == course_id
                )
            )
        )
        .scalars()
        .all()
    )
    parts: list[str] = []
    if doc_ids:
        pages = (
            (
                await session.execute(
                    select(DocumentPage.text).where(DocumentPage.document_id.in_(doc_ids)).limit(20)
                )
            )
            .scalars()
            .all()
        )
        parts.extend(text for text in pages if text.strip())
    examples = list(
        (
            await session.execute(
                select(Question.text)
                .where(
                    Question.user_id == user_id,
                    Question.course_id == course_id,
                    Question.generated.is_(False),
                )
                .limit(20)
            )
        )
        .scalars()
        .all()
    )
    if examples:
        parts.append("Example questions from past papers:\n" + "\n".join(examples))
    return "\n\n".join(parts)[:_MAX_CONTEXT_CHARS]


async def generate_practice(
    session: AsyncSession, user_id: str, course_id: str, *, brain: BrainProvider, count: int = 5
) -> tuple[list[Question], bool]:
    """Generate up to ``count`` original questions for a course. Returns the rows
    and whether they were grounded in real material."""
    course = await session.get(Course, course_id)
    if course is None or course.user_id != user_id:
        raise LookupError("Course not found.")
    count = max(1, min(count, 20))
    context = await _context(session, user_id, course_id)
    grounded = bool(context.strip())

    instructions = (
        f"Create {count} NEW original exam questions for {course.code} — {course.title}. "
        + (
            "Ground them in the material below: mirror its topic coverage, mark allocation and "
            "phrasing, but DO NOT copy any question word-for-word — write fresh questions. "
            if grounded
            else "There is little source material on file, so write general practice questions on "
            "this course's typical topics. "
        )
        + "Return number, text, marks, and difficulty (easy/medium/hard); aim for a spread of "
        "difficulties and realistic marks."
    )
    content = instructions + (f"\n\nMaterial:\n{context}" if grounded else "")
    messages: list[dict[str, Any]] = [{"role": "user", "content": content}]
    result = await brain.reason(messages, response_model=GeneratedPaper, role="default")

    created: list[Question] = []
    for index, item in enumerate((q for q in result.questions if q.text.strip()), start=1):
        if len(created) >= count:
            break
        created.append(
            Question(
                user_id=user_id,
                document_id=None,
                course_id=course_id,
                number=(item.number.strip() or str(index))[:32],
                text=item.text.strip(),
                marks=item.marks,
                difficulty=item.difficulty,
                generated=True,
                verified_by_user=False,
            )
        )
    for question in created:
        session.add(question)
    await session.flush()
    return created, grounded
