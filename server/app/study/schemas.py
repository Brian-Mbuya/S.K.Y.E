"""Schemas for attempts, analytics, and (M7) scheduling."""

from __future__ import annotations

from datetime import datetime

from pydantic import BaseModel, Field


class AttemptCreate(BaseModel):
    is_correct: bool
    confidence: int | None = Field(default=None, ge=1, le=5)


class AttemptOut(BaseModel):
    id: str
    question_id: str
    is_correct: bool
    confidence: int | None = None
    created_at: datetime


class WeakQuestion(BaseModel):
    question_id: str
    text: str
    attempts: int
    correct: int
    accuracy: float


class AnalyticsSummary(BaseModel):
    verified_questions: int
    attempted_questions: int
    total_attempts: int
    correct: int
    accuracy: float


class DueReview(BaseModel):
    question_id: str
    text: str
    due_at: datetime
    stability: float
    difficulty: float


class StudyBlock(BaseModel):
    start: datetime
    end: datetime
    question_ids: list[str]


class StudyPlan(BaseModel):
    blocks: list[StudyBlock]
    unscheduled: int


class FreeSlot(BaseModel):
    start: datetime
    end: datetime


class StudyPlanRequest(BaseModel):
    free_slots: list[FreeSlot]
    minutes_per_question: int = Field(default=5, ge=1, le=120)


class TopicRatingOut(BaseModel):
    topic_id: str
    topic_name: str
    rating: float
    matches: int


class TopicRatingsResponse(BaseModel):
    locked: bool
    verified_attempts: int
    needed: int
    ratings: list[TopicRatingOut]
