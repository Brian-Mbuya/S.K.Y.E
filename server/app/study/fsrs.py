"""Spaced-repetition scheduling with py-fsrs (default parameters, per V3).

Each attempt maps to an FSRS rating (correct → Good, incorrect → Again) and
advances the question's review card, which sets the next ``due_at``.
"""

from __future__ import annotations

from fsrs import Card, Rating, Scheduler
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Question, ReviewState

# Default-parameter scheduler; FSRS optimisation of per-user weights is future work.
_SCHEDULER = Scheduler()


async def schedule_review(
    session: AsyncSession, user_id: str, question_id: str, *, is_correct: bool
) -> ReviewState | None:
    """Advance (or create) the FSRS review state for a question after an attempt."""
    question = await session.get(Question, question_id)
    if question is None or question.user_id != user_id:
        return None

    state = (
        await session.execute(
            select(ReviewState).where(
                ReviewState.user_id == user_id, ReviewState.question_id == question_id
            )
        )
    ).scalar_one_or_none()

    card = Card.from_json(state.card_json) if state is not None else Card()
    rating = Rating.Good if is_correct else Rating.Again
    card, _ = _SCHEDULER.review_card(card, rating)

    if state is None:
        state = ReviewState(user_id=user_id, question_id=question_id, reps=0)
        session.add(state)
    state.card_json = card.to_json()
    state.due_at = card.due
    state.stability = float(card.stability or 0.0)
    state.difficulty = float(card.difficulty or 0.0)
    state.reps += 1
    await session.flush()
    return state
