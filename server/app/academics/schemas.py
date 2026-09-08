"""Pydantic contracts for academic calculations and timetable imports."""

from datetime import date, time
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from pydantic import BaseModel, Field, field_validator, model_validator


class GradeTarget(BaseModel):
    target_grade: float
    required_score_on_remaining: float | None
    possible: bool


class GradeSummary(BaseModel):
    course_id: str
    current_weighted_average: float | None
    weight_assessed: float
    weight_remaining: float
    grade_points_earned: float
    targets: list[GradeTarget]


class ExtractedTimetablePayload(BaseModel):
    """Flat provider contract; the JSON payload is validated by Jarvis afterwards."""

    rows_json: str


class TimetableRow(BaseModel):
    course_code: str = Field(min_length=1, max_length=64)
    course_title: str = Field(default="", max_length=500)
    semester: str = Field(default="Unspecified", min_length=1, max_length=128)
    lecturer: str = Field(default="", max_length=255)
    weekday: int = Field(ge=0, le=6, description="Monday is 0; Sunday is 6")
    start_time: time
    end_time: time
    venue: str = Field(default="", max_length=255)
    tz: str = Field(default="Africa/Nairobi", max_length=64)

    @field_validator("course_code")
    @classmethod
    def normalize_code(cls, value: str) -> str:
        return " ".join(value.strip().upper().split())

    @field_validator("tz")
    @classmethod
    def validate_timezone(cls, value: str) -> str:
        try:
            ZoneInfo(value)
        except ZoneInfoNotFoundError as exc:
            raise ValueError("Timezone must be a valid IANA name") from exc
        return value

    @model_validator(mode="after")
    def validate_time_order(self) -> "TimetableRow":
        if self.end_time <= self.start_time:
            raise ValueError("end_time must be later than start_time")
        return self


class TimetablePreview(BaseModel):
    rows: list[TimetableRow] = Field(min_length=1, max_length=100)


class TimetablePreviewRequest(BaseModel):
    text: str = Field(min_length=3, max_length=50_000)


class TimetablePreviewResponse(BaseModel):
    rows: list[TimetableRow]
    preview_token: str


class TimetableConfirmRequest(BaseModel):
    event_id: str = Field(min_length=8, max_length=80, pattern=r"^[A-Za-z0-9_-]+$")
    preview_token: str = Field(min_length=20)


class TimetableConfirmResponse(BaseModel):
    imported: int
    event_ids: list[str]
    duplicate: bool = False


class DeadlineItem(BaseModel):
    assessment_id: str
    course_id: str
    course_code: str
    course_title: str
    kind: str
    weight: float
    assessment_date: date


class TodayOverview(BaseModel):
    """Deterministic data for the Today dashboard. None/empty means unknown —
    the UI must not invent a value."""

    next_class: dict[str, Any] | None = None
    today_classes: list[dict[str, Any]] = Field(default_factory=list)
    deadlines: list[dict[str, Any]] = Field(default_factory=list)
    # Today's focus, from the deterministic planner. Empty when no plan has been
    # built — which the UI must show as "no plan yet", never as "nothing to do".
    focus: list[dict[str, Any]] = Field(default_factory=list)
    reviews_due: int = 0
    free_minutes: int = 0
    scheduled_minutes: int = 0


class UnitCard(BaseModel):
    """One unit (course) card for the Study home, with real counts."""

    id: str
    code: str
    title: str
    semester: str
    next_class: dict[str, Any] | None = None
    materials_count: int = 0
    questions_count: int = 0
    verified_questions: int = 0
    attempts: int = 0
    accuracy: float | None = None  # None until there are attempts
