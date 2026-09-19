"""M7's second half: due reviews are planned, not only counted.

The FSRS queue knew what was due; the blocker never heard about it. These pin
the seam: verified due reviews become one candidate per unit, score on the
same components as everything else, and land in the day as a block the phone
and the console both render.
"""

from __future__ import annotations

from datetime import UTC, date, datetime, time, timedelta
from zoneinfo import ZoneInfo

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Course, Question, ReviewState, StudyPlanItem, StudyTask
from app.planner.service import REVIEW_KIND, generate_plan, record_session, reviews_due
from app.planner.weights import DEFAULT

NAIROBI = ZoneInfo("Africa/Nairobi")
MONDAY = date(2026, 9, 7)
MORNING = datetime.combine(MONDAY, time(7, 0), tzinfo=NAIROBI).astimezone(UTC)


async def _unit(session: AsyncSession, course_id: str = "c-451", code: str = "COSC 451") -> Course:
    course = Course(id=course_id, user_id="brian", code=code, title="Databases", semester="Y4S1")
    session.add(course)
    await session.commit()
    return course


async def _due(
    session: AsyncSession,
    *,
    count: int,
    course_id: str | None = "c-451",
    overdue_by: timedelta = timedelta(0),
    verified: bool = True,
    prefix: str = "q",
) -> None:
    for i in range(count):
        question = Question(
            id=f"{prefix}{i}",
            user_id="brian",
            course_id=course_id,
            text=f"Question {i}",
            verified_by_user=verified,
        )
        session.add(question)
        session.add(
            ReviewState(
                user_id="brian",
                question_id=question.id,
                due_at=MORNING - overdue_by,
                card_json="{}",
            )
        )
    await session.commit()


async def test_due_reviews_become_a_block_with_the_unit_and_the_reason(
    db_session: AsyncSession,
) -> None:
    await _unit(db_session)
    await _due(db_session, count=5, overdue_by=timedelta(days=2))

    plan = await generate_plan(db_session, "brian", day=MONDAY, now=MORNING)

    reviews = [item for item in plan.items if item.kind == REVIEW_KIND]
    assert len(reviews) == 1
    block = reviews[0]
    assert block.title == "Review 5 due questions · COSC 451"
    assert block.course_id == "c-451"
    assert block.task_id is None, "a review block has no task behind it"
    # Five questions at four minutes is under the minimum block, so it is
    # rounded up to a sitting worth starting rather than a token slot.
    assert block.minutes == DEFAULT.day.min_block_minutes
    assert block.reasons[0] == "overdue by 2d"
    assert block.components["deadline_urgency"] == 1.0
    # The strip still counts them; that number did not change meaning.
    assert await reviews_due(db_session, "brian", now=MORNING) == 5


async def test_a_mountain_of_reviews_asks_for_one_sitting_not_the_day(
    db_session: AsyncSession,
) -> None:
    await _unit(db_session)
    await _due(db_session, count=100)

    plan = await generate_plan(db_session, "brian", day=MONDAY, now=MORNING)

    block = next(item for item in plan.items if item.kind == REVIEW_KIND)
    assert block.minutes == DEFAULT.day.max_block_minutes
    assert block.title == "Review 100 due questions · COSC 451"
    assert block.reasons[0] == "due now"


async def test_unverified_questions_are_not_scheduled(db_session: AsyncSession) -> None:
    """Same rule as every other signal: a suggestion does not become a plan."""
    await _unit(db_session)
    await _due(db_session, count=4, verified=False)

    plan = await generate_plan(db_session, "brian", day=MONDAY, now=MORNING)

    assert not [item for item in plan.items if item.kind == REVIEW_KIND]
    assert plan.items == []


async def test_nothing_due_means_no_review_block(db_session: AsyncSession) -> None:
    await _unit(db_session)
    await _due(db_session, count=3, overdue_by=timedelta(days=-1))  # due tomorrow

    plan = await generate_plan(db_session, "brian", day=MONDAY, now=MORNING)

    assert plan.items == []


async def test_each_unit_gets_its_own_block_and_the_run_records_both(
    db_session: AsyncSession,
) -> None:
    await _unit(db_session, "c-451", "COSC 451")
    await _unit(db_session, "c-464", "COSC 464")
    await _due(db_session, count=2, course_id="c-451", prefix="a")
    await _due(db_session, count=9, course_id="c-464", prefix="b", overdue_by=timedelta(days=1))

    plan = await generate_plan(db_session, "brian", day=MONDAY, now=MORNING)

    titles = sorted(item.title for item in plan.items if item.kind == REVIEW_KIND)
    assert titles == ["Review 2 due questions · COSC 451", "Review 9 due questions · COSC 464"]
    # The run logs every candidate, and the candidate's identity is its unit.
    assert {e["task_id"] for e in plan.unscheduled} == set()


async def test_reviews_compete_with_tasks_and_a_deadline_wins_the_morning(
    db_session: AsyncSession,
) -> None:
    await _unit(db_session)
    db_session.add(
        StudyTask(
            id="t1",
            user_id="brian",
            course_id="c-451",
            title="Read chapter 3",
            kind="reading",
            estimated_minutes=60,
            remaining_minutes=60,
        )
    )
    await db_session.commit()
    await _due(db_session, count=6, overdue_by=timedelta(days=1))

    plan = await generate_plan(db_session, "brian", day=MONDAY, now=MORNING)

    assert [item.kind for item in plan.items][0] == REVIEW_KIND, (
        "an overdue review outranks a task with no deadline"
    )
    assert {item.kind for item in plan.items} == {REVIEW_KIND, "reading"}


async def test_finishing_a_review_block_touches_no_task(db_session: AsyncSession) -> None:
    await _unit(db_session)
    await _due(db_session, count=3)
    plan = await generate_plan(db_session, "brian", day=MONDAY, now=MORNING)
    block = next(item for item in plan.items if item.kind == REVIEW_KIND)

    recorded = await record_session(
        db_session, "brian", plan_item_id=block.id, outcome="completed", actual_minutes=20
    )

    assert recorded is not None and recorded.task_id is None
    row = (await db_session.execute(select(StudyPlanItem))).scalars().one()
    assert row.status == "done"
