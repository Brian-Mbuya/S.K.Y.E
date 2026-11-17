"""Manual semester entry: profile, semester, units, timetable, assessments.

The HTTP surface for Setup, the manual editor. Every handler is a thin wrapper
over :mod:`app.academics.setup_service` — the same functions Jarvis's tools
call, so a unit created by chat and a unit created by a form are created by
identical code with identical rules.
"""

from __future__ import annotations

import asyncio
from datetime import date, datetime, time
from typing import Annotated, Any

from fastapi import APIRouter, Depends, File, HTTPException, UploadFile, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics import setup_service as svc
from app.academics.timetable_pdf import parse_timetable_pdf
from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.models import Assessment, Course, Semester, TimetableEvent

router = APIRouter(prefix="/academics", tags=["academics-setup"])

UserId = Annotated[str, Depends(get_current_user_id)]
Db = Annotated[AsyncSession, Depends(get_session)]

_STATUS = {
    svc.NotFound: status.HTTP_404_NOT_FOUND,
    svc.Conflict: status.HTTP_409_CONFLICT,
    svc.Invalid: 422,
    svc.Ambiguous: status.HTTP_409_CONFLICT,
}


def _http(exc: svc.AcademicError) -> HTTPException:
    code = _STATUS.get(type(exc), status.HTTP_400_BAD_REQUEST)
    return HTTPException(code, str(exc))


# --- profile ---------------------------------------------------------------


class ProfileIn(BaseModel):
    tz: str = Field(max_length=64)
    display_name: str | None = Field(default=None, max_length=255)


class ProfileOut(BaseModel):
    exists: bool
    user_id: str
    tz: str | None = None
    display_name: str | None = None


ROUTINE_KEYS = ("gym", "meals", "revision", "morning", "night", "location_rules")


@router.get("/routine")
async def routine(user_id: UserId, session: Db) -> dict[str, Any]:
    """Return explicitly stored routine preferences.

    Empty is the normal state. The server no longer ships or seeds a lifestyle
    routine; the phone must not invent one when this response is empty.
    """
    from app.models import Preference

    rows = (
        await session.execute(
            select(Preference).where(
                Preference.user_id == user_id, Preference.key.like("routine.%")
            )
        )
    ).scalars()
    out: dict[str, Any] = {}
    for row in rows:
        key = row.key.removeprefix("routine.")
        if key in ROUTINE_KEYS:
            out[key] = row.value
    return out


@router.get("/profile", response_model=ProfileOut)
async def get_profile(user_id: UserId, session: Db) -> ProfileOut:
    """The profile, or `exists: false` so first-run setup knows to ask.

    A missing timezone is reported, never guessed — the reminder window is
    built from it, and a silent default fires every notification at the wrong
    time of day.
    """
    profile = await svc.get_profile(session, user_id)
    if profile is None:
        return ProfileOut(exists=False, user_id=user_id)
    return ProfileOut(
        exists=True, user_id=user_id, tz=profile.tz, display_name=profile.display_name
    )


@router.put("/profile", response_model=ProfileOut)
async def upsert_profile(body: ProfileIn, user_id: UserId, session: Db) -> ProfileOut:
    try:
        profile = await svc.upsert_profile(
            session, user_id, tz=body.tz, display_name=body.display_name
        )
    except svc.AcademicError as exc:
        raise _http(exc) from exc
    await session.commit()
    return ProfileOut(
        exists=True, user_id=user_id, tz=profile.tz, display_name=profile.display_name
    )


# --- onboarding state ------------------------------------------------------


class OnboardingOut(BaseModel):
    complete: bool
    next_step: str | None
    has_profile: bool
    has_timezone: bool
    has_semester: bool
    unit_count: int
    slot_count: int
    assessment_count: int


@router.get("/onboarding", response_model=OnboardingOut)
async def get_onboarding(user_id: UserId, session: Db) -> OnboardingOut:
    """What setup still needs, derived from the real rows.

    There is no onboarding table: finishing setup by chat, by form, or by a
    future document import all count identically because all three write the
    same academic rows.
    """
    state = await svc.onboarding_state(session, user_id)
    return OnboardingOut(
        complete=state.complete,
        next_step=state.next_step,
        has_profile=state.has_profile,
        has_timezone=state.has_timezone,
        has_semester=state.has_semester,
        unit_count=state.unit_count,
        slot_count=state.slot_count,
        assessment_count=state.assessment_count,
    )


# --- semester --------------------------------------------------------------


class SemesterIn(BaseModel):
    label: str = Field(min_length=1, max_length=128)
    starts_on: date | None = None
    ends_on: date | None = None
    is_current: bool = True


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


@router.get("/semesters", response_model=list[SemesterOut])
async def list_semesters(user_id: UserId, session: Db) -> list[SemesterOut]:
    return [_semester_out(row) for row in await svc.list_semesters(session, user_id)]


@router.post("/semesters", response_model=SemesterOut, status_code=status.HTTP_201_CREATED)
async def create_semester(body: SemesterIn, user_id: UserId, session: Db) -> SemesterOut:
    try:
        row = await svc.upsert_semester(
            session,
            user_id,
            label=body.label,
            starts_on=body.starts_on,
            ends_on=body.ends_on,
            is_current=body.is_current,
        )
    except svc.AcademicError as exc:
        raise _http(exc) from exc
    await session.commit()
    return _semester_out(row)


@router.post("/semesters/{semester_id}/current", response_model=SemesterOut)
async def set_current_semester(semester_id: str, user_id: UserId, session: Db) -> SemesterOut:
    try:
        row = await svc.set_current_semester(session, user_id, semester_id)
    except svc.AcademicError as exc:
        raise _http(exc) from exc
    await session.commit()
    return _semester_out(row)


# --- units -----------------------------------------------------------------


class CourseIn(BaseModel):
    code: str = Field(min_length=1, max_length=64)
    title: str = Field(default="", max_length=500)
    semester: str | None = Field(default=None, max_length=128)
    credit_hours: float | None = Field(default=None, gt=0, le=30)
    lecturer: str | None = Field(default=None, max_length=255)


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
    rows = await svc.list_courses(session, user_id, semester=semester)
    return [_course_out(row) for row in rows]


@router.post("/courses", response_model=CourseOut, status_code=status.HTTP_201_CREATED)
async def create_course(body: CourseIn, user_id: UserId, session: Db) -> CourseOut:
    try:
        row = await svc.create_course(
            session,
            user_id,
            code=body.code,
            title=body.title,
            semester=body.semester,
            lecturer=body.lecturer,
            credit_hours=body.credit_hours,
        )
    except svc.AcademicError as exc:
        raise _http(exc) from exc
    await session.commit()
    return _course_out(row)


@router.patch("/courses/{course_id}", response_model=CourseOut)
async def update_course(
    course_id: str, body: CoursePatch, user_id: UserId, session: Db
) -> CourseOut:
    try:
        row = await svc.update_course(
            session, user_id, course_id, **body.model_dump(exclude_unset=True)
        )
    except svc.AcademicError as exc:
        raise _http(exc) from exc
    await session.commit()
    return _course_out(row)


@router.delete("/courses/{course_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_course(course_id: str, user_id: UserId, session: Db) -> None:
    """Deleting a unit takes its timetable slots and assessments with it."""
    try:
        await svc.delete_course(session, user_id, course_id, source="setup")
    except svc.AcademicError as exc:
        raise _http(exc) from exc
    await session.commit()


# --- timetable -------------------------------------------------------------


class TimetableIn(BaseModel):
    course_id: str
    weekdays: list[int] = Field(min_length=1, max_length=7)
    start_time: time
    end_time: time
    venue: str | None = Field(default=None, max_length=255)
    tz: str | None = Field(default=None, max_length=64)


class TimetablePatch(BaseModel):
    weekday: int | None = Field(default=None, ge=0, le=6)
    start_time: time | None = None
    end_time: time | None = None
    venue: str | None = Field(default=None, max_length=255)
    tz: str | None = Field(default=None, max_length=64)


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
    rows = await svc.list_slots(session, user_id)
    return [_timetable_out(event, course) for event, course in rows]


@router.post("/timetable", response_model=list[TimetableOut], status_code=status.HTTP_201_CREATED)
async def create_timetable_slots(
    body: TimetableIn, user_id: UserId, session: Db
) -> list[TimetableOut]:
    """One slot per weekday in the request.

    Recurrence for a university timetable is "weekly, on these days", so a
    Mon/Wed/Fri lecture is one submission rather than three.
    """
    try:
        created = await svc.create_slots(
            session,
            user_id,
            course_id=body.course_id,
            weekdays=body.weekdays,
            start_time=body.start_time,
            end_time=body.end_time,
            venue=body.venue,
            tz=body.tz,
        )
        course = await session.get(Course, body.course_id)
    except svc.AcademicError as exc:
        raise _http(exc) from exc
    assert course is not None
    await session.commit()
    return [_timetable_out(event, course) for event in created]


class TimetableImportOut(BaseModel):
    imported: int
    already_there: int
    units_created: list[str]
    reader: str
    unparsed: list[str]
    slots: list[TimetableOut]
    # Old slots of the file's units that the file replaced.
    retired: int = 0


MAX_TIMETABLE_PDF_BYTES = 10 * 1024 * 1024


@router.post("/timetable/import-pdf", response_model=TimetableImportOut)
async def import_timetable_pdf(
    user_id: UserId, session: Db, file: UploadFile = File(...)
) -> TimetableImportOut:
    """The university's timetable PDF, read by geometry and written as slots.

    No model is involved: the grid's time header and day labels place every
    unit code, so the import takes as long as opening the file. Re-importing
    the same PDF changes nothing; a revised one adds only the new slots. What
    the reader could not place comes back in ``unparsed`` for the owner to see.
    """
    data = await file.read()
    if len(data) > MAX_TIMETABLE_PDF_BYTES:
        raise HTTPException(
            status_code=status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
            detail="That file is over 10 MB; a timetable is a page or two.",
        )
    profile = await svc.get_profile(session, user_id)
    active = await svc.current_semester(session, user_id)
    try:
        # A pictured timetable is read by OCR, seconds of CPU: off the loop.
        parsed = await asyncio.to_thread(
            parse_timetable_pdf,
            data,
            semester=active.label if active is not None else "Unspecified",
            tz=profile.tz if profile is not None else svc.DEFAULT_TIMEZONE,
        )
    except Exception as exc:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_ENTITY,
            detail="That file could not be opened as a PDF.",
        ) from exc
    if not parsed.rows:
        return TimetableImportOut(
            imported=0,
            already_there=0,
            units_created=[],
            reader=parsed.reader,
            unparsed=parsed.unparsed,
            slots=[],
        )
    try:
        result = await svc.import_timetable_rows(
            session, user_id, parsed.rows, unparsed=parsed.unparsed, reader=parsed.reader
        )
    except svc.AcademicError as exc:
        raise _http(exc) from exc
    await session.commit()
    slots: list[TimetableOut] = []
    for event in [*result.created, *result.existing]:
        course = await session.get(Course, event.course_id)
        if course is not None:
            slots.append(_timetable_out(event, course))
    return TimetableImportOut(
        imported=len(result.created),
        already_there=len(result.existing),
        units_created=[course.code for course in result.courses_created],
        reader=result.reader,
        unparsed=result.unparsed,
        slots=slots,
        retired=len(result.retired),
    )


@router.patch("/timetable/{event_id}", response_model=TimetableOut)
async def update_timetable_slot(
    event_id: str, body: TimetablePatch, user_id: UserId, session: Db
) -> TimetableOut:
    try:
        row = await svc.update_slot(
            session, user_id, event_id, **body.model_dump(exclude_unset=True)
        )
        course = await session.get(Course, row.course_id)
    except svc.AcademicError as exc:
        raise _http(exc) from exc
    assert course is not None
    await session.commit()
    return _timetable_out(row, course)


@router.delete("/timetable/{event_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_timetable_slot(event_id: str, user_id: UserId, session: Db) -> None:
    try:
        await svc.delete_slot(session, user_id, event_id)
    except svc.AcademicError as exc:
        raise _http(exc) from exc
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


class AssessmentPatch(BaseModel):
    kind: str | None = Field(default=None, max_length=128)
    title: str | None = Field(default=None, max_length=500)
    assessment_date: date | None = None
    due_time: time | None = None
    weight: float | None = Field(default=None, gt=0, le=100)
    notes: str | None = None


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
    rows = await svc.list_assessments(session, user_id)
    return [_assessment_out(item, course) for item, course in rows]


@router.post("/assessments", response_model=AssessmentOut, status_code=status.HTTP_201_CREATED)
async def create_assessment(body: AssessmentIn, user_id: UserId, session: Db) -> AssessmentOut:
    try:
        row = await svc.create_assessment(
            session,
            user_id,
            course_id=body.course_id,
            kind=body.kind,
            assessment_date=body.assessment_date,
            title=body.title,
            due_time=body.due_time,
            weight=body.weight,
            notes=body.notes,
        )
        course = await session.get(Course, body.course_id)
    except svc.AcademicError as exc:
        raise _http(exc) from exc
    assert course is not None
    await session.commit()
    return _assessment_out(row, course)


@router.patch("/assessments/{assessment_id}", response_model=AssessmentOut)
async def update_assessment(
    assessment_id: str, body: AssessmentPatch, user_id: UserId, session: Db
) -> AssessmentOut:
    try:
        row = await svc.update_assessment(
            session, user_id, assessment_id, **body.model_dump(exclude_unset=True)
        )
        course = await session.get(Course, row.course_id)
    except svc.AcademicError as exc:
        raise _http(exc) from exc
    assert course is not None
    await session.commit()
    return _assessment_out(row, course)


@router.delete("/assessments/{assessment_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_assessment(assessment_id: str, user_id: UserId, session: Db) -> None:
    try:
        await svc.delete_assessment(session, user_id, assessment_id)
    except svc.AcademicError as exc:
        raise _http(exc) from exc
    await session.commit()


# --- change history and undo ------------------------------------------------


class ChangeOut(BaseModel):
    change_id: str
    summary: str
    action: str
    entity_type: str
    created_at: datetime | None
    undone: bool


class UndoIn(BaseModel):
    change_id: str | None = None


@router.get("/changes", response_model=list[ChangeOut])
async def list_changes(user_id: UserId, session: Db, limit: int = 20) -> list[ChangeOut]:
    """Recent changes, newest first. The user-facing audit trail."""
    rows = await svc.recent_changes(session, user_id, limit=max(1, min(limit, 100)))
    return [
        ChangeOut(
            change_id=row.id,
            summary=row.summary,
            action=row.action,
            entity_type=row.entity_type,
            created_at=row.created_at,
            undone=row.undone_at is not None,
        )
        for row in rows
    ]


@router.post("/undo", response_model=ChangeOut)
async def undo(body: UndoIn, user_id: UserId, session: Db) -> ChangeOut:
    """Reverse a change — the most recent one unless a change_id is given."""
    try:
        entry = await svc.undo_change(session, user_id, body.change_id)
    except svc.AcademicError as exc:
        raise _http(exc) from exc
    await session.commit()
    return ChangeOut(
        change_id=entry.id,
        summary=entry.summary,
        action=entry.action,
        entity_type=entry.entity_type,
        created_at=entry.created_at,
        undone=True,
    )
