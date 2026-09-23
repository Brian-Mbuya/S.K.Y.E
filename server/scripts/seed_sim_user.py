"""Give the emulator its own Jarvis user, so a simulation never touches Brian's (2026-09-23).

Until today `scripts/sim.sh connect` minted a token for the real user, so every
message, reminder and place the emulator was fed landed in Brian's data on the
Dell — and his phone pulled it down: a fake "COSC 472 — online class" rang at
09:00, a fake COSC 451 CAT planned his revision, and the emulator's GYM/HOME
readings interleaved with his real ones. The emulator now runs as user `sim`.

This copies the *shape* of Brian's semester — the live courses, their weekly
slots, the current semester and the timezone — into `sim`, so a simulation
still sees a real week. It never copies reminders, tasks, assessments, money
or context: those are what a test creates, and they stay under `sim`.

Run from server/ (idempotent; wipes and re-copies the sim user's timetable):

    uv run python -m scripts.seed_sim_user
    uv run python -m scripts.seed_sim_user --purge   # remove everything sim wrote
"""

from __future__ import annotations

import argparse
import asyncio
import uuid

from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import get_settings
from app.db import SessionLocal
from app.models import (
    Assessment,
    ContextEvent,
    Course,
    Preference,
    Profile,
    Recommendation,
    Reminder,
    ReminderFire,
    Semester,
    Task,
    TimetableEvent,
)

SIM_USER = "sim"

# Everything a simulation can write, wiped on --purge (and before a re-seed).
SIM_WRITES = (
    TimetableEvent,
    Assessment,
    Reminder,
    Task,
    ContextEvent,
    Recommendation,
    Course,
    Preference,
    Semester,
)


async def purge(session: AsyncSession) -> dict[str, int]:
    counts: dict[str, int] = {}
    # A reminder the Dell already fired has fire rows pointing at it; they go first.
    fired = await session.execute(
        delete(ReminderFire).where(
            ReminderFire.reminder_id.in_(select(Reminder.id).where(Reminder.user_id == SIM_USER))
        )
    )
    counts["reminder_fires"] = getattr(fired, "rowcount", 0) or 0
    for model in SIM_WRITES:
        result = await session.execute(delete(model).where(model.user_id == SIM_USER))
        counts[model.__tablename__] = getattr(result, "rowcount", 0) or 0
    return counts


async def seed() -> dict[str, int]:
    owner = get_settings().jarvis_user_id
    if owner == SIM_USER:
        raise SystemExit("JARVIS_USER_ID is 'sim' — refusing to copy a user onto itself.")
    async with SessionLocal() as session:
        await purge(session)
        semesters = (
            (
                await session.execute(
                    select(Semester).where(Semester.user_id == owner, Semester.deleted_at.is_(None))
                )
            )
            .scalars()
            .all()
        )
        for s in semesters:
            session.add(
                Semester(
                    id=uuid.uuid4().hex,
                    user_id=SIM_USER,
                    label=s.label,
                    starts_on=s.starts_on,
                    ends_on=s.ends_on,
                    is_current=s.is_current,
                )
            )
        courses = (
            (
                await session.execute(
                    select(Course).where(Course.user_id == owner, Course.deleted_at.is_(None))
                )
            )
            .scalars()
            .all()
        )
        ids: dict[str, str] = {}
        for c in courses:
            ids[c.id] = uuid.uuid4().hex
            session.add(
                Course(
                    id=ids[c.id],
                    user_id=SIM_USER,
                    code=c.code,
                    title=c.title,
                    semester=c.semester,
                    credit_hours=c.credit_hours,
                    lecturer=c.lecturer,
                )
            )
        await session.flush()
        slots = (
            (
                await session.execute(
                    select(TimetableEvent).where(
                        TimetableEvent.user_id == owner,
                        TimetableEvent.deleted_at.is_(None),
                        TimetableEvent.course_id.in_(list(ids) or [""]),
                    )
                )
            )
            .scalars()
            .all()
        )
        for t in slots:
            session.add(
                TimetableEvent(
                    id=uuid.uuid4().hex,
                    user_id=SIM_USER,
                    course_id=ids[t.course_id],
                    weekday=t.weekday,
                    start_time=t.start_time,
                    end_time=t.end_time,
                    venue=t.venue,
                    tz=t.tz,
                )
            )
        profile = (
            (await session.execute(select(Profile).where(Profile.user_id == owner)))
            .scalars()
            .first()
        )
        existing = (
            (await session.execute(select(Profile).where(Profile.user_id == SIM_USER)))
            .scalars()
            .first()
        )
        if existing is None:
            session.add(
                Profile(
                    id=uuid.uuid4().hex,
                    user_id=SIM_USER,
                    display_name="Simulator",
                    tz=profile.tz if profile else "Africa/Nairobi",
                )
            )
        await session.commit()
        return {"semesters": len(semesters), "courses": len(courses), "slots": len(slots)}


async def main() -> None:
    parser = argparse.ArgumentParser(description="Seed or purge the emulator's own Jarvis user.")
    parser.add_argument(
        "--purge", action="store_true", help="Delete everything the sim user wrote."
    )
    args = parser.parse_args()
    if args.purge:
        async with SessionLocal() as session:
            counts = await purge(session)
            await session.commit()
        print("purged sim:", counts)
        return
    print("seeded sim from the owner's semester:", await seed())


if __name__ == "__main__":
    asyncio.run(main())
