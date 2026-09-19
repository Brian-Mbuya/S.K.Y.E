"""Authenticated endpoints: extract questions from a document, then correct them.

Extraction writes unverified rows. The correction endpoints (PATCH / verify) flip
``verified_by_user`` — the gate that lets a question count toward analytics later.
"""

from __future__ import annotations

from fastapi import APIRouter, Depends, HTTPException, status
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.brain.model_config import brain_unavailable, build_brain
from app.config import Settings, get_settings
from app.db import get_session
from app.models import Document, Question
from app.questions.schemas import ExtractResponse, QuestionOut, QuestionUpdate
from app.questions.service import extract_questions

router = APIRouter(tags=["questions"])


def _to_out(question: Question) -> QuestionOut:
    return QuestionOut(
        id=question.id,
        document_id=question.document_id,
        number=question.number,
        text=question.text,
        marks=question.marks,
        page_no=question.page_no,
        verified_by_user=question.verified_by_user,
        created_at=question.created_at,
    )


async def _owned_document(session: AsyncSession, document_id: str, user_id: str) -> Document:
    doc = await session.get(Document, document_id)
    if doc is None or doc.user_id != user_id:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Document not found.")
    return doc


async def _owned_question(session: AsyncSession, question_id: str, user_id: str) -> Question:
    question = await session.get(Question, question_id)
    if question is None or question.user_id != user_id:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Question not found.")
    return question


@router.post("/documents/{document_id}/questions/extract", response_model=ExtractResponse)
async def extract_document_questions(
    document_id: str,
    user_id: str = Depends(get_current_user_id),
    settings: Settings = Depends(get_settings),
    session: AsyncSession = Depends(get_session),
) -> ExtractResponse:
    doc = await _owned_document(session, document_id, user_id)
    if doc.ocr_status != "done":
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail="Document is not finished processing yet.",
        )
    if (blocked := await brain_unavailable(session, settings, role="extraction")) is not None:
        raise HTTPException(status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail=blocked)
    brain = await build_brain(session, settings)
    created = await extract_questions(session, doc, brain=brain)
    await session.commit()
    return ExtractResponse(
        document_id=document_id,
        extracted=len(created),
        questions=[_to_out(q) for q in created],
    )


@router.get("/documents/{document_id}/questions", response_model=list[QuestionOut])
async def list_document_questions(
    document_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> list[QuestionOut]:
    await _owned_document(session, document_id, user_id)
    rows = (
        (
            await session.execute(
                select(Question)
                .where(Question.document_id == document_id)
                .order_by(Question.number, Question.created_at)
            )
        )
        .scalars()
        .all()
    )
    return [_to_out(q) for q in rows]


@router.patch("/questions/{question_id}", response_model=QuestionOut)
async def correct_question(
    question_id: str,
    update: QuestionUpdate,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> QuestionOut:
    question = await _owned_question(session, question_id, user_id)
    if update.number is not None:
        question.number = update.number.strip()[:32]
    if update.text is not None:
        question.text = update.text.strip()
    if update.marks is not None:
        question.marks = update.marks
    # A human touched it: it now counts.
    question.verified_by_user = True
    await session.commit()
    return _to_out(question)


@router.post("/questions/{question_id}/verify", response_model=QuestionOut)
async def verify_question(
    question_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> QuestionOut:
    question = await _owned_question(session, question_id, user_id)
    question.verified_by_user = True
    await session.commit()
    return _to_out(question)


@router.delete("/questions/{question_id}")
async def delete_question(
    question_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> dict[str, str]:
    question = await _owned_question(session, question_id, user_id)
    await session.delete(question)
    await session.commit()
    return {"deleted": question_id}
