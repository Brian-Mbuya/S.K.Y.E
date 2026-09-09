"""P1 auto-build, P2 topic weighting, P5 self-awareness.

Three things Jarvis could not do about his own day, his own papers, or himself.
Each test is named for the behaviour a user would notice if it broke.
"""

from __future__ import annotations

from collections.abc import AsyncIterator

import pytest
import pytest_asyncio
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app.config import get_settings
from app.db import Base
from app.models import Capability, Course, Deployment, SystemChange, ToolExecution
from app.planner.service import ensure_plan, get_plan
from app.self_knowledge.health import error_rate, readiness, recent_errors
from app.tools.registry import REGISTRY, ToolContext


@pytest_asyncio.fixture
async def session() -> AsyncIterator[AsyncSession]:
    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    maker = async_sessionmaker(engine, expire_on_commit=False)
    async with maker() as db:
        yield db
    await engine.dispose()


# --- P1: the plan builds itself ---------------------------------------------


@pytest.mark.asyncio
async def test_the_first_view_of_a_day_builds_its_plan(session: AsyncSession) -> None:
    """An assistant that waits to be told to plan is doing the user's job backwards."""
    before = await get_plan(session, "brian")
    assert before.generated_at is None, "nothing should exist yet"

    plan, built = await ensure_plan(session, "brian")
    assert built is True
    assert plan.generated_at is not None


@pytest.mark.asyncio
async def test_a_second_view_does_not_replan_under_the_user(session: AsyncSession) -> None:
    """The guard is `generated_at`, not whether there are items.

    A day can legitimately plan to nothing — no open tasks, or the day nearly
    over. Testing for empty items would rebuild that day on every view, which
    is how a locked block gets quietly reconsidered all evening.
    """
    first, built_first = await ensure_plan(session, "brian")
    assert built_first is True
    assert first.items == [], "no tasks exist, so the honest plan is empty"

    second, built_second = await ensure_plan(session, "brian")
    assert built_second is False, "an empty plan is still a plan"
    assert second.generated_at == first.generated_at


@pytest.mark.asyncio
async def test_reading_a_plan_still_never_writes_one(session: AsyncSession) -> None:
    """`get_plan` stays pure; `ensure_plan` is the one place a write is intended."""
    plan = await get_plan(session, "brian")
    assert plan.generated_at is None
    again = await get_plan(session, "brian")
    assert again.generated_at is None


# --- P2: what the papers say ------------------------------------------------


@pytest.mark.asyncio
async def test_no_verified_papers_reports_missing_evidence_not_zero_importance(
    session: AsyncSession,
) -> None:
    """The distinction the whole academic layer rests on.

    "We have not measured this" and "this does not matter" are opposite claims.
    An empty ranking that reads as the second is how a student is talked out of
    revising the thing that carries the most marks.
    """
    session.add(
        Course(id="c1", user_id="brian", code="COSC 434", title="Distributed", semester="Y4S1")
    )
    await session.flush()

    ctx = ToolContext(session=session, user_id="brian")
    result = await REGISTRY["get_topic_weighting"].func(course_id="c1", ctx=ctx)

    assert result["papers_analysed"] == 0
    assert result["topics"] == []
    assert "not evidence that the topics are unimportant" in result["note"]


@pytest.mark.asyncio
async def test_topic_weighting_refuses_a_unit_that_is_not_yours(session: AsyncSession) -> None:
    session.add(Course(id="c1", user_id="someone-else", code="X", title="Y", semester="Y4S1"))
    await session.flush()

    ctx = ToolContext(session=session, user_id="brian")
    result = await REGISTRY["get_topic_weighting"].func(course_id="c1", ctx=ctx)
    assert result == {"error": "Unit not found."}


def test_paper_weighting_and_personal_weakness_are_different_tools() -> None:
    """They answer different questions and must never be relabelled as each other."""
    weighting = REGISTRY["get_topic_weighting"]
    assert "what comes up most" in weighting.func.__doc__
    assert "NOT the same question" in weighting.func.__doc__


# --- P5: Jarvis knows what he is --------------------------------------------


@pytest.mark.asyncio
async def test_health_names_the_failing_check_rather_than_saying_fine(
    session: AsyncSession,
) -> None:
    settings = get_settings()
    report = await readiness(session, settings)

    assert report["status"] in {"ready", "degraded", "unready"}
    assert "database" in report["checks"]
    # Every check reports independently, so a failure names itself.
    assert all("ok" in check for check in report["checks"].values())


@pytest.mark.asyncio
async def test_an_empty_error_report_says_nothing_was_recorded(session: AsyncSession) -> None:
    """ "No errors" and "nothing recorded" look identical in an empty list."""
    report = await recent_errors(session, "brian", hours=24)
    assert report["total"] == 0
    assert "No failures recorded" in report["note"]


@pytest.mark.asyncio
async def test_a_denied_tool_call_is_not_reported_as_an_error(session: AsyncSession) -> None:
    """The permission engine refusing a RESTRICTED tool is it working.

    Filing that under "errors" would teach the user to read their own safety
    net as a malfunction.
    """
    for status_value in ("denied", "error"):
        session.add(
            ToolExecution(
                user_id="brian",
                tool="send_email",
                args={},
                tier="RESTRICTED",
                decision="deny",
                trust_context="trusted",
                status=status_value,
                correlation_id="c1",
            )
        )
    await session.flush()

    report = await recent_errors(session, "brian", hours=24)
    statuses = {row["status"] for row in report["failed_tools"]}
    assert statuses == {"error"}, "the denial must not appear"


@pytest.mark.asyncio
async def test_the_failure_rate_has_a_denominator(session: AsyncSession) -> None:
    """ "A lot of errors" is meaningless without how many calls there were."""
    for status_value in ("ok", "ok", "ok", "error"):
        session.add(
            ToolExecution(
                user_id="brian",
                tool="list_units",
                args={},
                tier="READ",
                decision="allow",
                trust_context="trusted",
                status=status_value,
                correlation_id="c1",
            )
        )
    await session.flush()

    rate = await error_rate(session, "brian", hours=24)
    assert rate["tool_calls"] == 4
    assert rate["failed"] == 1
    assert rate["failure_rate"] == 0.25


@pytest.mark.asyncio
async def test_no_deployment_recorded_is_said_out_loud(session: AsyncSession) -> None:
    ctx = ToolContext(session=session, user_id="brian")
    result = await REGISTRY["get_deployment_status"].func(ctx=ctx)
    assert result["deployed"] is False
    assert "No deployment recorded" in result["note"]


@pytest.mark.asyncio
async def test_the_deployment_status_carries_the_way_back(session: AsyncSession) -> None:
    """The rollback target is the point of the row — the host is the only one."""
    session.add(
        Deployment(
            git_sha="a" * 40,
            app_version="v1-gabc1234",
            health="healthy",
            rollback_target="b" * 40,
        )
    )
    await session.flush()

    ctx = ToolContext(session=session, user_id="brian")
    result = await REGISTRY["get_deployment_status"].func(ctx=ctx)
    assert result["deployed"] is True
    assert result["rollback_target"] == "b" * 40


@pytest.mark.asyncio
async def test_no_ingested_history_is_not_reported_as_nothing_changed(
    session: AsyncSession,
) -> None:
    ctx = ToolContext(session=session, user_id="brian")
    result = await REGISTRY["get_recent_updates"].func(ctx=ctx)
    assert result["count"] == 0
    assert "not the same as nothing having changed" in result["note"]


@pytest.mark.asyncio
async def test_recent_updates_come_back_newest_first(session: AsyncSession) -> None:
    from datetime import UTC, datetime, timedelta

    now = datetime.now(UTC)
    for index, subject in enumerate(("oldest", "middle", "newest")):
        session.add(
            SystemChange(
                git_sha=f"{index}" * 40,
                subject=subject,
                change_class="app",
                occurred_at=now - timedelta(days=2 - index),
            )
        )
    await session.flush()

    ctx = ToolContext(session=session, user_id="brian")
    result = await REGISTRY["get_recent_updates"].func(ctx=ctx)
    assert [c["subject"] for c in result["changes"]] == ["newest", "middle", "oldest"]


def test_every_self_awareness_tool_is_read_only() -> None:
    """Jarvis may look himself up; he may not write his own record."""
    for name in (
        "get_jarvis_version",
        "get_deployment_status",
        "get_system_health",
        "get_recent_errors",
        "get_recent_updates",
        "get_topic_weighting",
    ):
        assert REGISTRY[name].policy.risk.value == "READ", name


@pytest.mark.asyncio
async def test_an_empty_registry_never_retires_every_capability(
    session: AsyncSession, monkeypatch: pytest.MonkeyPatch
) -> None:
    """The bug that left Jarvis unable to verify a single one of his abilities.

    `scripts/ingest_system_changes` imported the sync function but not the tool
    modules, so it synced an empty registry and reported "0 added" — a success
    message for having done nothing. Had the table been populated, the same run
    would have marked every row removed and left Jarvis truthfully reporting
    that he could do nothing at all.

    No evidence is not evidence of absence.
    """
    from app.self_knowledge.service import sync_capabilities

    session.add(Capability(name="list_units", risk="READ", description="units"))
    await session.flush()

    monkeypatch.setattr("app.self_knowledge.service.REGISTRY", {})
    result = await sync_capabilities(session)

    assert result["retired"] == 0
    assert result["skipped_empty_registry"] == 1
    survivor = (
        await session.execute(select(Capability).where(Capability.name == "list_units"))
    ).scalar_one()
    assert survivor.removed_at is None, "an import mistake must not retire a real capability"
