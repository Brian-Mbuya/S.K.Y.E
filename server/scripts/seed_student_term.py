"""A typical student's term, so the screen has more than three things a day.

    uv run python -m scripts.seed_student_term            # write the term
    uv run python -m scripts.seed_student_term --purge    # remove every seeded row

The timetable and the routine give a day its shape; what they do not give is
the rest of a student's life — the CAT in week seven, the assignment due on
Friday, the project proposal, the group meeting, rent on the first, the call
home on Sunday, the logbook to print. This writes a plausible term of those
against the live courses, dated from the semester's first Monday:

- per taught unit: assignment 1 (week 5–6), CAT 1 (week 7, in the class
  slot), CAT 2 (week 12), the exam (weeks 14–15);
- the project unit (COSC 482): proposal, progress report, final report;
- a handful of pending tasks and a few reminders, one of them weekly.

Everything it writes is marked — ``notes = "seed"`` on assessments,
``detail = "test data"`` on tasks, ``client_event_id = "seed:…"`` on
reminders — and idempotent on those marks, so it can be re-run or purged in
one command. It never touches a real row.
"""

from __future__ import annotations

import argparse
import asyncio
from datetime import date, datetime, time, timedelta
from zoneinfo import ZoneInfo

from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import get_settings
from app.db import SessionLocal
from app.models import Assessment, Course, Reminder, Semester, Task, TimetableEvent
from app.notifications.service import create_reminder

SEED_NOTE = "seed"
SEED_DETAIL = "test data"
SEED_EVENT = "seed:"

# Chuka's semester calendar, as the timetable report dates it: week 1 = 31 Aug 2026.
WEEK_ONE = date(2026, 8, 31)
TZ = ZoneInfo("Africa/Nairobi")

# Week, weekday offset (0 = Monday), kind, title, weight — per taught unit, spread so
# two units never land the same thing on the same day.
TAUGHT_PLAN = [
    (5, "Assignment", "Assignment 1", 10.0),
    (7, "CAT", "CAT 1", 15.0),
    (12, "CAT", "CAT 2", 15.0),
    (14, "Exam", "End of semester exam", 60.0),
]

# The project unit has a different shape: documents, not tests.
PROJECT_PLAN = [
    (6, 4, "Deadline", "Project proposal", 10.0),
    (10, 4, "Deadline", "Progress report + presentation", 30.0),
    (14, 4, "Deadline", "Final report", 60.0),
]

TASKS = [
    ("Print the COSC 451 logbook", "test data"),
    ("Buy a 1 GB data bundle", "test data"),
    ("Read chapter 3 for COSC 435", "test data"),
    ("Submit the COSC 434 assignment on the portal", "test data"),
    ("Return the library book", "test data"),
    ("Laundry", "test data"),
]

# (slug, text, day — a weekday code or a day of next month —, hour, minute, rrule)
REMINDERS: list[tuple[str, str, str | int, int, int, str | None]] = [
    ("call-mum", "Call mum", "SU", 19, 0, "FREQ=WEEKLY;BYDAY=SU"),
    ("group-meeting", "COSC 482 group meeting — library", "TH", 16, 0, "FREQ=WEEKLY;BYDAY=TH"),
    ("rent", "Pay hostel rent", 1, 10, 0, None),
    ("groceries", "Buy groceries for the week", "SA", 10, 0, "FREQ=WEEKLY;BYDAY=SA"),
]

WEEKDAYS = {"MO": 0, "TU": 1, "WE": 2, "TH": 3, "FR": 4, "SA": 5, "SU": 6}


def _week_day(week: int, weekday: int) -> date:
    return WEEK_ONE + timedelta(weeks=week - 1, days=weekday)


async def _purge(session: AsyncSession, user_id: str) -> None:
    a = await session.execute(
        delete(Assessment).where(Assessment.user_id == user_id, Assessment.notes == SEED_NOTE)
    )
    t = await session.execute(
        delete(Task).where(Task.user_id == user_id, Task.detail == SEED_DETAIL)
    )
    r = await session.execute(
        delete(Reminder).where(
            Reminder.user_id == user_id, Reminder.client_event_id.like(f"{SEED_EVENT}%")
        )
    )
    counts = [getattr(result, "rowcount", "?") for result in (a, t, r)]
    print(f"Purged {counts[0]} assessments, {counts[1]} tasks, {counts[2]} reminders.")


async def _seed(session: AsyncSession, user_id: str) -> None:
    semester = (
        await session.execute(
            select(Semester).where(Semester.user_id == user_id, Semester.is_current.is_(True))
        )
    ).scalar_one_or_none()
    label = semester.label if semester is not None else "2026.1"
    courses = (
        (
            await session.execute(
                select(Course)
                .where(
                    Course.user_id == user_id,
                    Course.semester == label,
                    Course.deleted_at.is_(None),
                )
                .order_by(Course.code)
            )
        )
        .scalars()
        .all()
    )
    if not courses:
        print("No live courses for the current semester; nothing to hang a term on.")
        return
    slots = (
        (
            await session.execute(
                select(TimetableEvent).where(
                    TimetableEvent.user_id == user_id, TimetableEvent.deleted_at.is_(None)
                )
            )
        )
        .scalars()
        .all()
    )
    slot_by_course = {s.course_id: s for s in slots}
    existing = {
        (row.course_id, row.kind, row.title)
        for row in (
            await session.execute(
                select(Assessment).where(
                    Assessment.user_id == user_id, Assessment.notes == SEED_NOTE
                )
            )
        )
        .scalars()
        .all()
    }
    added = 0
    taught = [c for c in courses if c.code != "COSC 482"]
    for index, course in enumerate(taught):
        slot = slot_by_course.get(course.id)
        for week, kind, title, weight in TAUGHT_PLAN:
            if (course.id, kind, title) in existing:
                continue
            # A CAT sits in the unit's own class slot; an assignment is due on a
            # weekday that rotates by unit so the week is not one Friday pile-up.
            if kind == "CAT" and slot is not None:
                when = _week_day(week, slot.weekday)
                due = slot.start_time
            elif kind == "Exam":
                when = _week_day(week, index % 5)
                due = time(9, 0) if index % 2 == 0 else time(14, 0)
            else:
                when = _week_day(week, (index + 1) % 5)
                due = time(17, 0)
            session.add(
                Assessment(
                    user_id=user_id,
                    course_id=course.id,
                    kind=kind,
                    title=title,
                    weight=weight,
                    assessment_date=when,
                    due_time=due,
                    notes=SEED_NOTE,
                )
            )
            added += 1
    project = next((c for c in courses if c.code == "COSC 482"), None)
    if project is not None:
        for week, weekday, kind, title, weight in PROJECT_PLAN:
            if (project.id, kind, title) in existing:
                continue
            session.add(
                Assessment(
                    user_id=user_id,
                    course_id=project.id,
                    kind=kind,
                    title=title,
                    weight=weight,
                    assessment_date=_week_day(week, weekday),
                    due_time=time(17, 0),
                    notes=SEED_NOTE,
                )
            )
            added += 1

    have_tasks = {
        row.title
        for row in (
            await session.execute(
                select(Task).where(Task.user_id == user_id, Task.detail == SEED_DETAIL)
            )
        )
        .scalars()
        .all()
    }
    tasks_added = 0
    for title, detail in TASKS:
        if title in have_tasks:
            continue
        session.add(Task(user_id=user_id, title=title, detail=detail, status="pending"))
        tasks_added += 1

    today = datetime.now(TZ).date()
    reminders_added = 0
    for slug, text, day_code, hour, minute, rrule in REMINDERS:
        if isinstance(day_code, str):
            offset = (WEEKDAYS[day_code] - today.weekday()) % 7 or 7
            first = today + timedelta(days=offset)
        else:
            first = (today.replace(day=1) + timedelta(days=32)).replace(day=day_code)
        fire_at = datetime.combine(first, time(hour, minute), tzinfo=TZ)
        _, created = await create_reminder(
            session,
            user_id,
            text=text,
            fire_at=fire_at,
            rrule=rrule,
            tz="Africa/Nairobi",
            client_event_id=f"{SEED_EVENT}{slug}",
        )
        reminders_added += int(created)
    print(
        f"Seeded {added} assessments over {len(courses)} units, {tasks_added} tasks, "
        f"{reminders_added} reminders (semester {label}, week 1 = {WEEK_ONE})."
    )


async def main() -> None:
    parser = argparse.ArgumentParser(description="Seed a typical student's term, or purge it.")
    parser.add_argument("--purge", action="store_true", help="delete every seeded row and stop")
    args = parser.parse_args()
    user_id = get_settings().jarvis_user_id
    async with SessionLocal() as session:
        if args.purge:
            await _purge(session, user_id)
        else:
            await _seed(session, user_id)
        await session.commit()


if __name__ == "__main__":
    asyncio.run(main())
