"""Authenticated attempt-recording and analytics endpoints."""

from __future__ import annotations

from datetime import UTC, datetime

from fastapi import APIRouter, Depends, HTTPException, status
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.study.blocker import build_study_plan
from app.study.fsrs import schedule_review
from app.study.ratings import get_topic_ratings, update_topic_rating
from app.study.schemas import (
    AnalyticsSummary,
    AttemptCreate,
    AttemptOut,
    DueReview,
    StudyPlan,
    StudyPlanRequest,
    TopicRatingsResponse,
    WeakQuestion,
)
from app.study.service import analytics_summary, due_reviews, record_attempt, weak_questions

router = APIRouter(tags=["study"])


@router.post("/questions/{question_id}/attempts", response_model=AttemptOut)
async def create_attempt(
    question_id: str,
    body: AttemptCreate,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> AttemptOut:
    attempt = await record_attempt(
        session,
        user_id=user_id,
        question_id=question_id,
        is_correct=body.is_correct,
        confidence=body.confidence,
    )
    if attempt is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Question not found.")
    # Advance the spaced-repetition schedule and (for verified, topic-tagged
    # questions) the topic mastery rating.
    await schedule_review(session, user_id, question_id, is_correct=body.is_correct)
    await update_topic_rating(session, user_id, question_id, is_correct=body.is_correct)
    await session.commit()
    return AttemptOut(
        id=attempt.id,
        question_id=attempt.question_id,
        is_correct=attempt.is_correct,
        confidence=attempt.confidence,
        created_at=attempt.created_at,
    )


@router.get("/analytics/summary", response_model=AnalyticsSummary)
async def get_analytics_summary(
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> AnalyticsSummary:
    return await analytics_summary(session, user_id)


@router.get("/analytics/weak-questions", response_model=list[WeakQuestion])
async def get_weak_questions(
    limit: int = 10,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> list[WeakQuestion]:
    return await weak_questions(session, user_id, limit=max(1, min(limit, 50)))


@router.get("/study/due", response_model=list[DueReview])
async def get_due_reviews(
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> list[DueReview]:
    return await due_reviews(session, user_id, now=datetime.now(UTC))


@router.post("/study/plan", response_model=StudyPlan)
async def make_study_plan(
    request: StudyPlanRequest,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> StudyPlan:
    reviews = await due_reviews(session, user_id, now=datetime.now(UTC))
    slots = [(slot.start, slot.end) for slot in request.free_slots]
    return build_study_plan(reviews, slots, minutes_per_question=request.minutes_per_question)


@router.get("/analytics/topic-ratings", response_model=TopicRatingsResponse)
async def get_ratings(
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> TopicRatingsResponse:
    return await get_topic_ratings(session, user_id)
