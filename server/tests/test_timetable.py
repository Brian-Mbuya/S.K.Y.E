"""Timezone-aware timetable and inclusive deadline queries."""

from datetime import UTC, date, datetime, time

from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.service import next_class, today_classes, upcoming_deadlines
from app.models import Assessment, Course, Profile, TimetableEvent


async def _seed_course(session: AsyncSession) -> Course:
    course = Course(
        user_id="brian", code="CSC 401", title="Artificial Intelligence", semester="Y4S1"
    )
    session.add(course)
    await session.flush()
    return course


async def test_today_respects_user_timezone(db_session: AsyncSession) -> None:
    course = await _seed_course(db_session)
    db_session.add(Profile(user_id="brian", tz="Africa/Nairobi"))
    db_session.add(
        TimetableEvent(
            user_id="brian",
            course_id=course.id,
            weekday=0,
            start_time=time(8),
            end_time=time(10),
            tz="Africa/Nairobi",
        )
    )
    await db_session.flush()

    # Sunday UTC, but already Monday in Nairobi.
    rows = await today_classes(db_session, "brian", now=datetime(2026, 9, 6, 21, 30, tzinfo=UTC))

    assert [row["course_code"] for row in rows] == ["CSC 401"]
    assert rows[0]["starts_at"] == "2026-09-07T08:00:00+03:00"


async def test_next_class_is_correct_friday_evening_and_sunday(
    db_session: AsyncSession,
) -> None:
    course = await _seed_course(db_session)
    db_session.add_all(
        [
            TimetableEvent(
                user_id="brian",
                course_id=course.id,
                weekday=4,
                start_time=time(10),
                end_time=time(11),
                tz="Africa/Nairobi",
                venue="Lab 2",
            ),
            TimetableEvent(
                user_id="brian",
                course_id=course.id,
                weekday=6,
                start_time=time(14),
                end_time=time(15),
                tz="Africa/Nairobi",
                venue="Library",
            ),
        ]
    )
    await db_session.flush()

    friday_evening = datetime(2026, 9, 4, 17, 0, tzinfo=UTC)  # 20:00 Nairobi
    sunday_evening = datetime(2026, 9, 6, 13, 0, tzinfo=UTC)  # 16:00 Nairobi

    sunday = await next_class(db_session, "brian", now=friday_evening)
    friday = await next_class(db_session, "brian", now=sunday_evening)

    assert sunday is not None and sunday["venue"] == "Library"
    assert sunday["starts_at"] == "2026-09-06T14:00:00+03:00"
    assert friday is not None and friday["venue"] == "Lab 2"
    assert friday["starts_at"] == "2026-09-11T10:00:00+03:00"


async def test_deadline_window_is_inclusive(db_session: AsyncSession) -> None:
    course = await _seed_course(db_session)
    db_session.add(Profile(user_id="brian", tz="Africa/Nairobi"))
    db_session.add_all(
        [
            Assessment(
                user_id="brian",
                course_id=course.id,
                kind="CAT 1",
                weight=20,
                assessment_date=date(2026, 9, 7),
            ),
            Assessment(
                user_id="brian",
                course_id=course.id,
                kind="Project",
                weight=30,
                assessment_date=date(2026, 9, 14),
            ),
            Assessment(
                user_id="brian",
                course_id=course.id,
                kind="Outside",
                weight=10,
                assessment_date=date(2026, 9, 15),
            ),
        ]
    )
    await db_session.flush()

    rows = await upcoming_deadlines(
        db_session, "brian", days=7, now=datetime(2026, 9, 7, 6, tzinfo=UTC)
    )

    assert [row["kind"] for row in rows] == ["CAT 1", "Project"]
