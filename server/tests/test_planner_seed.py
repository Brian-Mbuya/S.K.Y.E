"""The planner gives itself work from what it already knows.

Unconfirmed questions become a verify task per unit; a deadline inside three
weeks becomes a revision task sized by its weight. Both are idempotent, both
retire themselves when their reason is gone, and neither touches a task the
owner wrote. The point of the whole thing is the last test: a semester with
papers read and a CAT on the calendar is never a "fully open" day.
"""

from __future__ import annotations

from datetime import UTC, date, datetime, time, timedelta
from zoneinfo import ZoneInfo

import pytest
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Assessment, Course, Question, StudyTask
from app.planner.seed import (
    REVISION_KIND,
    VERIFY_KIND,
    revision_minutes,
    seed_tasks,
    verify_minutes,
)
from app.planner.service import ensure_plan, generate_plan

NAIROBI = ZoneInfo("Africa/Nairobi")
SUNDAY = date(2026, 9, 20)
NOW = datetime.combine(SUNDAY, time(9, 0), tzinfo=NAIROBI).astimezone(UTC)


async def _unit(session: AsyncSession, code: str = "COSC 434") -> Course:
    course = Course(user_id="brian", code=code, title=code, semester="Y4S1")
    session.add(course)
    await session.flush()
    return course


async def _questions(
    session: AsyncSession, course: Course, n: int, *, verified: bool = False
) -> None:
    for index in range(n):
        session.add(
            Question(
                user_id="brian",
                course_id=course.id,
                number=str(index + 1),
                text=f"Question {index + 1}",
                verified_by_user=verified,
            )
        )
    await session.flush()


async def _open_tasks(session: AsyncSession, kind: str | None = None) -> list[StudyTask]:
    query = select(StudyTask).where(
        StudyTask.user_id == "brian", StudyTask.status == "open", StudyTask.deleted_at.is_(None)
    )
    if kind:
        query = query.where(StudyTask.kind == kind)
    return list((await session.scalars(query)).all())


def test_minutes_are_bounded() -> None:
    assert verify_minutes(1) == 25
    assert verify_minutes(20) == 25
    assert verify_minutes(180) == 30
    assert verify_minutes(900) == 45
    assert revision_minutes(None) == 60
    assert revision_minutes(30) == 180
    assert revision_minutes(70) == 420
    assert revision_minutes(1000) == 600


@pytest.mark.asyncio
async def test_unverified_questions_seed_one_task_per_unit(db_session: AsyncSession) -> None:
    a = await _unit(db_session, "COSC 434")
    b = await _unit(db_session, "COSC 472")
    c = await _unit(db_session, "COSC 451")
    await _questions(db_session, a, 20)
    await _questions(db_session, b, 3)
    await _questions(db_session, c, 5, verified=True)  # nothing to do here

    assert await seed_tasks(db_session, "brian", now=NOW) == 2
    tasks = {t.course_id: t for t in await _open_tasks(db_session, VERIFY_KIND)}
    assert set(tasks) == {a.id, b.id}
    assert tasks[a.id].title == "Verify 20 questions · COSC 434"
    assert tasks[b.id].title == "Verify 3 questions · COSC 472"
    assert tasks[a.id].estimated_minutes == 25

    # Running again changes nothing.
    assert await seed_tasks(db_session, "brian", now=NOW) == 0
    assert len(await _open_tasks(db_session, VERIFY_KIND)) == 2


@pytest.mark.asyncio
async def test_the_verify_task_follows_the_backlog_and_retires_itself(
    db_session: AsyncSession,
) -> None:
    course = await _unit(db_session)
    await _questions(db_session, course, 4)
    await seed_tasks(db_session, "brian", now=NOW)
    (task,) = await _open_tasks(db_session, VERIFY_KIND)

    rows = list((await db_session.scalars(select(Question))).all())
    for question in rows[:3]:
        question.verified_by_user = True
    await db_session.flush()
    await seed_tasks(db_session, "brian", now=NOW)
    await db_session.refresh(task)
    assert task.title == "Verify 1 question · COSC 434"
    assert task.status == "open"

    rows[3].verified_by_user = True
    await db_session.flush()
    await seed_tasks(db_session, "brian", now=NOW)
    await db_session.refresh(task)
    assert task.status == "done"
    assert task.remaining_minutes == 0
    assert await _open_tasks(db_session, VERIFY_KIND) == []


@pytest.mark.asyncio
async def test_a_deadline_seeds_revision_unless_the_owner_already_planned_it(
    db_session: AsyncSession,
) -> None:
    course = await _unit(db_session)
    cat = Assessment(
        user_id="brian",
        course_id=course.id,
        kind="cat",
        title="CAT 1",
        weight=30.0,
        assessment_date=SUNDAY + timedelta(days=10),
    )
    far = Assessment(
        user_id="brian",
        course_id=course.id,
        kind="exam",
        title="Exam",
        weight=70.0,
        assessment_date=SUNDAY + timedelta(days=60),
    )
    db_session.add_all([cat, far])
    await db_session.flush()

    assert await seed_tasks(db_session, "brian", now=NOW) == 1
    (task,) = await _open_tasks(db_session, REVISION_KIND)
    assert task.title == "Revise COSC 434 · CAT 1"
    assert task.assessment_id == cat.id
    assert task.estimated_minutes == 180

    # The owner's own task for another deadline is respected, not doubled.
    mine = Assessment(
        user_id="brian",
        course_id=course.id,
        kind="assignment",
        title="Assignment 2",
        weight=10.0,
        assessment_date=SUNDAY + timedelta(days=5),
    )
    db_session.add(mine)
    await db_session.flush()
    db_session.add(
        StudyTask(
            user_id="brian",
            course_id=course.id,
            assessment_id=mine.id,
            title="Finish the report",
            kind="assignment",
            estimated_minutes=90,
            remaining_minutes=90,
        )
    )
    await db_session.flush()
    assert await seed_tasks(db_session, "brian", now=NOW) == 0
    assert {t.title for t in await _open_tasks(db_session)} == {
        "Revise COSC 434 · CAT 1",
        "Finish the report",
    }

    # Once the CAT has passed, the seeded task goes; the owner's stays.
    later = NOW + timedelta(days=11)
    await seed_tasks(db_session, "brian", now=later)
    assert {t.title for t in await _open_tasks(db_session)} == {"Finish the report"}


@pytest.mark.asyncio
async def test_a_semester_with_papers_read_is_never_a_fully_open_day(
    db_session: AsyncSession, planner_at_morning: datetime
) -> None:
    today = planner_at_morning.date()
    course = await _unit(db_session)
    await _questions(db_session, course, 20)
    db_session.add(
        Assessment(
            user_id="brian",
            course_id=course.id,
            kind="cat",
            title="CAT 1",
            weight=30.0,
            assessment_date=today + timedelta(days=12),
        )
    )
    await db_session.flush()

    # Planned once with nothing to do — the shape of the "990 min free" day.
    empty = await generate_plan(db_session, "brian", day=today)
    assert empty.items == []

    plan, built = await ensure_plan(db_session, "brian", day=today)
    assert built
    titles = {item.title for item in plan.items}
    assert "Verify 20 questions · COSC 434" in titles
    assert "Revise COSC 434 · CAT 1" in titles

    # And the next view is a read, not another rebuild.
    same, built = await ensure_plan(db_session, "brian", day=today)
    assert not built
    assert [item.id for item in same.items] == [item.id for item in plan.items]
