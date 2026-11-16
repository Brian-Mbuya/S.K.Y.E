"""Academic domain services: the one implementation of semester CRUD.

Both the HTTP setup endpoints and Jarvis's tools call these functions, so there
is exactly one place where a unit is created, a slot is moved, or a deadline is
deleted — with one set of ownership and validation rules. The LLM never writes
SQL; it calls a tool, the tool calls one of these.

Errors are raised as :class:`AcademicError` subclasses. Routes map them to HTTP
status codes; tools map them to an ``{"error": ...}`` payload the model can read
and act on.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import UTC, date, datetime, time, timedelta
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from sqlalchemy import func, select, update
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.schemas import TimetableRow
from app.models import Assessment, ChangeLog, Course, Profile, Semester, TimetableEvent
from app.retrieval.scope import course_filter

ASSESSMENT_KINDS = ("cat", "assignment", "exam", "project")
WEEKDAY_NAMES = ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")

DEFAULT_TIMEZONE = "Africa/Nairobi"


class AcademicError(Exception):
    """Base class for domain failures that are answers, not crashes."""


class NotFound(AcademicError):
    pass


class Conflict(AcademicError):
    pass


class Invalid(AcademicError):
    pass


class Ambiguous(AcademicError):
    """More than one record matched a user-facing name.

    Carries the candidates so the caller can ask the user which one, rather
    than guessing. Guessing here would silently edit the wrong class.
    """

    def __init__(self, message: str, candidates: list[dict[str, str]]) -> None:
        super().__init__(message)
        self.candidates = candidates


# --- helpers ---------------------------------------------------------------


def validate_timezone(value: str) -> str:
    try:
        ZoneInfo(value)
    except (ZoneInfoNotFoundError, ValueError) as exc:
        raise Invalid(f"{value!r} is not a valid IANA timezone (e.g. Africa/Nairobi).") from exc
    return value


def normalize_code(value: str) -> str:
    return " ".join(value.strip().upper().split())


def parse_weekday(value: str | int) -> int:
    """Accept 0-6, "monday", "Mon", or "mon"."""
    if isinstance(value, int):
        if 0 <= value <= 6:
            return value
        raise Invalid("weekday must be 0 (Monday) to 6 (Sunday).")
    text = value.strip().lower()
    if text.isdigit():
        return parse_weekday(int(text))
    for index, name in enumerate(WEEKDAY_NAMES):
        if name.startswith(text) and len(text) >= 3:
            return index
    raise Invalid(f"{value!r} is not a weekday.")


def parse_time(value: str | time) -> time:
    if isinstance(value, time):
        return value
    try:
        return time.fromisoformat(value.strip())
    except ValueError as exc:
        raise Invalid(f"{value!r} is not a time. Use HH:MM, e.g. 08:00.") from exc


def parse_date(value: str | date) -> date:
    if isinstance(value, date):
        return value
    try:
        return date.fromisoformat(value.strip())
    except ValueError as exc:
        raise Invalid(f"{value!r} is not a date. Use YYYY-MM-DD, e.g. 2026-09-22.") from exc


def validate_kind(value: str) -> str:
    kind = value.strip().lower()
    if kind not in ASSESSMENT_KINDS:
        raise Invalid(f"kind must be one of {', '.join(ASSESSMENT_KINDS)}.")
    return kind


async def _owned[Row: (Assessment, Course, Semester, TimetableEvent)](
    session: AsyncSession, model: type[Row], row_id: str, user_id: str
) -> Row:
    """Another user's row is "not found", never a 403 — a 403 confirms it exists."""
    row: Row | None = await session.get(model, row_id)
    if row is None or row.user_id != user_id or row.deleted_at is not None:
        raise NotFound(f"{model.__name__} not found.")
    return row


# --- change log -------------------------------------------------------------

_last_change_at = datetime.min.replace(tzinfo=UTC)


def _change_stamp() -> datetime:
    """Now, but strictly later than the previous change this process recorded.

    ``datetime.now()`` ticks at about 16 ms on Windows, so several changes in
    one turn can read the same instant. Ordering would then fall through to the
    row's random uuid, and "the last change" could be any of them.
    """
    global _last_change_at
    now = datetime.now(UTC)
    if now <= _last_change_at:
        now = _last_change_at + timedelta(microseconds=1)
    _last_change_at = now
    return now


async def record_change(
    session: AsyncSession,
    user_id: str,
    *,
    summary: str,
    action: str,
    entity_type: str,
    entity_id: str | None,
    inverse: dict[str, Any],
    source: str = "chat",
) -> ChangeLog:
    """Record how to reverse a change, in the user's language.

    This is what lets a delete apply immediately: the row is hidden, not
    destroyed, and this says how to bring it back.
    """
    entry = ChangeLog(
        # Set here, not by the database: server_default=now() is the
        # transaction timestamp, so every change in one turn would share it and
        # "the last change" would be decided by a random uuid tie-break.
        created_at=_change_stamp(),
        user_id=user_id,
        summary=summary,
        action=action,
        entity_type=entity_type,
        entity_id=entity_id,
        inverse=inverse,
        source=source,
    )
    session.add(entry)
    await session.flush()
    return entry


async def recent_changes(
    session: AsyncSession, user_id: str, *, limit: int = 10
) -> list[ChangeLog]:
    return list(
        (
            await session.scalars(
                select(ChangeLog)
                .where(ChangeLog.user_id == user_id)
                .order_by(ChangeLog.created_at.desc(), ChangeLog.id.desc())
                .limit(limit)
            )
        ).all()
    )


async def last_undoable_change(session: AsyncSession, user_id: str) -> ChangeLog | None:
    return (
        await session.scalars(
            select(ChangeLog)
            .where(ChangeLog.user_id == user_id, ChangeLog.undone_at.is_(None))
            .order_by(ChangeLog.created_at.desc(), ChangeLog.id.desc())
            .limit(1)
        )
    ).first()


_UNDO_MODELS: dict[str, Any] = {
    "unit": Course,
    "class": TimetableEvent,
    "deadline": Assessment,
    "semester": Semester,
}


async def undo_change(
    session: AsyncSession, user_id: str, change_id: str | None = None
) -> ChangeLog:
    """Reverse a recorded change.

    A delete un-hides the rows it hid (including anything it cascaded to). An
    update restores the previous field values. A create hides what it made.
    """
    if change_id:
        entry = await session.get(ChangeLog, change_id)
        if entry is None or entry.user_id != user_id:
            raise NotFound("That change was not found.")
    else:
        entry = await last_undoable_change(session, user_id)
        if entry is None:
            raise NotFound("There is nothing to undo.")
    if entry.undone_at is not None:
        raise Conflict("That change has already been undone.")

    inverse = dict(entry.inverse or {})
    restore: dict[str, list[str]] = inverse.get("restore", {})
    hide: dict[str, list[str]] = inverse.get("hide", {})
    fields: dict[str, Any] = inverse.get("fields", {})

    for kind, ids in restore.items():
        model = _UNDO_MODELS[kind]
        for row_id in ids:
            row = await session.get(model, row_id)
            if row is not None and row.user_id == user_id:
                row.deleted_at = None

    for kind, ids in hide.items():
        model = _UNDO_MODELS[kind]
        for row_id in ids:
            row = await session.get(model, row_id)
            if row is not None and row.user_id == user_id:
                row.deleted_at = datetime.now(UTC)

    if fields and entry.entity_id:
        model = _UNDO_MODELS[entry.entity_type]
        row = await session.get(model, entry.entity_id)
        if row is None or row.user_id != user_id:
            raise NotFound("The record this change touched no longer exists.")
        for name, value in fields.items():
            setattr(row, name, _decode_field(model, name, value))

    entry.undone_at = datetime.now(UTC)
    await session.flush()
    return entry


def _decode_field(model: Any, name: str, value: Any) -> Any:
    """JSON round-trips dates and times as strings; put the types back."""
    if value is None:
        return None
    column = getattr(model, name).property.columns[0].type
    kind = column.__class__.__name__
    if kind == "Date":
        return date.fromisoformat(value)
    if kind == "Time":
        return time.fromisoformat(value)
    if kind == "DateTime":
        return datetime.fromisoformat(value)
    return value


def _encode_field(value: Any) -> Any:
    if isinstance(value, (date, time, datetime)):
        return value.isoformat()
    return value


def snapshot(row: Any, fields: tuple[str, ...]) -> dict[str, Any]:
    """The previous values of the fields an update is about to change."""
    return {name: _encode_field(getattr(row, name)) for name in fields}


# --- profile ---------------------------------------------------------------


async def get_profile(session: AsyncSession, user_id: str) -> Profile | None:
    return (await session.scalars(select(Profile).where(Profile.user_id == user_id))).one_or_none()


async def upsert_profile(
    session: AsyncSession,
    user_id: str,
    *,
    tz: str | None = None,
    display_name: str | None = None,
) -> Profile:
    profile = await get_profile(session, user_id)
    if profile is None:
        profile = Profile(user_id=user_id, tz=validate_timezone(tz or DEFAULT_TIMEZONE))
        session.add(profile)
    elif tz is not None:
        profile.tz = validate_timezone(tz)
    if display_name is not None:
        profile.display_name = display_name.strip() or None
    await session.flush()
    return profile


# --- semester --------------------------------------------------------------


async def list_semesters(session: AsyncSession, user_id: str) -> list[Semester]:
    return list(
        (
            await session.scalars(
                select(Semester)
                .where(Semester.user_id == user_id, Semester.deleted_at.is_(None))
                .order_by(Semester.is_current.desc(), Semester.label)
            )
        ).all()
    )


async def current_semester(session: AsyncSession, user_id: str) -> Semester | None:
    return (
        await session.scalars(
            select(Semester).where(
                Semester.user_id == user_id,
                Semester.is_current.is_(True),
                Semester.deleted_at.is_(None),
            )
        )
    ).one_or_none()


async def _clear_other_current(session: AsyncSession, user_id: str, keep_id: str) -> None:
    await session.execute(
        update(Semester)
        .where(Semester.user_id == user_id, Semester.id != keep_id)
        .values(is_current=False)
    )


async def upsert_semester(
    session: AsyncSession,
    user_id: str,
    *,
    label: str,
    starts_on: date | None = None,
    ends_on: date | None = None,
    is_current: bool = True,
    source: str = "chat",
) -> Semester:
    """Create, or update the semester with this label.

    Re-submitting is not an error: setup gets retried on bad signal, and a
    duplicate-label conflict would strand the user with no way forward.
    """
    tidy = " ".join(label.strip().split())
    if not tidy:
        raise Invalid("A semester needs a label.")
    if starts_on and ends_on and ends_on < starts_on:
        raise Invalid("The semester cannot end before it starts.")

    row = (
        await session.scalars(
            select(Semester).where(
                Semester.user_id == user_id,
                Semester.label == tidy,
                Semester.deleted_at.is_(None),
            )
        )
    ).one_or_none()
    if row is None:
        row = Semester(user_id=user_id, label=tidy)
        session.add(row)
        await session.flush()
    created = row.created_at is None
    before = None if created else snapshot(row, ("starts_on", "ends_on", "is_current"))
    row.starts_on = starts_on
    row.ends_on = ends_on
    row.is_current = is_current
    if is_current:
        await _clear_other_current(session, user_id, row.id)
    await session.flush()
    await record_change(
        session,
        user_id,
        summary=("Added semester " if created else "Updated semester ") + row.label,
        action="create" if created else "update",
        entity_type="semester",
        entity_id=row.id,
        inverse={"hide": {"semester": [row.id]}} if created else {"fields": before or {}},
        source=source,
    )
    return row


async def set_current_semester(session: AsyncSession, user_id: str, semester_id: str) -> Semester:
    row = await _owned(session, Semester, semester_id, user_id)
    row.is_current = True
    await _clear_other_current(session, user_id, row.id)
    await session.flush()
    return row


async def delete_semester(
    session: AsyncSession, user_id: str, semester_id: str, *, source: str = "chat"
) -> ChangeLog:
    row = await _owned(session, Semester, semester_id, user_id)
    row.deleted_at = datetime.now(UTC)
    await session.flush()
    return await record_change(
        session,
        user_id,
        summary=f"Deleted semester {row.label}",
        action="delete",
        entity_type="semester",
        entity_id=row.id,
        inverse={"restore": {"semester": [row.id]}},
        source=source,
    )


# --- units -----------------------------------------------------------------


async def list_courses(
    session: AsyncSession, user_id: str, *, semester: str | None = None
) -> list[Course]:
    stmt = select(Course).where(
        Course.user_id == user_id, Course.deleted_at.is_(None), course_filter()
    )
    if semester:
        stmt = stmt.where(Course.semester == semester)
    return list((await session.scalars(stmt.order_by(Course.code))).all())


async def resolve_course(session: AsyncSession, user_id: str, query: str) -> Course:
    """Find one unit by id, code or title. Never guesses between candidates."""
    text = query.strip()
    if not text:
        raise Invalid("Which unit?")

    direct = await session.get(Course, text)
    if direct is not None and direct.user_id == user_id:
        return direct

    courses = await list_courses(session, user_id)
    normalized = normalize_code(text)
    squashed = normalized.replace(" ", "")

    exact = [c for c in courses if normalize_code(c.code) == normalized]
    if not exact:
        # "cs401" should still find "CS 401"; codes are written both ways.
        exact = [c for c in courses if normalize_code(c.code).replace(" ", "") == squashed]
    if not exact:
        exact = [c for c in courses if c.title.strip().lower() == text.lower()]
    if len(exact) == 1:
        return exact[0]

    partial = [
        c
        for c in courses
        if text.lower() in c.title.lower() or squashed in normalize_code(c.code).replace(" ", "")
    ]
    if len(partial) == 1:
        return partial[0]

    candidates = [{"id": c.id, "code": c.code, "title": c.title} for c in (exact or partial)]
    if not candidates:
        raise NotFound(f"No unit matches {query!r}.")
    raise Ambiguous(f"{query!r} matches more than one unit.", candidates)


async def create_course(
    session: AsyncSession,
    user_id: str,
    *,
    code: str,
    title: str = "",
    semester: str | None = None,
    lecturer: str | None = None,
    credit_hours: float | None = None,
    source: str = "chat",
) -> Course:
    tidy_code = normalize_code(code)
    if not tidy_code:
        raise Invalid("A unit needs a code.")
    label = semester
    if not label:
        active = await current_semester(session, user_id)
        if active is None:
            raise Conflict(
                "There is no current semester yet. Create the semester first, "
                "or say which semester this unit belongs to."
            )
        label = active.label

    row = Course(
        user_id=user_id,
        code=tidy_code,
        title=(title or tidy_code).strip(),
        semester=label,
        lecturer=(lecturer or None),
        credit_hours=credit_hours,
    )
    session.add(row)
    try:
        await session.flush()
    except IntegrityError as exc:
        await session.rollback()
        raise Conflict(f"{tidy_code} already exists in {label}.") from exc
    await record_change(
        session,
        user_id,
        summary=f"Added {row.code}" + (f" ({row.title})" if row.title != row.code else ""),
        action="create",
        entity_type="unit",
        entity_id=row.id,
        inverse={"hide": {"unit": [row.id]}},
        source=source,
    )
    return row


async def update_course(
    session: AsyncSession,
    user_id: str,
    course_id: str,
    *,
    code: str | None = None,
    title: str | None = None,
    lecturer: str | None = None,
    credit_hours: float | None = None,
    semester: str | None = None,
    source: str = "chat",
) -> Course:
    row = await _owned(session, Course, course_id, user_id)
    before = snapshot(row, ("code", "title", "lecturer", "credit_hours", "semester"))
    if code is not None:
        row.code = normalize_code(code)
    if title is not None:
        row.title = title.strip()
    if lecturer is not None:
        row.lecturer = lecturer.strip() or None
    if credit_hours is not None:
        row.credit_hours = credit_hours
    if semester is not None:
        row.semester = semester
    await session.flush()
    await record_change(
        session,
        user_id,
        summary=f"Updated {row.code}",
        action="update",
        entity_type="unit",
        entity_id=row.id,
        inverse={"fields": before},
        source=source,
    )
    return row


@dataclass(frozen=True)
class CourseDependents:
    """What deleting a unit would take with it."""

    slots: int
    assessments: int

    @property
    def total(self) -> int:
        return self.slots + self.assessments


async def course_dependents(
    session: AsyncSession, user_id: str, course_id: str
) -> CourseDependents:
    slots = await session.scalar(
        select(func.count())
        .select_from(TimetableEvent)
        .where(
            TimetableEvent.user_id == user_id,
            TimetableEvent.course_id == course_id,
            TimetableEvent.deleted_at.is_(None),
        )
    )
    assessments = await session.scalar(
        select(func.count())
        .select_from(Assessment)
        .where(
            Assessment.user_id == user_id,
            Assessment.course_id == course_id,
            Assessment.deleted_at.is_(None),
        )
    )
    return CourseDependents(slots=int(slots or 0), assessments=int(assessments or 0))


async def delete_course(
    session: AsyncSession, user_id: str, course_id: str, *, source: str = "chat"
) -> tuple[CourseDependents, ChangeLog]:
    """Hide a unit and everything hanging off it, reversibly.

    The rows are not destroyed: the change log records exactly which slots and
    deadlines went with the unit, so one Undo brings all of them back together.
    """
    row = await _owned(session, Course, course_id, user_id)
    dependents = await course_dependents(session, user_id, course_id)
    now = datetime.now(UTC)

    slot_ids = list(
        (
            await session.scalars(
                select(TimetableEvent.id).where(
                    TimetableEvent.course_id == row.id,
                    TimetableEvent.user_id == user_id,
                    TimetableEvent.deleted_at.is_(None),
                )
            )
        ).all()
    )
    assessment_ids = list(
        (
            await session.scalars(
                select(Assessment.id).where(
                    Assessment.course_id == row.id,
                    Assessment.user_id == user_id,
                    Assessment.deleted_at.is_(None),
                )
            )
        ).all()
    )
    if slot_ids:
        await session.execute(
            update(TimetableEvent)
            .where(TimetableEvent.id.in_(slot_ids))
            .values(deleted_at=now)
            .execution_options(synchronize_session=False)
        )
    if assessment_ids:
        await session.execute(
            update(Assessment)
            .where(Assessment.id.in_(assessment_ids))
            .values(deleted_at=now)
            .execution_options(synchronize_session=False)
        )
    row.deleted_at = now
    await session.flush()

    entry = await record_change(
        session,
        user_id,
        summary=f"Deleted {row.code}" + (f" ({row.title})" if row.title != row.code else ""),
        action="delete",
        entity_type="unit",
        entity_id=row.id,
        inverse={"restore": {"unit": [row.id], "class": slot_ids, "deadline": assessment_ids}},
        source=source,
    )
    return dependents, entry


# --- timetable -------------------------------------------------------------


async def list_slots(
    session: AsyncSession, user_id: str, *, course_id: str | None = None
) -> list[tuple[TimetableEvent, Course]]:
    stmt = (
        select(TimetableEvent, Course)
        .join(Course, Course.id == TimetableEvent.course_id)
        .where(TimetableEvent.user_id == user_id, TimetableEvent.deleted_at.is_(None))
        .order_by(TimetableEvent.weekday, TimetableEvent.start_time)
    )
    if course_id:
        stmt = stmt.where(TimetableEvent.course_id == course_id)
    return [(event, course) for event, course in (await session.execute(stmt)).all()]


async def create_slots(
    session: AsyncSession,
    user_id: str,
    *,
    course_id: str,
    weekdays: list[int],
    start_time: time,
    end_time: time,
    venue: str | None = None,
    tz: str | None = None,
    source: str = "chat",
) -> list[TimetableEvent]:
    """One slot per weekday. Re-submitting an identical slot is a no-op.

    A duplicated slot becomes a duplicated alarm on the phone, so identical
    re-submission returns the existing row rather than creating a second one.
    """
    course = await _owned(session, Course, course_id, user_id)
    if end_time <= start_time:
        raise Invalid("The class must end after it starts.")
    if not weekdays:
        raise Invalid("Which day or days does it meet?")

    profile = await get_profile(session, user_id)
    zone = validate_timezone(tz) if tz else (profile.tz if profile else DEFAULT_TIMEZONE)

    created: list[TimetableEvent] = []
    for weekday in sorted(set(weekdays)):
        if not 0 <= weekday <= 6:
            raise Invalid("weekday must be 0 (Monday) to 6 (Sunday).")
        # `.first()`, not `.one_or_none()`: two imports that raced once left
        # duplicates behind, and a repeat must still be a no-op over them.
        existing = (
            await session.scalars(
                select(TimetableEvent)
                .where(
                    TimetableEvent.user_id == user_id,
                    TimetableEvent.course_id == course.id,
                    TimetableEvent.weekday == weekday,
                    TimetableEvent.start_time == start_time,
                    TimetableEvent.deleted_at.is_(None),
                )
                .order_by(TimetableEvent.created_at.asc())
            )
        ).first()
        if existing is not None:
            created.append(existing)
            continue
        row = TimetableEvent(
            user_id=user_id,
            course_id=course.id,
            weekday=weekday,
            start_time=start_time,
            end_time=end_time,
            venue=venue,
            tz=zone,
        )
        session.add(row)
        # Flushed at once so the next row of the same import sees this one.
        await session.flush()
        created.append(row)
    await session.flush()

    fresh = [row for row in created if row.deleted_at is None]
    days = ", ".join(WEEKDAY_NAMES[row.weekday].capitalize() for row in created)
    await record_change(
        session,
        user_id,
        summary=(f"Added {course.code} on {days} at {start_time.isoformat(timespec='minutes')}"),
        action="create",
        entity_type="class",
        entity_id=fresh[0].id if fresh else None,
        inverse={"hide": {"class": [row.id for row in fresh]}},
        source=source,
    )
    return created


@dataclass
class TimetableImportResult:
    """What a timetable file did once read: every slot it named, and what it
    could not place. ``created`` counts new rows only — re-importing the same
    file is a no-op, and a changed file adds only what is new."""

    created: list[TimetableEvent]
    existing: list[TimetableEvent]
    courses_created: list[Course]
    unparsed: list[str]
    reader: str
    # Slots of the file's units that the file no longer has: a revised
    # timetable replaces the old one instead of piling on top of it.
    retired: list[TimetableEvent] = field(default_factory=list)


async def import_timetable_rows(
    session: AsyncSession,
    user_id: str,
    rows: list[TimetableRow],
    *,
    unparsed: list[str] | None = None,
    reader: str = "grid",
    source: str = "import",
) -> TimetableImportResult:
    """Write the slots a deterministic reader found.

    Units are matched by code across every semester the owner has, preferring
    the current one, so a timetable never spawns a second "COSC 434"; a code
    the owner has not typed in yet is created in the current semester. Slots
    go through :func:`create_slots`, which already treats a repeat as a no-op.
    """
    active = await current_semester(session, user_id)
    courses = await list_courses(session, user_id)
    by_code: dict[str, Course] = {}
    for known in courses:
        known_code = normalize_code(known.code)
        held = by_code.get(known_code)
        if held is None or (active is not None and known.semester == active.label):
            by_code[known_code] = known

    created: list[TimetableEvent] = []
    existing: list[TimetableEvent] = []
    courses_created: list[Course] = []
    for row in rows:
        code = normalize_code(row.course_code)
        held_course = by_code.get(code)
        if held_course is not None:
            course = held_course
            if row.lecturer and not course.lecturer:
                course.lecturer = row.lecturer[:255]
        else:
            course = await create_course(
                session,
                user_id,
                code=code,
                title=row.course_title or code,
                semester=active.label if active is not None else row.semester,
                lecturer=row.lecturer or None,
                source=source,
            )
            by_code[code] = course
            courses_created.append(course)
        before = {
            event.id
            for event in await session.scalars(
                select(TimetableEvent).where(
                    TimetableEvent.user_id == user_id,
                    TimetableEvent.course_id == course.id,
                    TimetableEvent.deleted_at.is_(None),
                )
            )
        }
        slots = await create_slots(
            session,
            user_id,
            course_id=course.id,
            weekdays=[row.weekday],
            start_time=row.start_time,
            end_time=row.end_time,
            venue=row.venue or None,
            tz=row.tz,
            source=source,
        )
        for slot in slots:
            (existing if slot.id in before else created).append(slot)
    # A revised timetable (2026-11-05: Monday's COSC 434 kept, Tuesday's
    # COSC 472 moved to Friday) replaces the old slots of every unit it names;
    # a unit it does not mention is left exactly as it was.
    kept = {slot.id for slot in [*created, *existing]}
    named = {slot.course_id for slot in [*created, *existing]}
    retired: list[TimetableEvent] = []
    if named:
        stale = await session.scalars(
            select(TimetableEvent).where(
                TimetableEvent.user_id == user_id,
                TimetableEvent.course_id.in_(named),
                TimetableEvent.deleted_at.is_(None),
            )
        )
        for slot in list(stale):
            if slot.id not in kept:
                await delete_slot(session, user_id, slot.id, source=source)
                retired.append(slot)
    return TimetableImportResult(
        created=created,
        existing=existing,
        courses_created=courses_created,
        unparsed=list(unparsed or []),
        reader=reader,
        retired=retired,
    )


async def resolve_slot(
    session: AsyncSession,
    user_id: str,
    *,
    course: str | None = None,
    weekday: int | None = None,
    start_time: time | None = None,
) -> TimetableEvent:
    """Find one timetable slot from what the user actually said.

    "Move Monday's Cryptography class" gives a unit and a day; that is usually
    enough. When it is not, the candidates come back so the model can ask
    instead of editing the wrong class.
    """
    rows = await list_slots(session, user_id)
    if course:
        resolved = await resolve_course(session, user_id, course)
        rows = [(slot, c) for slot, c in rows if slot.course_id == resolved.id]
    if weekday is not None:
        rows = [(slot, c) for slot, c in rows if slot.weekday == weekday]
    if start_time is not None:
        rows = [(slot, c) for slot, c in rows if slot.start_time == start_time]

    if not rows:
        raise NotFound("No class matches that.")
    if len(rows) == 1:
        return rows[0][0]
    raise Ambiguous(
        "More than one class matches that.",
        [
            {
                "id": slot.id,
                "course": c.code,
                "weekday": WEEKDAY_NAMES[slot.weekday].capitalize(),
                "start_time": slot.start_time.isoformat(timespec="minutes"),
            }
            for slot, c in rows
        ],
    )


async def update_slot(
    session: AsyncSession,
    user_id: str,
    slot_id: str,
    *,
    weekday: int | None = None,
    start_time: time | None = None,
    end_time: time | None = None,
    venue: str | None = None,
    tz: str | None = None,
    source: str = "chat",
) -> TimetableEvent:
    row = await _owned(session, TimetableEvent, slot_id, user_id)
    before = snapshot(row, ("weekday", "start_time", "end_time", "venue", "tz"))

    # Validate the *prospective* values before touching the row. Mutating first
    # and raising afterwards leaves the ORM object dirty, and the invalid value
    # is then flushed by whatever query runs next — surfacing as a constraint
    # violation somewhere unrelated.
    new_weekday = row.weekday if weekday is None else weekday
    new_start = row.start_time if start_time is None else start_time
    new_end = row.end_time if end_time is None else end_time
    new_tz = row.tz if tz is None else validate_timezone(tz)

    if not 0 <= new_weekday <= 6:
        raise Invalid("weekday must be 0 (Monday) to 6 (Sunday).")
    if new_end <= new_start:
        raise Invalid("The class must end after it starts.")

    row.weekday = new_weekday
    row.start_time = new_start
    row.end_time = new_end
    row.tz = new_tz
    if venue is not None:
        row.venue = venue.strip() or None
    await session.flush()
    course = await session.get(Course, row.course_id)
    await record_change(
        session,
        user_id,
        summary=(
            f"Moved {course.code if course else 'class'} to "
            f"{WEEKDAY_NAMES[row.weekday].capitalize()} "
            f"{row.start_time.isoformat(timespec='minutes')}"
        ),
        action="update",
        entity_type="class",
        entity_id=row.id,
        inverse={"fields": before},
        source=source,
    )
    return row


async def delete_slot(
    session: AsyncSession, user_id: str, slot_id: str, *, source: str = "chat"
) -> ChangeLog:
    row = await _owned(session, TimetableEvent, slot_id, user_id)
    course = await session.get(Course, row.course_id)
    row.deleted_at = datetime.now(UTC)
    await session.flush()
    label = course.code if course else "class"
    return await record_change(
        session,
        user_id,
        summary=(
            f"Removed {label} on {WEEKDAY_NAMES[row.weekday].capitalize()} "
            f"at {row.start_time.isoformat(timespec='minutes')}"
        ),
        action="delete",
        entity_type="class",
        entity_id=row.id,
        inverse={"restore": {"class": [row.id]}},
        source=source,
    )


# --- assessments -----------------------------------------------------------


async def list_assessments(
    session: AsyncSession, user_id: str, *, course_id: str | None = None
) -> list[tuple[Assessment, Course]]:
    stmt = (
        select(Assessment, Course)
        .join(Course, Course.id == Assessment.course_id)
        .where(Assessment.user_id == user_id, Assessment.deleted_at.is_(None))
        .order_by(Assessment.assessment_date)
    )
    if course_id:
        stmt = stmt.where(Assessment.course_id == course_id)
    return [(item, course) for item, course in (await session.execute(stmt)).all()]


async def create_assessment(
    session: AsyncSession,
    user_id: str,
    *,
    course_id: str,
    kind: str,
    assessment_date: date,
    title: str | None = None,
    due_time: time | None = None,
    weight: float | None = None,
    notes: str | None = None,
    source: str = "chat",
) -> Assessment:
    course = await _owned(session, Course, course_id, user_id)
    if weight is not None and not 0 < weight <= 100:
        raise Invalid("Weight must be between 0 and 100, or left out if unknown.")
    row = Assessment(
        user_id=user_id,
        course_id=course.id,
        kind=validate_kind(kind),
        title=(title or None),
        assessment_date=assessment_date,
        due_time=due_time,
        weight=weight,
        notes=(notes or None),
    )
    session.add(row)
    await session.flush()
    await record_change(
        session,
        user_id,
        summary=(f"Added {course.code} {row.kind} on {row.assessment_date.isoformat()}"),
        action="create",
        entity_type="deadline",
        entity_id=row.id,
        inverse={"hide": {"deadline": [row.id]}},
        source=source,
    )
    return row


async def resolve_assessment(
    session: AsyncSession,
    user_id: str,
    *,
    course: str | None = None,
    title: str | None = None,
    on_date: date | None = None,
    kind: str | None = None,
) -> Assessment:
    rows = await list_assessments(session, user_id)
    if course:
        resolved = await resolve_course(session, user_id, course)
        rows = [(a, c) for a, c in rows if a.course_id == resolved.id]
    if kind:
        wanted = validate_kind(kind)
        rows = [(a, c) for a, c in rows if a.kind == wanted]
    if on_date is not None:
        rows = [(a, c) for a, c in rows if a.assessment_date == on_date]
    if title:
        needle = title.strip().lower()
        rows = [(a, c) for a, c in rows if a.title and needle in a.title.lower()]

    if not rows:
        raise NotFound("No deadline matches that.")
    if len(rows) == 1:
        return rows[0][0]
    raise Ambiguous(
        "More than one deadline matches that.",
        [
            {
                "id": a.id,
                "course": c.code,
                "kind": a.kind,
                "title": a.title or "",
                "date": a.assessment_date.isoformat(),
            }
            for a, c in rows
        ],
    )


async def update_assessment(
    session: AsyncSession,
    user_id: str,
    assessment_id: str,
    *,
    kind: str | None = None,
    title: str | None = None,
    assessment_date: date | None = None,
    due_time: time | None = None,
    weight: float | None = None,
    notes: str | None = None,
    source: str = "chat",
) -> Assessment:
    row = await _owned(session, Assessment, assessment_id, user_id)
    before = snapshot(row, ("kind", "title", "assessment_date", "due_time", "weight", "notes"))
    if kind is not None:
        row.kind = validate_kind(kind)
    if title is not None:
        row.title = title.strip() or None
    if assessment_date is not None:
        row.assessment_date = assessment_date
    if due_time is not None:
        row.due_time = due_time
    if weight is not None:
        if not 0 < weight <= 100:
            raise Invalid("Weight must be between 0 and 100.")
        row.weight = weight
    if notes is not None:
        row.notes = notes.strip() or None
    await session.flush()
    course = await session.get(Course, row.course_id)
    await record_change(
        session,
        user_id,
        summary=f"Updated {course.code if course else 'deadline'} {row.kind}",
        action="update",
        entity_type="deadline",
        entity_id=row.id,
        inverse={"fields": before},
        source=source,
    )
    return row


async def delete_assessment(
    session: AsyncSession, user_id: str, assessment_id: str, *, source: str = "chat"
) -> ChangeLog:
    row = await _owned(session, Assessment, assessment_id, user_id)
    course = await session.get(Course, row.course_id)
    row.deleted_at = datetime.now(UTC)
    await session.flush()
    label = course.code if course else "deadline"
    return await record_change(
        session,
        user_id,
        summary=f"Removed {label} {row.kind} on {row.assessment_date.isoformat()}",
        action="delete",
        entity_type="deadline",
        entity_id=row.id,
        inverse={"restore": {"deadline": [row.id]}},
        source=source,
    )


# --- onboarding state ------------------------------------------------------


@dataclass(frozen=True)
class OnboardingState:
    """What the semester still needs, derived from the real rows.

    There is deliberately no onboarding table: onboarding is a *view* of the
    academic data, so finishing it by hand in Setup, by chat, or by a future
    document import all count identically.
    """

    has_profile: bool
    has_timezone: bool
    has_semester: bool
    unit_count: int
    slot_count: int
    assessment_count: int

    @property
    def next_step(self) -> str | None:
        if not self.has_profile or not self.has_timezone:
            return "timezone"
        if not self.has_semester:
            return "semester"
        if self.unit_count == 0:
            return "units"
        if self.slot_count == 0:
            return "timetable"
        return None

    @property
    def complete(self) -> bool:
        return self.next_step is None


async def onboarding_state(session: AsyncSession, user_id: str) -> OnboardingState:
    profile = await get_profile(session, user_id)
    active = await current_semester(session, user_id)
    units = await session.scalar(
        select(func.count())
        .select_from(Course)
        .where(Course.user_id == user_id, Course.deleted_at.is_(None))
    )
    slots = await session.scalar(
        select(func.count())
        .select_from(TimetableEvent)
        .where(TimetableEvent.user_id == user_id, TimetableEvent.deleted_at.is_(None))
    )
    assessments = await session.scalar(
        select(func.count())
        .select_from(Assessment)
        .where(Assessment.user_id == user_id, Assessment.deleted_at.is_(None))
    )
    return OnboardingState(
        has_profile=profile is not None,
        has_timezone=bool(profile and profile.tz),
        has_semester=active is not None,
        unit_count=int(units or 0),
        slot_count=int(slots or 0),
        assessment_count=int(assessments or 0),
    )
