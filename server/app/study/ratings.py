"""Topic mastery ratings (Elo), gated behind a minimum number of verified attempts.

Each verified attempt is scored as a match against a fixed baseline "average
question": a correct answer nudges the topic rating up, a wrong one down. The
ratings are only *exposed* once the user has enough verified attempts (V3), so a
thin, noisy sample never drives a confident-looking number.
"""

from __future__ import annotations

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Attempt, Question, Topic, TopicRating
from app.study.schemas import TopicRatingOut, TopicRatingsResponse

RATINGS_MIN_VERIFIED_ATTEMPTS = 100
_BASELINE = 1500.0
_START = 1500.0
_K = 32.0


def _elo(rating: float, is_correct: bool) -> float:
    expected = 1.0 / (1.0 + 10 ** ((_BASELINE - rating) / 400.0))
    return rating + _K * ((1.0 if is_correct else 0.0) - expected)


async def _verified_attempt_count(session: AsyncSession, user_id: str) -> int:
    return (
        await session.execute(
            select(func.count(Attempt.id))
            .join(Question, Question.id == Attempt.question_id)
            .where(Question.user_id == user_id, Question.verified_by_user.is_(True))
        )
    ).scalar_one()


async def update_topic_rating(
    session: AsyncSession, user_id: str, question_id: str, *, is_correct: bool
) -> TopicRating | None:
    """Advance the topic rating for a verified, topic-tagged question. No-op otherwise."""
    question = await session.get(Question, question_id)
    if (
        question is None
        or question.user_id != user_id
        or not question.verified_by_user
        or question.topic_id is None
    ):
        return None

    rating = (
        await session.execute(
            select(TopicRating).where(
                TopicRating.user_id == user_id, TopicRating.topic_id == question.topic_id
            )
        )
    ).scalar_one_or_none()
    if rating is None:
        rating = TopicRating(user_id=user_id, topic_id=question.topic_id, rating=_START, matches=0)
        session.add(rating)
    rating.rating = _elo(rating.rating, is_correct)
    rating.matches += 1
    await session.flush()
    return rating


async def get_topic_ratings(session: AsyncSession, user_id: str) -> TopicRatingsResponse:
    verified_attempts = await _verified_attempt_count(session, user_id)
    if verified_attempts < RATINGS_MIN_VERIFIED_ATTEMPTS:
        return TopicRatingsResponse(
            locked=True,
            verified_attempts=verified_attempts,
            needed=RATINGS_MIN_VERIFIED_ATTEMPTS,
            ratings=[],
        )
    rows = (
        await session.execute(
            select(TopicRating, Topic)
            .join(Topic, Topic.id == TopicRating.topic_id)
            .where(TopicRating.user_id == user_id)
            .order_by(TopicRating.rating.desc())
        )
    ).all()
    return TopicRatingsResponse(
        locked=False,
        verified_attempts=verified_attempts,
        needed=RATINGS_MIN_VERIFIED_ATTEMPTS,
        ratings=[
            TopicRatingOut(
                topic_id=rating.topic_id,
                topic_name=topic.name,
                rating=round(rating.rating, 1),
                matches=rating.matches,
            )
            for rating, topic in rows
        ],
    )
