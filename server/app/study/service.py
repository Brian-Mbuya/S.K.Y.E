"""Attempts and analytics.

Analytics deliberately aggregate only over questions the user has verified
(``verified_by_user``) — the V3 data-integrity rule: never compute performance
signals from unverified, machine-extracted text.
"""

from __future__ import annotations

from datetime import datetime

from sqlalchemy import Select, case, func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Attempt, Question, ReviewState
from app.study.schemas import AnalyticsSummary, DueReview, WeakQuestion


async def record_attempt(
    session: AsyncSession,
    *,
    user_id: str,
    question_id: str,
    is_correct: bool,
    confidence: int | None,
) -> Attempt | None:
    """Record an attempt, or return None if the question isn't the user's."""
    question = await session.get(Question, question_id)
    if question is None or question.user_id != user_id:
        return None
    attempt = Attempt(
        user_id=user_id,
        question_id=question_id,
        is_correct=is_correct,
        confidence=confidence,
    )
    session.add(attempt)
    await session.flush()
    return attempt


def _verified_attempts(user_id: str) -> Select[tuple[int, int]]:
    """count(attempts), sum(correct) over the user's verified questions."""
    return (
        select(
            func.count(Attempt.id),
            func.coalesce(func.sum(case((Attempt.is_correct, 1), else_=0)), 0),
        )
        .join(Question, Question.id == Attempt.question_id)
        .where(Question.user_id == user_id, Question.verified_by_user.is_(True))
    )


async def analytics_summary(session: AsyncSession, user_id: str) -> AnalyticsSummary:
    verified = (
        await session.execute(
            select(func.count(Question.id)).where(
                Question.user_id == user_id, Question.verified_by_user.is_(True)
            )
        )
    ).scalar_one()

    attempted = (
        await session.execute(
            select(func.count(func.distinct(Attempt.question_id)))
            .join(Question, Question.id == Attempt.question_id)
            .where(Question.user_id == user_id, Question.verified_by_user.is_(True))
        )
    ).scalar_one()

    total_attempts, correct = (await session.execute(_verified_attempts(user_id))).one()
    accuracy = (correct / total_attempts) if total_attempts else 0.0
    return AnalyticsSummary(
        verified_questions=verified,
        attempted_questions=attempted,
        total_attempts=total_attempts,
        correct=correct,
        accuracy=accuracy,
    )


async def weak_questions(
    session: AsyncSession, user_id: str, *, min_attempts: int = 1, limit: int = 10
) -> list[WeakQuestion]:
    """Verified questions the user gets wrong most, lowest accuracy first."""
    correct_sum = func.coalesce(func.sum(case((Attempt.is_correct, 1), else_=0)), 0)
    attempts_count = func.count(Attempt.id)
    stmt = (
        select(
            Question.id,
            Question.text,
            attempts_count.label("attempts"),
            correct_sum.label("correct"),
        )
        .join(Attempt, Attempt.question_id == Question.id)
        .where(Question.user_id == user_id, Question.verified_by_user.is_(True))
        .group_by(Question.id, Question.text)
        .having(attempts_count >= min_attempts)
        .order_by((correct_sum * 1.0 / attempts_count).asc(), attempts_count.desc())
        .limit(limit)
    )
    rows = (await session.execute(stmt)).all()
    return [
        WeakQuestion(
            question_id=row.id,
            text=row.text,
            attempts=row.attempts,
            correct=row.correct,
            accuracy=(row.correct / row.attempts) if row.attempts else 0.0,
        )
        for row in rows
    ]


async def due_reviews(
    session: AsyncSession, user_id: str, *, now: datetime, limit: int = 100
) -> list[DueReview]:
    """Verified questions whose FSRS review is due at or before ``now``."""
    stmt = (
        select(ReviewState, Question)
        .join(Question, Question.id == ReviewState.question_id)
        .where(
            ReviewState.user_id == user_id,
            ReviewState.due_at <= now,
            Question.verified_by_user.is_(True),
        )
        .order_by(ReviewState.due_at)
        .limit(limit)
    )
    rows = (await session.execute(stmt)).all()
    return [
        DueReview(
            question_id=question.id,
            text=question.text,
            due_at=state.due_at,
            stability=state.stability,
            difficulty=state.difficulty,
        )
        for state, question in rows
    ]
