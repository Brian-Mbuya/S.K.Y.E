"""Wire types for the planner."""

from __future__ import annotations

from datetime import date as date_cls
from datetime import datetime
from typing import Any

from pydantic import BaseModel, Field


class StudyTaskCreate(BaseModel):
    title: str
    kind: str = "revision"
    estimated_minutes: int = 60
    course_id: str | None = None
    topic_id: str | None = None
    assessment_id: str | None = None
    due_at: datetime | None = None


class StudyTaskOut(BaseModel):
    id: str
    title: str
    kind: str
    status: str
    estimated_minutes: int
    remaining_minutes: int
    course_id: str | None = None
    topic_id: str | None = None
    due_at: datetime | None = None


class PlanItemOut(BaseModel):
    id: str
    title: str
    kind: str
    start_at: datetime
    end_at: datetime
    minutes: int
    status: str
    locked: bool
    priority_score: float
    reasons: list[str] = Field(default_factory=list)
    components: dict[str, float] = Field(default_factory=dict)
    task_id: str | None = None
    course_id: str | None = None
    topic_id: str | None = None


class PlanOut(BaseModel):
    """A day's plan, plus what the planner had to work with.

    ``unscheduled`` is not a failure — it is the honest statement that the day
    did not have room, which is the number worth acting on.
    """

    plan_date: date_cls
    timezone: str
    generated_at: datetime | None = None
    weights_version: str
    free_minutes: int
    scheduled_minutes: int
    items: list[PlanItemOut] = Field(default_factory=list)
    unscheduled: list[dict[str, Any]] = Field(default_factory=list)


class SessionFeedback(BaseModel):
    """What actually happened in a block.

    ``outcome`` is completed / partial / skipped. A skip is recorded, not
    punished: it lowers confidence in that slot and nothing else.
    """

    outcome: str = "completed"
    actual_minutes: int = 0
    difficulty: int | None = None
    reflection: str | None = None


class SessionOut(BaseModel):
    id: str
    plan_item_id: str | None
    outcome: str
    planned_minutes: int
    actual_minutes: int
    difficulty: int | None = None


class TodayFocus(BaseModel):
    """The focus strip of the Full Today screen. Renders without any LLM call."""

    plan_date: date_cls
    items: list[PlanItemOut] = Field(default_factory=list)
    free_minutes: int = 0
    scheduled_minutes: int = 0
    reviews_due: int = 0
    generated_at: datetime | None = None
