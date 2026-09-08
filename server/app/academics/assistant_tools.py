"""Jarvis's academic tools: the typed surface over the semester.

Every tool here is a thin, validated wrapper over
:mod:`app.academics.setup_service`. The model never writes SQL, never sees a
raw row, and never invents an id — it names a unit the way a person would
("Cryptography", "COSC 464") and the resolver either finds exactly one match,
reports the candidates, or says there is none.

Risk tiers follow consequence, not convenience:

* READ  — queries.
* WRITE — everything reversible, which is now every ordinary edit including a
  single-record delete: the row is hidden, the change is logged, and the user
  gets an Undo. These apply immediately.

Confirmation is not a tier here. A tool raises :class:`NeedsConfirmation` when
*these particular arguments* make the operation high-impact — a cascading
delete, a bulk change, a replacement of authoritative data. Asking about
everything else trained the user to tap "yes" without reading, which is worse
than not asking.

The executor enforces all of this; nothing here decides its own permissions.
"""

from __future__ import annotations

from datetime import date, datetime
from typing import Any

from app.academics import setup_service as svc
from app.permissions.policy import Risk
from app.tools.errors import NeedsConfirmation
from app.tools.registry import ToolContext, jarvis_tool

# A delete that also removes this many other records stops being routine.
CASCADE_CONFIRM_THRESHOLD = 1


def _undo(change: Any) -> dict[str, Any]:
    """Attach the Undo affordance to a result.

    "Done — COSC 473 removed. [Undo]" is the shape we want, so every mutating
    result carries what the client needs to offer it.
    """
    return {"undo": {"change_id": change.id, "summary": change.summary}}


def _error(exc: svc.AcademicError) -> dict[str, Any]:
    """Domain failures are answers the model can act on, not crashes.

    An ambiguous match returns its candidates so Jarvis asks "which one?"
    instead of picking — picking would silently edit the wrong class.
    """
    payload: dict[str, Any] = {"error": str(exc)}
    if isinstance(exc, svc.Ambiguous):
        payload["candidates"] = exc.candidates
        payload["hint"] = "Ask the user which one, then call again with a precise name or id."
    return payload


def _course_row(course: Any) -> dict[str, Any]:
    return {
        "id": course.id,
        "code": course.code,
        "title": course.title,
        "semester": course.semester,
        "lecturer": course.lecturer,
    }


def _slot_row(slot: Any, course: Any) -> dict[str, Any]:
    return {
        "id": slot.id,
        "course_id": course.id,
        "course_code": course.code,
        "course_title": course.title,
        "day": svc.WEEKDAY_NAMES[slot.weekday].capitalize(),
        "weekday": slot.weekday,
        "start_time": slot.start_time.isoformat(timespec="minutes"),
        "end_time": slot.end_time.isoformat(timespec="minutes"),
        "venue": slot.venue or "",
        "tz": slot.tz,
    }


def _assessment_row(item: Any, course: Any) -> dict[str, Any]:
    return {
        "id": item.id,
        "course_code": course.code,
        "kind": item.kind,
        "title": item.title or "",
        "date": item.assessment_date.isoformat(),
        "due_time": item.due_time.isoformat(timespec="minutes") if item.due_time else None,
        "weight": item.weight,
        "notes": item.notes or "",
    }


# --- profile ---------------------------------------------------------------


@jarvis_tool(risk=Risk.READ)
async def get_academic_profile(ctx: ToolContext) -> dict[str, Any]:
    """Get the user's name and timezone, and whether a profile exists yet."""
    profile = await svc.get_profile(ctx.session, ctx.user_id)
    if profile is None:
        return {"exists": False, "timezone": None, "display_name": None}
    return {
        "exists": True,
        "timezone": profile.tz,
        "display_name": profile.display_name,
    }


@jarvis_tool(risk=Risk.WRITE)
async def set_academic_profile(
    ctx: ToolContext, timezone: str = "", display_name: str = ""
) -> dict[str, Any]:
    """Set the user's IANA timezone and/or display name.

    The timezone drives every reminder instant, so confirm it with the user
    before setting it rather than guessing from context.
    """
    if not timezone and not display_name:
        return {"error": "Give a timezone, a display name, or both."}
    try:
        profile = await svc.upsert_profile(
            ctx.session,
            ctx.user_id,
            tz=timezone or None,
            display_name=display_name or None,
        )
    except svc.AcademicError as exc:
        return _error(exc)
    return {"timezone": profile.tz, "display_name": profile.display_name, "saved": True}


# --- semester --------------------------------------------------------------


@jarvis_tool(risk=Risk.READ)
async def list_semesters(ctx: ToolContext) -> list[dict[str, Any]]:
    """List the user's semesters, current one first."""
    rows = await svc.list_semesters(ctx.session, ctx.user_id)
    return [
        {
            "id": row.id,
            "label": row.label,
            "starts_on": row.starts_on.isoformat() if row.starts_on else None,
            "ends_on": row.ends_on.isoformat() if row.ends_on else None,
            "is_current": row.is_current,
        }
        for row in rows
    ]


@jarvis_tool(risk=Risk.READ)
async def get_current_semester(ctx: ToolContext) -> dict[str, Any]:
    """Get the semester currently being studied, if one is set."""
    row = await svc.current_semester(ctx.session, ctx.user_id)
    if row is None:
        return {"exists": False}
    return {
        "exists": True,
        "id": row.id,
        "label": row.label,
        "starts_on": row.starts_on.isoformat() if row.starts_on else None,
        "ends_on": row.ends_on.isoformat() if row.ends_on else None,
    }


@jarvis_tool(risk=Risk.WRITE)
async def set_current_semester(
    ctx: ToolContext, label: str, starts_on: str = "", ends_on: str = ""
) -> dict[str, Any]:
    """Create or update a semester and make it the current one.

    Dates are optional and ISO (YYYY-MM-DD). Re-using an existing label updates
    that semester rather than creating a duplicate.
    """
    try:
        row = await svc.upsert_semester(
            ctx.session,
            ctx.user_id,
            label=label,
            starts_on=svc.parse_date(starts_on) if starts_on else None,
            ends_on=svc.parse_date(ends_on) if ends_on else None,
            is_current=True,
        )
    except svc.AcademicError as exc:
        return _error(exc)
    return {"id": row.id, "label": row.label, "is_current": True}


# --- units -----------------------------------------------------------------


@jarvis_tool(risk=Risk.READ)
async def list_units(ctx: ToolContext) -> list[dict[str, Any]]:
    """List the units (courses) the user is taking."""
    rows = await svc.list_courses(ctx.session, ctx.user_id)
    return [_course_row(row) for row in rows]


@jarvis_tool(risk=Risk.WRITE)
async def create_unit(
    ctx: ToolContext, code: str, title: str = "", lecturer: str = ""
) -> dict[str, Any]:
    """Add a unit to the current semester. Only the code is required."""
    try:
        row = await svc.create_course(
            ctx.session,
            ctx.user_id,
            code=code,
            title=title,
            lecturer=lecturer or None,
        )
    except svc.AcademicError as exc:
        return _error(exc)
    return _course_row(row)


@jarvis_tool(risk=Risk.WRITE)
async def update_unit(
    ctx: ToolContext, unit: str, code: str = "", title: str = "", lecturer: str = ""
) -> dict[str, Any]:
    """Rename a unit or change its lecturer. ``unit`` is a code, title or id."""
    try:
        found = await svc.resolve_course(ctx.session, ctx.user_id, unit)
        row = await svc.update_course(
            ctx.session,
            ctx.user_id,
            found.id,
            code=code or None,
            title=title or None,
            lecturer=lecturer or None,
        )
    except svc.AcademicError as exc:
        return _error(exc)
    return _course_row(row)


@jarvis_tool(risk=Risk.READ)
async def preview_delete_unit(ctx: ToolContext, unit: str) -> dict[str, Any]:
    """Check what deleting a unit would remove, without deleting anything.

    Call this before ``delete_unit`` so the user is told the real consequence —
    "that also removes 3 classes and 2 deadlines" — rather than a bare yes/no.
    """
    try:
        found = await svc.resolve_course(ctx.session, ctx.user_id, unit)
        dependents = await svc.course_dependents(ctx.session, ctx.user_id, found.id)
    except svc.AcademicError as exc:
        return _error(exc)
    return {
        "unit": _course_row(found),
        "timetable_slots": dependents.slots,
        "assessments": dependents.assessments,
        "destructive": dependents.total > 0,
    }


@jarvis_tool(risk=Risk.WRITE)
async def delete_unit(ctx: ToolContext, unit: str, confirmed: bool = False) -> dict[str, Any]:
    """Remove a unit. Reversible with undo.

    A unit with no classes or deadlines is removed straight away. One that
    would take other records with it is a cascading delete, so it asks first.
    Leave ``confirmed`` alone — the approval flow sets it.
    """
    try:
        found = await svc.resolve_course(ctx.session, ctx.user_id, unit)
        dependents = await svc.course_dependents(ctx.session, ctx.user_id, found.id)
        if not confirmed and dependents.total >= CASCADE_CONFIRM_THRESHOLD:
            raise NeedsConfirmation(
                f"Delete {found.code} and everything attached to it?",
                detail=(
                    f"{found.code} ({found.title}) also has "
                    f"{dependents.slots} timetable slot(s) and "
                    f"{dependents.assessments} deadline(s)."
                ),
            )
        removed, change = await svc.delete_course(ctx.session, ctx.user_id, found.id)
    except svc.AcademicError as exc:
        return _error(exc)
    return {
        "deleted": found.code,
        "timetable_slots_removed": removed.slots,
        "assessments_removed": removed.assessments,
        **_undo(change),
    }


# --- timetable -------------------------------------------------------------


@jarvis_tool(risk=Risk.READ)
async def list_timetable(ctx: ToolContext, unit: str = "") -> list[dict[str, Any]] | dict[str, Any]:
    """List timetable slots, optionally for one unit."""
    course_id = None
    if unit:
        try:
            course_id = (await svc.resolve_course(ctx.session, ctx.user_id, unit)).id
        except svc.AcademicError as exc:
            return _error(exc)
    rows = await svc.list_slots(ctx.session, ctx.user_id, course_id=course_id)
    return [_slot_row(slot, course) for slot, course in rows]


@jarvis_tool(risk=Risk.WRITE)
async def add_class(
    ctx: ToolContext,
    unit: str,
    days: list[str],
    start_time: str,
    end_time: str,
    venue: str = "",
) -> dict[str, Any]:
    """Add a weekly class. ``days`` are names like ["monday", "wednesday"].

    One call covers every day the class meets. Re-adding an identical slot
    returns the existing one instead of creating a duplicate.
    """
    try:
        course = await svc.resolve_course(ctx.session, ctx.user_id, unit)
        weekdays = [svc.parse_weekday(day) for day in days]
        created = await svc.create_slots(
            ctx.session,
            ctx.user_id,
            course_id=course.id,
            weekdays=weekdays,
            start_time=svc.parse_time(start_time),
            end_time=svc.parse_time(end_time),
            venue=venue or None,
        )
    except svc.AcademicError as exc:
        return _error(exc)
    change = await svc.last_undoable_change(ctx.session, ctx.user_id)
    return {
        "unit": course.code,
        "slots": [_slot_row(slot, course) for slot in created],
        **(_undo(change) if change else {}),
    }


@jarvis_tool(risk=Risk.WRITE)
async def move_class(
    ctx: ToolContext,
    unit: str = "",
    day: str = "",
    at: str = "",
    to_day: str = "",
    to_start_time: str = "",
    to_end_time: str = "",
    venue: str = "",
) -> dict[str, Any]:
    """Move or edit one existing class.

    Identify it with any combination of unit, current day and current start
    time; if more than one matches, the candidates come back so you can ask
    which one. Then give the new day and/or times.
    """
    if not any([to_day, to_start_time, to_end_time, venue]):
        return {"error": "Say what to change: a new day, new times, or a new venue."}
    try:
        slot = await svc.resolve_slot(
            ctx.session,
            ctx.user_id,
            course=unit or None,
            weekday=svc.parse_weekday(day) if day else None,
            start_time=svc.parse_time(at) if at else None,
        )
        original = _slot_row(
            slot, await svc.resolve_course(ctx.session, ctx.user_id, slot.course_id)
        )
        new_start = svc.parse_time(to_start_time) if to_start_time else None
        new_end = svc.parse_time(to_end_time) if to_end_time else None
        # "Move that class to 10" means the whole class moves, not that it now
        # ends the moment it starts. Keep the original length unless an explicit
        # end time was given.
        if new_start is not None and new_end is None:
            length = datetime.combine(date.min, slot.end_time) - datetime.combine(
                date.min, slot.start_time
            )
            new_end = (datetime.combine(date.min, new_start) + length).time()
        updated = await svc.update_slot(
            ctx.session,
            ctx.user_id,
            slot.id,
            weekday=svc.parse_weekday(to_day) if to_day else None,
            start_time=new_start,
            end_time=new_end,
            venue=venue or None,
        )
        course = await svc.resolve_course(ctx.session, ctx.user_id, updated.course_id)
    except svc.AcademicError as exc:
        return _error(exc)
    change = await svc.last_undoable_change(ctx.session, ctx.user_id)
    return {
        "before": original,
        "after": _slot_row(updated, course),
        **(_undo(change) if change else {}),
    }


@jarvis_tool(risk=Risk.WRITE)
async def delete_class(
    ctx: ToolContext, unit: str = "", day: str = "", at: str = ""
) -> dict[str, Any]:
    """Delete one timetable slot, identified by unit, day and/or start time."""
    try:
        slot = await svc.resolve_slot(
            ctx.session,
            ctx.user_id,
            course=unit or None,
            weekday=svc.parse_weekday(day) if day else None,
            start_time=svc.parse_time(at) if at else None,
        )
        course = await svc.resolve_course(ctx.session, ctx.user_id, slot.course_id)
        removed = _slot_row(slot, course)
        change = await svc.delete_slot(ctx.session, ctx.user_id, slot.id)
    except svc.AcademicError as exc:
        return _error(exc)
    return {"deleted": removed, **_undo(change)}


# --- assessments -----------------------------------------------------------


@jarvis_tool(risk=Risk.READ)
async def list_deadlines(ctx: ToolContext, unit: str = "") -> list[dict[str, Any]] | dict[str, Any]:
    """List every recorded CAT, assignment, exam and project."""
    course_id = None
    if unit:
        try:
            course_id = (await svc.resolve_course(ctx.session, ctx.user_id, unit)).id
        except svc.AcademicError as exc:
            return _error(exc)
    rows = await svc.list_assessments(ctx.session, ctx.user_id, course_id=course_id)
    return [_assessment_row(item, course) for item, course in rows]


@jarvis_tool(risk=Risk.WRITE)
async def add_deadline(
    ctx: ToolContext,
    unit: str,
    kind: str,
    date: str,
    title: str = "",
    due_time: str = "",
    weight: float = 0.0,
    notes: str = "",
) -> dict[str, Any]:
    """Record a CAT, assignment, exam or project.

    ``kind`` is one of cat, assignment, exam, project. ``date`` is YYYY-MM-DD.
    Weight is optional — record the deadline as soon as it is known and add the
    percentage later rather than waiting for it.
    """
    try:
        course = await svc.resolve_course(ctx.session, ctx.user_id, unit)
        row = await svc.create_assessment(
            ctx.session,
            ctx.user_id,
            course_id=course.id,
            kind=kind,
            assessment_date=svc.parse_date(date),
            title=title or None,
            due_time=svc.parse_time(due_time) if due_time else None,
            weight=weight or None,
            notes=notes or None,
        )
    except svc.AcademicError as exc:
        return _error(exc)
    return _assessment_row(row, course)


@jarvis_tool(risk=Risk.WRITE)
async def update_deadline(
    ctx: ToolContext,
    unit: str = "",
    title: str = "",
    on_date: str = "",
    kind: str = "",
    new_date: str = "",
    new_time: str = "",
    new_title: str = "",
    weight: float = 0.0,
    notes: str = "",
) -> dict[str, Any]:
    """Change a recorded deadline: move its date, set its weight, retitle it."""
    if not any([new_date, new_time, new_title, weight, notes]):
        return {"error": "Say what to change: a new date, time, title, weight or notes."}
    try:
        item = await svc.resolve_assessment(
            ctx.session,
            ctx.user_id,
            course=unit or None,
            title=title or None,
            on_date=svc.parse_date(on_date) if on_date else None,
            kind=kind or None,
        )
        updated = await svc.update_assessment(
            ctx.session,
            ctx.user_id,
            item.id,
            assessment_date=svc.parse_date(new_date) if new_date else None,
            due_time=svc.parse_time(new_time) if new_time else None,
            title=new_title or None,
            weight=weight or None,
            notes=notes or None,
        )
        course = await svc.resolve_course(ctx.session, ctx.user_id, updated.course_id)
    except svc.AcademicError as exc:
        return _error(exc)
    return _assessment_row(updated, course)


@jarvis_tool(risk=Risk.WRITE)
async def delete_deadline(
    ctx: ToolContext, unit: str = "", title: str = "", on_date: str = "", kind: str = ""
) -> dict[str, Any]:
    """Delete one recorded deadline."""
    try:
        item = await svc.resolve_assessment(
            ctx.session,
            ctx.user_id,
            course=unit or None,
            title=title or None,
            on_date=svc.parse_date(on_date) if on_date else None,
            kind=kind or None,
        )
        course = await svc.resolve_course(ctx.session, ctx.user_id, item.course_id)
        removed = _assessment_row(item, course)
        change = await svc.delete_assessment(ctx.session, ctx.user_id, item.id)
    except svc.AcademicError as exc:
        return _error(exc)
    return {"deleted": removed, **_undo(change)}


# --- deterministic reads ---------------------------------------------------


@jarvis_tool(risk=Risk.READ)
async def get_setup_state(ctx: ToolContext) -> dict[str, Any]:
    """What the user's semester still needs before Jarvis is useful.

    Use this to decide what to ask next during onboarding, instead of asking
    for things that are already recorded.
    """
    state = await svc.onboarding_state(ctx.session, ctx.user_id)
    return {
        "complete": state.complete,
        "next_step": state.next_step,
        "has_profile": state.has_profile,
        "has_timezone": state.has_timezone,
        "has_semester": state.has_semester,
        "unit_count": state.unit_count,
        "timetable_slot_count": state.slot_count,
        "deadline_count": state.assessment_count,
    }


# --- undo ------------------------------------------------------------------


@jarvis_tool(risk=Risk.READ)
async def list_recent_changes(ctx: ToolContext, limit: int = 5) -> list[dict[str, Any]]:
    """The last few changes made, newest first, and whether each was undone."""
    rows = await svc.recent_changes(ctx.session, ctx.user_id, limit=max(1, min(limit, 20)))
    return [
        {
            "change_id": row.id,
            "summary": row.summary,
            "action": row.action,
            "entity_type": row.entity_type,
            "at": row.created_at.isoformat() if row.created_at else None,
            "undone": row.undone_at is not None,
        }
        for row in rows
    ]


@jarvis_tool(risk=Risk.WRITE)
async def undo_last_change(ctx: ToolContext, change_id: str = "") -> dict[str, Any]:
    """Reverse a change. Defaults to the most recent one.

    Restores whatever a delete hid — including everything it cascaded to — or
    puts back the previous values of an edit.
    """
    try:
        entry = await svc.undo_change(ctx.session, ctx.user_id, change_id or None)
    except svc.AcademicError as exc:
        return _error(exc)
    return {"undone": entry.summary, "change_id": entry.id}
