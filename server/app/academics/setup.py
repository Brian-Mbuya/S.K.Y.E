"""Manual semester entry: profile, semester, units, timetable, assessments.

Phase 2. Deliberately typed by hand before any AI import exists — typing one
semester once is faster than building an importer to avoid typing it once, and
it produces the ground truth the importer will later be checked against.

Everything here is deterministic CRUD. No model calls, no extraction.
"""

from __future__ import annotations

from datetime import date, time
from typing import Annotated
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel, Field, field_validator, model_validator
from sqlalchemy import delete, select, update
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.models import Assessment, Course, Profile, Semester, TimetableEvent

router = APIRouter(prefix="/academics", tags=["academics-setup"])

ASSESSMENT_KINDS = ("cat", "assignment", "exam", "project")

UserId = Annotated[str, Depends(get_current_user_id)]
Db = Annotated[AsyncSession, Depends(get_session)]


def _validate_tz(value: str) -> str:
    try:
        ZoneInfo(value)
    except (ZoneInfoNotFoundError, ValueError) as exc:
        raise ValueError("Timezone must be a valid IANA name, e.g. Africa/Nairobi") from exc
    return value


# --- profile ---------------------------------------------------------------


class ProfileIn(BaseModel):
    tz: str = Field(max_length=64)
    display_name: str | None = Field(default=None, max_length=255)

    _check_tz = field_validator("tz")(staticmethod(_validate_tz))


class ProfileOut(BaseModel):
    exists: bool
    user_id: str
    tz: str | None = None
    display_name: str | None = None


@router.get("/profile", response_model=ProfileOut)
async def get_profile(user_id: UserId, session: Db) -> ProfileOut:
    """The profile, or `exists: false` so first-run setup knows to ask.

    A missing timezone is reported, never guessed — the reminder window is
    built from it, and a silent default fires every notification at the wrong
    time of day.
    """
    profile = (
        await session.scalars(select(Profile).where(Profile.user_id == user_id))
    ).one_or_none()
    if profile is None:
        return ProfileOut(exists=False, user_id=user_id)
    return ProfileOut(
        exists=True, user_id=user_id, tz=profile.tz, display_name=profile.display_name
    )


@router.put("/profile", response_model=ProfileOut)
async def upsert_profile(body: ProfileIn, user_id: UserId, session: Db) -> ProfileOut:
    profile = (
        await session.scalars(select(Profile).where(Profile.user_id == user_id))
    ).one_or_none()
    if profile is None:
        profile = Profile(user_id=user_id)
        session.add(profile)
    profile.tz = body.tz
    if body.display_name is not None:
        profile.display_name = body.display_name
    await session.commit()
    return ProfileOut(
        exists=True, user_id=user_id, tz=profile.tz, display_name=profile.display_name
    )


# --- semester --------------------------------------------------------------


class SemesterIn(BaseModel):
    label: str = Field(min_length=1, max_length=128)
    starts_on: date | None = None
    ends_on: date | None = None
    is_current: bool = True

    @field_validator("label")
    @classmethod
    def tidy(cls, value: str) -> str:
        return " ".join(value.strip().split())

    @model_validator(mode="after")
    def check_order(self) -> SemesterIn:
        if self.starts_on and self.ends_on and self.ends_on < self.starts_on:
            raise ValueError("ends_on must not be before starts_on")
        return self


class SemesterOut(BaseModel):
    id: str
    label: str
    starts_on: date | None
    ends_on: date | None
    is_current: bool


def _semester_out(row: Semester) -> SemesterOut:
    return SemesterOut(
        id=row.id,
        label=row.label,
        starts_on=row.starts_on,
        ends_on=row.ends_on,
        is_current=row.is_current,
    )


async def _make_current(session: AsyncSession, user_id: str, semester_id: str) -> None:
    """Exactly one current semester. Enforced here rather than by convention."""
    await session.execute(
        update(Semester)
        .where(Semester.user_id == user_id, Semester.id != semester_id)
        .values(is_current=False)
    )


@router.get("/semesters", response_model=list[SemesterOut])
async def list_semesters(user_id: UserId, session: Db) -> list[SemesterOut]:
    rows = (
        await session.scalars(
            select(Semester)
            .where(Semester.user_id == user_id)
            .order_by(Semester.is_current.desc(), Semester.label)
        )
    ).all()
    return [_semester_out(row) for row in rows]


@router.post("/semesters", response_model=SemesterOut, status_code=status.HTTP_201_CREATED)
async def create_semester(body: SemesterIn, user_id: UserId, session: Db) -> SemesterOut:
    """Create, or update the one with this label. Re-submitting is not an error —
    setup gets retried, and a duplicate-label 409 helps nobody."""
    row = (
        await session.scalars(
            select(Semester).where(Semester.user_id == user_id, Semester.label == body.label)
        )
    ).one_or_none()
    if row is None:
        row = Semester(user_id=user_id, label=body.label)
        session.add(row)
        await session.flush()
    row.starts_on = body.starts_on
    row.ends_on = body.ends_on
    row.is_current = body.is_current
    if body.is_current:
        await _make_current(session, user_id, row.id)
    await session.commit()
    return _semester_out(row)


@router.post("/semesters/{semester_id}/current", response_model=SemesterOut)
async def set_current_semester(semester_id: str, user_id: UserId, session: Db) -> SemesterOut:
    row = await _owned(session, Semester, semester_id, user_id)
    row.is_current = True
    await _make_current(session, user_id, row.id)
    await session.commit()
    return _semester_out(row)


async def _current_semester_label(session: AsyncSession, user_id: str) -> str | None:
    return (
        await session.scalars(
            select(Semester.label).where(Semester.user_id == user_id, Semester.is_current.is_(True))
        )
    ).one_or_none()


# --- ownership helper ------------------------------------------------------


async def _owned[Owned: (Assessment, Course, Semester, TimetableEvent)](
    session: AsyncSession, model: type[Owned], row_id: str, user_id: str
) -> Owned:
    """Fetch a row or 404. Another user's row is "not found", never a 403 —
    a 403 confirms the id exists."""
    row: Owned | None = await session.get(model, row_id)
    if row is None or row.user_id != user_id:
        raise HTTPException(status.HTTP_404_NOT_FOUND, f"{model.__name__} not found")
    return row


# --- units (courses) -------------------------------------------------------


class CourseIn(BaseModel):
    code: str = Field(min_length=1, max_length=64)
    title: str = Field(default="", max_length=500)
    semester: str | None = Field(default=None, max_length=128)
    credit_hours: float | None = Field(default=None, gt=0, le=30)
    lecturer: str | None = Field(default=None, max_length=255)

    @field_validator("code")
    @classmethod
    def normalize_code(cls, value: str) -> str:
        return " ".join(value.strip().upper().split())


class CoursePatch(BaseModel):
    code: str | None = Field(default=None, min_length=1, max_length=64)
    title: str | None = Field(default=None, max_length=500)
    semester: str | None = Field(default=None, max_length=128)
    credit_hours: float | None = Field(default=None, gt=0, le=30)
    lecturer: str | None = Field(default=None, max_length=255)


class CourseOut(BaseModel):
    id: str
    code: str
    title: str
    semester: str
    credit_hours: float | None
    lecturer: str | None


def _course_out(row: Course) -> CourseOut:
    return CourseOut(
        id=row.id,
        code=row.code,
        title=row.title,
        semester=row.semester,
        credit_hours=row.credit_hours,
        lecturer=row.lecturer,
    )


@router.get("/courses", response_model=list[CourseOut])
async def list_courses(
    user_id: UserId, session: Db, semester: str | None = None
) -> list[CourseOut]:
    stmt = select(Course).where(Course.user_id == user_id)
    if semester:
        stmt = stmt.where(Course.semester == semester)
    rows = (await session.scalars(stmt.order_by(Course.code))).all()
    return [_course_out(row) for row in rows]


@router.post("/courses", response_model=CourseOut, status_code=status.HTTP_201_CREATED)
async def create_course(body: CourseIn, user_id: UserId, session: Db) -> CourseOut:
    """Semester defaults to the current one, so adding a unit is code + title."""
    semester = body.semester or await _current_semester_label(session, user_id)
    if not semester:
        raise HTTPException(
            status.HTTP_409_CONFLICT,
            "No current semester. Create one first, or pass `semester` explicitly.",
        )
    row = Course(
        user_id=user_id,
        code=body.code,
        title=body.title or body.code,
        semester=semester,
        credit_hours=body.credit_hours,
        lecturer=body.lecturer,
    )
    session.add(row)
    try:
        await session.commit()
    except IntegrityError as exc:
        await session.rollback()
        raise HTTPException(
            status.HTTP_409_CONFLICT, f"{body.code} already exists in {semester}."
        ) from exc
    return _course_out(row)


@router.patch("/courses/{course_id}", response_model=CourseOut)
async def update_course(
    course_id: str, body: CoursePatch, user_id: UserId, session: Db
) -> CourseOut:
    row = await _owned(session, Course, course_id, user_id)
    for field, value in body.model_dump(exclude_unset=True).items():
        setattr(row, field, value)
    await session.commit()
    return _course_out(row)


@router.delete("/courses/{course_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_course(course_id: str, user_id: UserId, session: Db) -> None:
    """Deleting a unit takes its timetable slots and assessments with it —
    the FKs cascade, but SQLite needs them removed explicitly."""
    row = await _owned(session, Course, course_id, user_id)
    await session.execute(delete(TimetableEvent).where(TimetableEvent.course_id == row.id))
    await session.execute(delete(Assessment).where(Assessment.course_id == row.id))
    await session.delete(row)
    await session.commit()


# --- timetable -------------------------------------------------------------


class TimetableIn(BaseModel):
    course_id: str
    weekdays: list[int] = Field(min_length=1, max_length=7)
    start_time: time
    end_time: time
    venue: str | None = Field(default=None, max_length=255)
    tz: str | None = Field(default=None, max_length=64)

    @field_validator("weekdays")
    @classmethod
    def unique_weekdays(cls, value: list[int]) -> list[int]:
        if any(day < 0 or day > 6 for day in value):
            raise ValueError("weekday must be 0 (Monday) to 6 (Sunday)")
        return sorted(set(value))

    @field_validator("tz")
    @classmethod
    def check_tz(cls, value: str | None) -> str | None:
        return None if value is None else _validate_tz(value)

    @model_validator(mode="after")
    def check_order(self) -> TimetableIn:
        if self.end_time <= self.start_time:
            raise ValueError("end_time must be later than start_time")
        return self


class TimetablePatch(BaseModel):
    weekday: int | None = Field(default=None, ge=0, le=6)
    start_time: time | None = None
    end_time: time | None = None
    venue: str | None = Field(default=None, max_length=255)
    tz: str | None = Field(default=None, max_length=64)

    @field_validator("tz")
    @classmethod
    def check_tz(cls, value: str | None) -> str | None:
        return None if value is None else _validate_tz(value)


class TimetableOut(BaseModel):
    id: str
    course_id: str
    course_code: str
    course_title: str
    weekday: int
    start_time: time
    end_time: time
    venue: str | None
    tz: str


def _timetable_out(row: TimetableEvent, course: Course) -> TimetableOut:
    return TimetableOut(
        id=row.id,
        course_id=course.id,
        course_code=course.code,
        course_title=course.title,
        weekday=row.weekday,
        start_time=row.start_time,
        end_time=row.end_time,
        venue=row.venue,
        tz=row.tz,
    )


@router.get("/timetable", response_model=list[TimetableOut])
async def list_timetable(user_id: UserId, session: Db) -> list[TimetableOut]:
    rows = (
        await session.execute(
            select(TimetableEvent, Course)
            .join(Course, Course.id == TimetableEvent.course_id)
            .where(TimetableEvent.user_id == user_id)
            .order_by(TimetableEvent.weekday, TimetableEvent.start_time)
        )
    ).all()
    return [_timetable_out(event, course) for event, course in rows]


@router.post("/timetable", response_model=list[TimetableOut], status_code=status.HTTP_201_CREATED)
async def create_timetable_slots(
    body: TimetableIn, user_id: UserId, session: Db
) -> list[TimetableOut]:
    """One slot per weekday in the request.

    Recurrence for a university timetable is "weekly, on these days", so a
    Mon/Wed/Fri lecture is one submission rather than three. This is the whole
    point of the entry flow: fewer taps for the shape that actually occurs.
    """
    course = await _owned(session, Course, body.course_id, user_id)
    profile_tz = (
        await session.scalars(select(Profile.tz).where(Profile.user_id == user_id))
    ).one_or_none()
    tz = body.tz or profile_tz or "Africa/Nairobi"

    created: list[TimetableEvent] = []
    for weekday in body.weekdays:
        clash = (
            await session.scalars(
                select(TimetableEvent).where(
                    TimetableEvent.user_id == user_id,
                    TimetableEvent.course_id == course.id,
                    TimetableEvent.weekday == weekday,
                    TimetableEvent.start_time == body.start_time,
                )
            )
        ).one_or_none()
        if clash is not None:
            # Re-submitting the same slot is a no-op, not a duplicate alarm.
            created.append(clash)
            continue
        event = TimetableEvent(
            user_id=user_id,
            course_id=course.id,
            weekday=weekday,
            start_time=body.start_time,
            end_time=body.end_time,
            venue=body.venue,
            tz=tz,
        )
        session.add(event)
        created.append(event)
    await session.commit()
    return [_timetable_out(event, course) for event in created]


@router.patch("/timetable/{event_id}", response_model=TimetableOut)
async def update_timetable_slot(
    event_id: str, body: TimetablePatch, user_id: UserId, session: Db
) -> TimetableOut:
    row = await _owned(session, TimetableEvent, event_id, user_id)
    changes = body.model_dump(exclude_unset=True)
    for field, value in changes.items():
        setattr(row, field, value)
    if row.end_time <= row.start_time:
        raise HTTPException(422, "end_time must be later than start_time")
    await session.commit()
    course = await session.get(Course, row.course_id)
    assert course is not None
    return _timetable_out(row, course)


@router.delete("/timetable/{event_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_timetable_slot(event_id: str, user_id: UserId, session: Db) -> None:
    row = await _owned(session, TimetableEvent, event_id, user_id)
    await session.delete(row)
    await session.commit()


# --- assessments -----------------------------------------------------------


class AssessmentIn(BaseModel):
    course_id: str
    kind: str = Field(max_length=128)
    title: str | None = Field(default=None, max_length=500)
    assessment_date: date
    due_time: time | None = None
    weight: float | None = Field(default=None, gt=0, le=100)
    notes: str | None = None

    @field_validator("kind")
    @classmethod
    def known_kind(cls, value: str) -> str:
        tidied = value.strip().lower()
        if tidied not in ASSESSMENT_KINDS:
            raise ValueError(f"kind must be one of {', '.join(ASSESSMENT_KINDS)}")
        return tidied


class AssessmentPatch(BaseModel):
    kind: str | None = Field(default=None, max_length=128)
    title: str | None = Field(default=None, max_length=500)
    assessment_date: date | None = None
    due_time: time | None = None
    weight: float | None = Field(default=None, gt=0, le=100)
    notes: str | None = None

    @field_validator("kind")
    @classmethod
    def known_kind(cls, value: str | None) -> str | None:
        if value is None:
            return None
        tidied = value.strip().lower()
        if tidied not in ASSESSMENT_KINDS:
            raise ValueError(f"kind must be one of {', '.join(ASSESSMENT_KINDS)}")
        return tidied


class AssessmentOut(BaseModel):
    id: str
    course_id: str
    course_code: str
    kind: str
    title: str | None
    assessment_date: date
    due_time: time | None
    weight: float | None
    notes: str | None


def _assessment_out(row: Assessment, course: Course) -> AssessmentOut:
    return AssessmentOut(
        id=row.id,
        course_id=course.id,
        course_code=course.code,
        kind=row.kind,
        title=row.title,
        assessment_date=row.assessment_date,
        due_time=row.due_time,
        weight=row.weight,
        notes=row.notes,
    )


@router.get("/assessments", response_model=list[AssessmentOut])
async def list_assessments(user_id: UserId, session: Db) -> list[AssessmentOut]:
    rows = (
        await session.execute(
            select(Assessment, Course)
            .join(Course, Course.id == Assessment.course_id)
            .where(Assessment.user_id == user_id)
            .order_by(Assessment.assessment_date)
        )
    ).all()
    return [_assessment_out(item, course) for item, course in rows]


@router.post("/assessments", response_model=AssessmentOut, status_code=status.HTTP_201_CREATED)
async def create_assessment(body: AssessmentIn, user_id: UserId, session: Db) -> AssessmentOut:
    course = await _owned(session, Course, body.course_id, user_id)
    row = Assessment(
        user_id=user_id,
        course_id=course.id,
        kind=body.kind,
        title=body.title,
        assessment_date=body.assessment_date,
        due_time=body.due_time,
        weight=body.weight,
        notes=body.notes,
    )
    session.add(row)
    await session.commit()
    return _assessment_out(row, course)


@router.patch("/assessments/{assessment_id}", response_model=AssessmentOut)
async def update_assessment(
    assessment_id: str, body: AssessmentPatch, user_id: UserId, session: Db
) -> AssessmentOut:
    row = await _owned(session, Assessment, assessment_id, user_id)
    for field, value in body.model_dump(exclude_unset=True).items():
        setattr(row, field, value)
    await session.commit()
    course = await session.get(Course, row.course_id)
    assert course is not None
    return _assessment_out(row, course)


@router.delete("/assessments/{assessment_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_assessment(assessment_id: str, user_id: UserId, session: Db) -> None:
    row = await _owned(session, Assessment, assessment_id, user_id)
    await session.delete(row)
    await session.commit()
