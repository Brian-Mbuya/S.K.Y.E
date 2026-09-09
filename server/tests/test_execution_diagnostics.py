"""The durable self-test: harmless, owner-scoped, and off unless asked for.

These are the properties the owner's phone test depends on. If the self-test
could be reached with diagnostics disabled, or if it quietly did something,
running it on the real device would prove the wrong thing.
"""

from __future__ import annotations

from collections.abc import AsyncIterator

import pytest
import pytest_asyncio
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app.config import Settings, get_settings
from app.db import Base
from app.execution.diagnostics import COMPLETION_MARKER, DECLARED_SECONDS, run_execution_selftest
from app.execution.lanes import Deadline, escalation_reason
from app.tools.registry import REGISTRY, ToolContext, openai_tool_specs

TOOL = "run_execution_selftest"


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


@pytest.fixture
def enabled(monkeypatch: pytest.MonkeyPatch) -> Settings:
    """Diagnostics on, and each stage instant so the test is not a sleep."""

    def _settings() -> Settings:
        return Settings(
            jarvis_jwt_secret="test-secret",
            database_url="sqlite+aiosqlite:///:memory:",
            embedding_model="test-embed",
            diagnostics_enabled=True,
            diagnostics_stage_seconds=0.0,
        )

    monkeypatch.setattr("app.execution.diagnostics.get_settings", _settings)
    return _settings()


@pytest.fixture
def disabled(monkeypatch: pytest.MonkeyPatch) -> None:
    def _settings() -> Settings:
        return Settings(
            jarvis_jwt_secret="test-secret",
            database_url="sqlite+aiosqlite:///:memory:",
            embedding_model="test-embed",
            diagnostics_enabled=False,
        )

    monkeypatch.setattr("app.execution.diagnostics.get_settings", _settings)


def test_the_selftest_is_hidden_from_the_model_unless_diagnostics_are_on() -> None:
    """Hidden is the gate. A tool the model cannot see cannot be argued into."""
    hidden = {spec["function"]["name"] for spec in openai_tool_specs()}
    shown = {spec["function"]["name"] for spec in openai_tool_specs(include_diagnostics=True)}
    assert TOOL not in hidden
    assert TOOL in shown


@pytest.mark.asyncio
async def test_it_refuses_even_if_called_while_disabled(
    session: AsyncSession, disabled: None
) -> None:
    """And refusing is the backstop. Hidden alone is not disabled."""
    ctx = ToolContext(session=session, user_id="brian")
    result = await run_execution_selftest(ctx=ctx)
    assert result["error"] == "Diagnostics are disabled on this server."
    assert "marker" not in result


@pytest.mark.asyncio
async def test_it_reports_every_stage_and_ends_with_the_marker(
    session: AsyncSession, enabled: Settings
) -> None:
    reported: list[str] = []

    async def report(label: str) -> None:
        reported.append(label)

    ctx = ToolContext(session=session, user_id="brian", report_progress=report)
    result = await run_execution_selftest(ctx=ctx, stages=4)

    assert result["marker"] == COMPLETION_MARKER
    assert result["stages"] == 4
    assert reported == [f"Self-test stage {n} of 4" for n in (1, 2, 3, 4)]


@pytest.mark.asyncio
async def test_it_still_runs_where_nothing_is_listening(
    session: AsyncSession, enabled: Settings
) -> None:
    """No progress channel is not an error — the interactive lane has none."""
    ctx = ToolContext(session=session, user_id="brian")
    result = await run_execution_selftest(ctx=ctx, stages=1)
    assert result["marker"] == COMPLETION_MARKER
    assert result["progress_reported"] is False


@pytest.mark.asyncio
async def test_the_stage_count_is_bounded(session: AsyncSession, enabled: Settings) -> None:
    """A mistyped argument must not queue an hour of sleeping."""
    ctx = ToolContext(session=session, user_id="brian")
    assert (await run_execution_selftest(ctx=ctx, stages=9999))["stages"] == 8
    assert (await run_execution_selftest(ctx=ctx, stages=-3))["stages"] == 1


def test_its_declared_cost_forces_escalation_out_of_any_interactive_turn() -> None:
    """This is what makes it a *durable* self-test rather than a slow reply.

    Checked against a fresh, full budget: if even an untouched turn cannot
    afford it, no turn can, and the lane decision is certain rather than
    dependent on how much of the budget happened to be left.
    """
    spec = REGISTRY[TOOL]
    assert spec.execution.expected_seconds == DECLARED_SECONDS
    fresh = Deadline(budget_seconds=get_settings().interactive_budget_seconds)
    assert (
        escalation_reason(fresh, tool=TOOL, expected_seconds=spec.execution.expected_seconds)
        is not None
    )


def test_it_is_recorded_in_the_side_effect_ledger_like_a_write() -> None:
    """`retry_safe` gates the ledger, so the self-test opts out of the shortcut.

    A retry-safe tool is never written to `job_side_effects`, and a self-test
    that skipped the ledger would prove nothing about the mechanism that stops
    a resumed job repeating work.
    """
    assert REGISTRY[TOOL].execution.retry_safe is False


def test_it_is_marked_diagnostic_and_reads_nothing() -> None:
    spec = REGISTRY[TOOL]
    assert spec.diagnostic is True
    assert spec.policy.risk.value == "READ"
