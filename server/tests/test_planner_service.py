"""The planner against real rows: generation, feedback, and the 7-day gate.

The exit gate for Phase 7 is a week of planning against a real semester with
zero collisions, zero past-scheduling, an explainable reason on every item,
manual overrides surviving regeneration, and completing or skipping visibly
changing the next day. Each of those is a test here.
"""

from __future__ import annotations

from collections.abc import AsyncIterator, Iterator
from datetime import UTC, date, datetime, time, timedelta
from zoneinfo import ZoneInfo

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app.auth.jwt import mint_token
from app.config import get_settings
from app.db import Base, get_session
from app.main import app
from app.models import (
    Assessment,
    Course,
    PlannerRun,
    StudyPlanItem,
    StudySession,
    StudyTask,
    TimetableEvent,
    TopicState,
)
from app.permissions.policy import TrustContext
from app.planner.service import generate_plan, get_plan, record_session, upcoming_plan_days
from app.tools.executor import execute_tool
from app.tools.registry import ToolContext

NAIROBI = ZoneInfo("Africa/Nairobi")
MONDAY = date(2026, 9, 7)


def _ctx(session: AsyncSession) -> ToolContext:
    return ToolContext(session=session, user_id="brian")


def _at(day: date, hour: int, minute: int = 0) -> datetime:
    return datetime.combine(day, time(hour, minute), tzinfo=NAIROBI)


@pytest.fixture
def api() -> Iterator[TestClient]:
    """A client over a database of its own, so plan rebuilds stay independent."""
    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )

    async def _session() -> AsyncIterator[AsyncSession]:
        async with engine.begin() as connection:
            await connection.run_sync(Base.metadata.create_all)
        async with async_sessionmaker(engine, expire_on_commit=False)() as session:
            yield session

    previous = app.dependency_overrides.get(get_session)
    app.dependency_overrides[get_session] = _session
    try:
        yield TestClient(app)
    finally:
        if previous is not None:
            app.dependency_overrides[get_session] = previous
        else:
            del app.dependency_overrides[get_session]


@pytest.fixture
def token() -> str:
    return mint_token(get_settings(), subject="brian")


async def _semester(session: AsyncSession) -> Course:
    """One unit with a Monday class and an assessment a week out."""
    course = Course(
        id="c-cosc434",
        user_id="brian",
        code="COSC 434",
        title="Distributed Systems",
        semester="Y4S1",
    )
    session.add(course)
    session.add(
        TimetableEvent(
            user_id="brian",
            course_id=course.id,
            weekday=0,  # Monday
            start_time=time(10, 0),
            end_time=time(12, 0),
            venue="LT3",
        )
    )
    session.add(
        Assessment(
            id="a-cat1",
            user_id="brian",
            course_id=course.id,
            kind="CAT",
            title="CAT 1",
            weight=30.0,
            assessment_date=MONDAY + timedelta(days=6),
        )
    )
    await session.commit()
    return course


async def _task(
    session: AsyncSession,
    *,
    task_id: str,
    title: str,
    minutes: int = 60,
    topic_id: str | None = None,
    assessment_id: str | None = None,
    kind: str = "revision",
) -> StudyTask:
    task = StudyTask(
        id=task_id,
        user_id="brian",
        course_id="c-cosc434",
        topic_id=topic_id,
        assessment_id=assessment_id,
        title=title,
        kind=kind,
        estimated_minutes=minutes,
        remaining_minutes=minutes,
    )
    session.add(task)
    await session.commit()
    return task


# --- generation ----------------------------------------------------------------


async def test_a_plan_avoids_the_class_and_explains_every_block(
    db_session: AsyncSession,
) -> None:
    await _semester(db_session)
    await _task(db_session, task_id="t1", title="Revise consensus", minutes=90, topic_id="tp1")

    plan = await generate_plan(
        db_session, "brian", day=MONDAY, now=_at(MONDAY, 7, 0).astimezone(UTC)
    )

    assert plan.items, "a free Monday should produce blocks"
    class_start, class_end = _at(MONDAY, 10), _at(MONDAY, 12)
    for item in plan.items:
        assert item.start_at >= _at(MONDAY, 7).astimezone(UTC)
        assert not (item.start_at < class_end and class_start < item.end_at)
        # Every item is explainable, and the reason is the arithmetic rather
        # than a sentence a model produced.
        assert item.reasons, f"{item.title} has no reason"
        assert item.components["revision_overdue"] > 0


async def test_the_run_records_what_it_saw_and_every_candidate_it_rejected(
    db_session: AsyncSession,
) -> None:
    """The addendum: log inputs, decision and outcome from day one."""
    await _semester(db_session)
    await _task(db_session, task_id="t1", title="Urgent", minutes=60, assessment_id="a-cat1")
    await _task(db_session, task_id="t2", title="Filler", minutes=600, topic_id="tp2")

    await generate_plan(db_session, "brian", day=MONDAY, now=_at(MONDAY, 7).astimezone(UTC))

    run = (await db_session.execute(select(PlannerRun))).scalars().one()
    assert run.weights_version
    assert run.free_minutes > 0
    assert run.inputs["classes"][0]["label"] == "COSC 434"
    assert run.inputs["daily_ceiling_minutes"] == 240
    assert len(run.inputs["windows"]) >= 1

    decided = {d["task_id"]: d for d in run.decisions}
    assert set(decided) == {"t1", "t2"}
    # Component scores are kept for work that was not scheduled too — "why
    # didn't you pick that?" is the more interesting question.
    for decision in decided.values():
        assert set(decision["components"]) == {
            "deadline_urgency",
            "paper_signal",
            "mastery_gap",
            "historical_risk",
            "revision_overdue",
            "assessment_weight",
        }


async def test_work_that_did_not_fit_is_reported_not_silently_dropped(
    db_session: AsyncSession,
) -> None:
    await _semester(db_session)
    for i in range(6):
        await _task(db_session, task_id=f"t{i}", title=f"Task {i}", minutes=120, topic_id=f"tp{i}")

    plan = await generate_plan(db_session, "brian", day=MONDAY, now=_at(MONDAY, 7).astimezone(UTC))
    assert plan.scheduled_minutes <= 240
    assert plan.unscheduled, "a day cannot hold twelve hours; say so"
    assert all("priority" in entry for entry in plan.unscheduled)


async def test_reading_a_plan_never_generates_one(db_session: AsyncSession) -> None:
    await _semester(db_session)
    await _task(db_session, task_id="t1", title="Revise", minutes=60)

    empty = await get_plan(db_session, "brian", day=MONDAY)
    assert empty.items == []
    assert (await db_session.execute(select(PlannerRun))).scalars().all() == []


async def test_regeneration_replaces_unlocked_blocks_but_keeps_pinned_ones(
    db_session: AsyncSession,
) -> None:
    await _semester(db_session)
    await _task(db_session, task_id="t1", title="Revise consensus", minutes=60, topic_id="tp1")
    first = await generate_plan(db_session, "brian", day=MONDAY, now=_at(MONDAY, 7).astimezone(UTC))

    pinned = await db_session.get(StudyPlanItem, first.items[0].id)
    assert pinned is not None
    pinned.locked = True
    pinned.title = "Pinned by hand"
    await db_session.commit()

    await _task(
        db_session, task_id="t2", title="New urgent work", minutes=60, assessment_id="a-cat1"
    )
    second = await generate_plan(
        db_session, "brian", day=MONDAY, now=_at(MONDAY, 7).astimezone(UTC)
    )

    titles = [i.title for i in second.items]
    assert "Pinned by hand" in titles, "a manual override must survive regeneration"
    assert "New urgent work" in titles
    # And nothing was planned on top of it.
    kept = next(i for i in second.items if i.title == "Pinned by hand")
    for item in second.items:
        if item.id == kept.id:
            continue
        assert item.start_at >= kept.end_at or item.end_at <= kept.start_at


# --- feedback loop --------------------------------------------------------------


async def test_completing_a_block_draws_down_the_task_and_marks_the_topic_studied(
    db_session: AsyncSession,
) -> None:
    await _semester(db_session)
    await _task(db_session, task_id="t1", title="Revise consensus", minutes=120, topic_id="tp1")
    plan = await generate_plan(db_session, "brian", day=MONDAY, now=_at(MONDAY, 7).astimezone(UTC))
    item = plan.items[0]

    await record_session(
        db_session,
        "brian",
        plan_item_id=item.id,
        outcome="completed",
        actual_minutes=item.minutes,
        difficulty=3,
        now=_at(MONDAY, 12).astimezone(UTC),
    )
    await db_session.commit()

    task = await db_session.get(StudyTask, "t1")
    assert task is not None
    assert task.remaining_minutes == 120 - item.minutes

    state = (
        await db_session.execute(select(TopicState).where(TopicState.topic_id == "tp1"))
    ).scalar_one()
    assert state.minutes_studied == item.minutes
    assert state.last_studied_at is not None
    assert state.skipped_count == 0


async def test_a_skip_is_recorded_as_data_and_raises_tomorrows_priority(
    db_session: AsyncSession,
) -> None:
    """Skipping is data, not guilt. Unfinished work is the work worth planning."""
    await _semester(db_session)
    await _task(db_session, task_id="t1", title="Revise consensus", minutes=60, topic_id="tp1")
    plan = await generate_plan(db_session, "brian", day=MONDAY, now=_at(MONDAY, 7).astimezone(UTC))
    before = plan.items[0].priority_score

    await record_session(
        db_session,
        "brian",
        plan_item_id=plan.items[0].id,
        outcome="skipped",
        now=_at(MONDAY, 12).astimezone(UTC),
    )
    await db_session.commit()

    recorded = (await db_session.execute(select(StudySession))).scalars().one()
    assert recorded.outcome == "skipped"
    assert recorded.actual_minutes == 0

    state = (
        await db_session.execute(select(TopicState).where(TopicState.topic_id == "tp1"))
    ).scalar_one()
    assert state.skipped_count == 1
    assert state.historical_risk == 1.0

    tomorrow = MONDAY + timedelta(days=1)
    next_plan = await generate_plan(
        db_session, "brian", day=tomorrow, now=_at(tomorrow, 7).astimezone(UTC)
    )
    after = next_plan.items[0].priority_score
    assert after > before, "repeatedly unfinished work should rise, not disappear"
    assert any("not done" not in r for r in next_plan.items[0].reasons)


async def test_a_recorded_block_is_not_rewritten_by_the_next_generation(
    db_session: AsyncSession,
) -> None:
    await _semester(db_session)
    await _task(db_session, task_id="t1", title="Revise consensus", minutes=180, topic_id="tp1")
    plan = await generate_plan(db_session, "brian", day=MONDAY, now=_at(MONDAY, 7).astimezone(UTC))
    done_id = plan.items[0].id
    await record_session(
        db_session,
        "brian",
        plan_item_id=done_id,
        outcome="completed",
        now=_at(MONDAY, 10).astimezone(UTC),
    )
    await db_session.commit()

    await generate_plan(db_session, "brian", day=MONDAY, now=_at(MONDAY, 7).astimezone(UTC))
    survivor = await db_session.get(StudyPlanItem, done_id)
    assert survivor is not None
    assert survivor.deleted_at is None, "evidence must not be rewritten to match a new plan"
    assert survivor.status == "done"


# --- the exit gate --------------------------------------------------------------


async def test_seven_days_against_a_real_semester_hold_every_constraint(
    db_session: AsyncSession,
) -> None:
    await _semester(db_session)
    for i in range(5):
        await _task(
            db_session,
            task_id=f"t{i}",
            title=f"Topic {i}",
            minutes=90,
            topic_id=f"tp{i}",
            assessment_id="a-cat1" if i == 0 else None,
            kind="assignment" if i % 2 else "revision",
        )

    plans = await upcoming_plan_days(db_session, "brian", days=7)
    await db_session.commit()

    assert len(plans) == 7
    for plan in plans:
        assert plan.scheduled_minutes <= 240
        ordered = sorted(plan.items, key=lambda i: i.start_at)
        for earlier, later in zip(ordered, ordered[1:], strict=False):
            assert earlier.end_at <= later.start_at, "no double-booking"
        for item in plan.items:
            assert item.reasons, "every item explains itself"


# --- tools ----------------------------------------------------------------------


async def test_the_chat_tools_read_and_build_the_same_plan(
    db_session: AsyncSession, planner_at_morning: object
) -> None:
    await _semester(db_session)

    added = await execute_tool(
        "add_study_task",
        {"title": "Revise consensus", "estimated_minutes": 90, "course_id": "c-cosc434"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert added.status == "ok"

    built = await execute_tool(
        "build_study_plan", {}, trust_context=TrustContext(), ctx=_ctx(db_session)
    )
    assert built.status == "ok"
    assert isinstance(built.content, dict)
    assert built.content["items"], "the tool should schedule the task it was just given"

    read = await execute_tool(
        "get_study_plan", {}, trust_context=TrustContext(), ctx=_ctx(db_session)
    )
    assert isinstance(read.content, dict)
    assert len(read.content["items"]) == len(built.content["items"])
    assert all(item["why"] for item in read.content["items"])


async def test_planner_read_tools_are_read_tier_and_writes_are_write_tier() -> None:
    from app.tools.registry import REGISTRY

    assert REGISTRY["get_study_plan"].policy.risk == "READ"
    assert REGISTRY["build_study_plan"].policy.risk == "WRITE"
    assert REGISTRY["add_study_task"].policy.risk == "WRITE"
    assert REGISTRY["record_study_session"].policy.risk == "WRITE"


def test_the_full_today_path_works_end_to_end_without_a_model_call(
    api: TestClient, token: str, planner_at_morning: object
) -> None:
    """Full Today must render in one request with the brain unreachable.

    Nothing in this path touches ``BrainProvider``: no key is configured for it
    to use and no call is made. Reasons come back as arithmetic.
    """
    headers = {"Authorization": f"Bearer {token}"}

    created = api.post(
        "/planner/tasks",
        headers=headers,
        json={"title": "Revise consensus", "estimated_minutes": 90},
    )
    assert created.status_code == 201

    built = api.post("/planner/plan", headers=headers)
    assert built.status_code == 200
    assert built.json()["items"], "a free day should schedule the only open task"

    today = api.get("/planner/today", headers=headers)
    assert today.status_code == 200
    body = today.json()
    assert body["plan_date"]
    assert body["reviews_due"] == 0
    assert body["items"] and all(item["reasons"] for item in body["items"])

    # Pinning survives a rebuild.
    item_id = body["items"][0]["id"]
    assert api.post(f"/planner/items/{item_id}/lock", headers=headers).status_code == 200
    rebuilt = api.post("/planner/plan", headers=headers).json()
    assert item_id in [i["id"] for i in rebuilt["items"]]

    # And a skip is accepted as an ordinary outcome.
    skipped = api.post(
        f"/planner/items/{item_id}/session",
        headers=headers,
        json={"outcome": "skipped"},
    )
    assert skipped.status_code == 200
    assert skipped.json()["actual_minutes"] == 0

    rejected = api.post(
        f"/planner/items/{item_id}/session", headers=headers, json={"outcome": "vibes"}
    )
    assert rejected.status_code == 422


async def test_a_block_survives_a_round_trip_through_the_database_as_the_same_instant(
    db_session: AsyncSession,
) -> None:
    """Regression: SQLite's DATETIME drops the offset instead of converting it.

    A block built as 07:00+03:00 and stored naively reads back as 07:00Z — three
    hours later, i.e. inside the 10:00 lecture. Everything is normalised to UTC
    before storage, so the instant is the same on both sides of a fresh query.
    """
    await _semester(db_session)
    await _task(db_session, task_id="t1", title="Revise consensus", minutes=60, topic_id="tp1")
    plan = await generate_plan(db_session, "brian", day=MONDAY, now=_at(MONDAY, 7).astimezone(UTC))
    await db_session.commit()
    db_session.expunge_all()

    stored = (
        (await db_session.execute(select(StudyPlanItem).where(StudyPlanItem.plan_date == MONDAY)))
        .scalars()
        .all()
    )
    assert stored
    for row in stored:
        as_utc = row.start_at if row.start_at.tzinfo else row.start_at.replace(tzinfo=UTC)
        assert as_utc.astimezone(NAIROBI).hour < 10, "a morning block must not drift into the class"

    reread = await get_plan(db_session, "brian", day=MONDAY)
    assert [i.start_at for i in reread.items] == [i.start_at for i in plan.items]


async def test_planning_a_day_that_has_already_passed_returns_nothing_rather_than_raising(
    db_session: AsyncSession,
) -> None:
    """The past-time guard applies to every day, not only to today."""
    await _semester(db_session)
    await _task(db_session, task_id="t1", title="Revise consensus", minutes=60, topic_id="tp1")

    long_ago = MONDAY - timedelta(days=30)
    plan = await generate_plan(
        db_session, "brian", day=long_ago, now=_at(MONDAY, 9).astimezone(UTC)
    )
    assert plan.items == []
    assert plan.free_minutes == 0
    # The work still exists and is still reported as unplaced.
    assert [entry["task_id"] for entry in plan.unscheduled] == ["t1"]


async def test_the_hour_the_suite_runs_at_is_not_allowed_to_decide_the_result(
    db_session: AsyncSession,
) -> None:
    """The same day, the same task, four clocks — and every answer is correct.

    This is the bug that made CI fail for 55 minutes a day and pass the rest of
    the time. ``free_windows`` drops anything already past, so once the local
    clock is inside ``min_block_minutes`` of the sleep boundary there is nowhere
    left to put a block and an empty plan is the *right* answer. Three tests
    built a plan without saying when, and so asserted "a free day" against
    whatever hour the runner happened to start at — 23:05 to midnight in
    Africa/Nairobi is 20:05 to 21:00 UTC, which is where CI runs.

    So the late-evening behaviour is pinned here as behaviour rather than left
    to be rediscovered: an empty plan late at night is correct, but it must be
    empty *and honest* — the work still has to be reported as unplaced, not
    quietly dropped because the day ran out.
    """
    await _semester(db_session)
    await _task(db_session, task_id="t-late", title="Revise consensus", minutes=60)
    await db_session.flush()

    morning = await generate_plan(
        db_session, "brian", day=MONDAY, now=_at(MONDAY, 9).astimezone(UTC)
    )
    assert morning.items, "a whole day ahead should schedule the only open task"

    # 22:55 leaves 35 minutes before the 23:30 sleep boundary. That clears the
    # 25-minute floor, so the day is short but still usable.
    usable = await generate_plan(
        db_session, "brian", day=MONDAY, now=_at(MONDAY, 22, 55).astimezone(UTC)
    )
    assert usable.items, "35 minutes is over the floor, so a short block still fits"
    for item in usable.items:
        assert item.end_at <= _at(MONDAY, 23, 30).astimezone(UTC), "nothing runs past bedtime"

    # 23:10 leaves 20 minutes, and 23:50 leaves none at all. Both are under the
    # floor, so both are correctly empty — and both still owe an account of the
    # work they could not place.
    for hour, minute in ((23, 10), (23, 50)):
        late = await generate_plan(
            db_session, "brian", day=MONDAY, now=_at(MONDAY, hour, minute).astimezone(UTC)
        )
        assert late.items == [], f"no room at {hour}:{minute:02d}, so no block"
        assert late.free_minutes == 0
        assert late.scheduled_minutes == 0
        assert [entry["task_id"] for entry in late.unscheduled] == ["t-late"]


async def test_the_injected_clock_reaches_the_signals_and_not_only_the_windows(
    db_session: AsyncSession,
) -> None:
    """Passing ``now`` has to govern the whole plan, or it governs nothing.

    ``generate_plan`` resolved one moment and used it for the windows, the
    scorer and the constraint check — but the candidate signals were gathered
    under a second, independent read of the wall clock. So "last studied N days
    ago" was measured against the real today no matter what the caller pinned,
    and a test could pin the clock, watch the windows obey, and still be scored
    against whenever it happened to run.

    ``revision_overdue`` is the probe because it is pure arithmetic on that
    distance: five days against a 21-day saturation is 5/21, and nothing about
    the machine's own clock may move it.
    """
    await _semester(db_session)
    await _task(db_session, task_id="t-probe", title="Revise consensus", topic_id="tp1")
    db_session.add(
        TopicState(
            user_id="brian",
            topic_id="tp1",
            course_id="c-cosc434",
            last_studied_at=(_at(MONDAY, 9) - timedelta(days=5)).astimezone(UTC),
        )
    )
    await db_session.commit()

    plan = await generate_plan(db_session, "brian", day=MONDAY, now=_at(MONDAY, 9).astimezone(UTC))

    assert plan.items
    assert plan.items[0].components["revision_overdue"] == pytest.approx(5 / 21, abs=0.005)
