"""Seed Brian's stated routine and the current Semester 1 timetable.

This is an owner-stated baseline, not fabricated sensor history.  It gives Jarvis
useful priors immediately while keeping observed ContextEvent history honest.
Run from server/:

    uv run python -m scripts.seed_brian_routine

Re-running is idempotent for preferences, memories, courses, and timetable rows.

By default only the routine (preferences and memories) is written. The
semester, courses and timetable in the seed file are written only with
``--timetable``: the live timetable was verified against the university's
PDF on 2026-09-20 and this file's Wednesday disagrees with it (it has COSC
435 at 10:00, COSC 464 at 13:00, COSC 428 at 16:00; the verified order is
428, 435, 464). Writing it blind would put twelve slots on the screen.
"""

from __future__ import annotations

import argparse
import asyncio
import json
from datetime import time
from pathlib import Path
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import get_settings
from app.db import SessionLocal
from app.models import Course, Memory, MemorySource, Preference, Profile, Semester, TimetableEvent

SOURCE_ID = "brian-routine-seed-2026-09-20"
DATA_FILE = Path(__file__).resolve().parents[1] / "profile" / "brian-routine-seed.json"


def _clock(value: str) -> time:
    hour, minute = (int(part) for part in value.split(":"))
    return time(hour, minute)


async def main() -> None:
    parser = argparse.ArgumentParser(
        description="Seed the stated routine; --timetable for the rest."
    )
    parser.add_argument(
        "--timetable", action="store_true", help="also write the semester, courses and slots"
    )
    args = parser.parse_args()
    settings = get_settings()
    user_id = settings.jarvis_user_id
    data = json.loads(DATA_FILE.read_text(encoding="utf-8"))
    semester_label = data["semester"]["label"]

    async with SessionLocal() as session:
        if not args.timetable:
            await _seed_routine(session, user_id, data)
            await session.commit()
            print(f"Seeded routine preferences and memories for {user_id} (timetable untouched).")
            return
        # Profile / timezone.
        profile = (
            await session.execute(select(Profile).where(Profile.user_id == user_id))
        ).scalar_one_or_none()
        if profile is None:
            session.add(Profile(user_id=user_id, display_name="Brian", tz=data["timezone"]))
        else:
            profile.tz = data["timezone"]

        # Current semester marker.
        semester = (
            await session.execute(
                select(Semester).where(
                    Semester.user_id == user_id,
                    Semester.label == semester_label,
                    Semester.deleted_at.is_(None),
                )
            )
        ).scalar_one_or_none()
        if semester is None:
            session.add(
                Semester(
                    user_id=user_id,
                    label=semester_label,
                    is_current=True,
                )
            )
        else:
            semester.is_current = True

        # Courses.
        courses: dict[str, Course] = {}
        for item in data["semester"]["courses"]:
            course = (
                await session.execute(
                    select(Course).where(
                        Course.user_id == user_id,
                        Course.code == item["code"],
                        Course.semester == semester_label,
                        Course.deleted_at.is_(None),
                    )
                )
            ).scalar_one_or_none()
            if course is None:
                course = Course(
                    user_id=user_id,
                    code=item["code"],
                    title=item["title"],
                    semester=semester_label,
                )
                session.add(course)
                await session.flush()
            else:
                course.title = item["title"]
            courses[item["code"]] = course

        # Weekly class commitments.
        for item in data["semester"]["timetable"]:
            event = (
                await session.execute(
                    select(TimetableEvent).where(
                        TimetableEvent.user_id == user_id,
                        TimetableEvent.client_event_id == item["id"],
                    )
                )
            ).scalar_one_or_none()
            if event is None:
                event = TimetableEvent(
                    user_id=user_id,
                    course_id=courses[item["course"]].id,
                    weekday=int(item["weekday"]),
                    start_time=_clock(item["start"]),
                    end_time=_clock(item["end"]),
                    venue=item["venue"],
                    tz=data["timezone"],
                    client_event_id=item["id"],
                )
                session.add(event)
            else:
                event.course_id = courses[item["course"]].id
                event.weekday = int(item["weekday"])
                event.start_time = _clock(item["start"])
                event.end_time = _clock(item["end"])
                event.venue = item["venue"]
                event.tz = data["timezone"]
                event.deleted_at = None

        await _seed_routine(session, user_id, data)
        await session.commit()

        print(f"Seeded routine preferences, memories, and timetable for {user_id}.")
        print(f"Semester: {semester_label}")
        print(f"Timetable rows: {len(data['semester']['timetable'])}")
        print("Owner-stated routines are priors; no fake sensor history was created.")


async def _seed_routine(session: AsyncSession, user_id: str, data: dict[str, Any]) -> None:
    if True:
        # Store routine rules as structured preferences.  These are priors for
        # planning; sensor evidence can later supersede them.
        routine = data["routine"]
        preferences = {
            "routine.gym": routine["gym"],
            "routine.meals": routine["meals"],
            "routine.revision": routine["revision"],
            "routine.morning": routine["morning"],
            "routine.night": routine["night"],
            "routine.location_rules": routine["location_rules"],
            "routine.baseline_source": {
                "kind": "owner_stated",
                "source_id": SOURCE_ID,
            },
        }
        for key, value in preferences.items():
            existing = (
                await session.execute(
                    select(Preference).where(
                        Preference.user_id == user_id,
                        Preference.key == key,
                    )
                )
            ).scalar_one_or_none()
            if existing is None:
                session.add(Preference(user_id=user_id, key=key, value=value))
            else:
                existing.value = value

        # Durable memories make the same information recallable even when a
        # caller asks in ordinary language rather than querying preferences.
        facts = [
            (
                "Brian trains at the gym Monday through Saturday, preferably in the "
                "early morning, adjusting around classes."
            ),
            (
                "Brian's routine includes breakfast daily and supper daily; he starts "
                "preparing supper around 17:30 when classes allow."
            ),
            (
                "Brian wants one revision opportunity each day, placed around his "
                "classes in the best available free window."
            ),
            (
                "Brian's morning routine targets a 06:30 wake time but shifts earlier "
                "when an early class or gym session requires it."
            ),
            (
                "Brian's nighttime routine starts around 21:30; bedtime and the "
                "needed sleep duration are adaptive to screen time and recent sleep."
            ),
            (
                "Brian prefers task locations to match the task: classes at the "
                "lecture hall, revision at the library or home, gym at the gym, "
                "meals and sleep at the hostel, school administration on campus, "
                "and errands in town."
            ),
        ]
        for fact in facts:
            held = (
                await session.execute(
                    select(Memory)
                    .join(MemorySource, MemorySource.memory_id == Memory.id)
                    .where(
                        Memory.user_id == user_id,
                        Memory.content == fact,
                        MemorySource.source_type == "import",
                        MemorySource.source_id == SOURCE_ID,
                    )
                    .limit(1)
                )
            ).scalar_one_or_none()
            if held is None:
                memory = Memory(
                    user_id=user_id,
                    content=fact,
                    kind="profile",
                    importance=7,
                )
                session.add(memory)
                await session.flush()
                session.add(
                    MemorySource(
                        user_id=user_id,
                        memory_id=memory.id,
                        source_type="import",
                        source_id=SOURCE_ID,
                        source_time=None,
                        relation="stated",
                        excerpt=fact,
                    )
                )


if __name__ == "__main__":
    asyncio.run(main())
