"""remember / forget / get_profile / set_preference through the executor."""

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Memory, Preference
from app.permissions.policy import TrustContext
from app.tools.executor import execute_tool
from app.tools.registry import ToolContext


def _ctx(session: AsyncSession) -> ToolContext:
    return ToolContext(session=session, user_id="brian")


def _ctx_for(session: AsyncSession, user_id: str) -> ToolContext:
    return ToolContext(session=session, user_id=user_id)


async def test_remember_stores_a_memory(db_session: AsyncSession) -> None:
    result = await execute_tool(
        "remember",
        {"fact": "Brian is left-handed"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert result.status == "ok"
    rows = (await db_session.execute(select(Memory))).scalars().all()
    assert len(rows) == 1
    assert rows[0].content == "Brian is left-handed"
    assert rows[0].embedding is not None


async def test_forget_soft_deletes(db_session: AsyncSession) -> None:
    await execute_tool(
        "remember",
        {"fact": "Brian is left-handed"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    result = await execute_tool(
        "forget", {"query": "left-handed"}, trust_context=TrustContext(), ctx=_ctx(db_session)
    )
    assert result.status == "ok"
    assert result.content == {"forgotten": 1}

    active = (
        (await db_session.execute(select(Memory).where(Memory.valid_to.is_(None)))).scalars().all()
    )
    assert active == []
    total = (await db_session.execute(select(Memory))).scalars().all()
    assert len(total) == 1  # invalidated, not destroyed


async def test_get_profile_returns_defaults(db_session: AsyncSession) -> None:
    result = await execute_tool(
        "get_profile", {}, trust_context=TrustContext(), ctx=_ctx(db_session)
    )
    assert result.status == "ok"
    assert result.content == {"display_name": None, "tz": "Africa/Nairobi"}


async def test_set_preference_upserts(db_session: AsyncSession) -> None:
    await execute_tool(
        "set_preference",
        {"key": "units", "value": "metric"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    await execute_tool(
        "set_preference",
        {"key": "units", "value": "imperial"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    rows = (await db_session.execute(select(Preference))).scalars().all()
    assert len(rows) == 1  # upsert, not a second row
    assert rows[0].value == "imperial"


async def test_search_memory_finds_a_remembered_fact(db_session: AsyncSession) -> None:
    await execute_tool(
        "remember",
        {"fact": "Brian's admission number is SC/2021/1234"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    result = await execute_tool(
        "search_memory", {"query": "admission"}, trust_context=TrustContext(), ctx=_ctx(db_session)
    )
    assert result.status == "ok"
    facts = [row["fact"] for row in result.content]
    assert facts == ["Brian's admission number is SC/2021/1234"]


async def test_search_memory_excludes_forgotten_facts(db_session: AsyncSession) -> None:
    await execute_tool(
        "remember",
        {"fact": "Brian is left-handed"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    await execute_tool(
        "forget", {"query": "left-handed"}, trust_context=TrustContext(), ctx=_ctx(db_session)
    )
    result = await execute_tool(
        "search_memory",
        {"query": "left-handed"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert result.status == "ok"
    assert result.content == []  # a forgotten fact must never resurface


async def test_search_memory_is_owner_scoped(db_session: AsyncSession) -> None:
    await execute_tool(
        "remember",
        {"fact": "Mallory's secret"},
        trust_context=TrustContext(),
        ctx=_ctx_for(db_session, "mallory"),
    )
    result = await execute_tool(
        "search_memory", {"query": "secret"}, trust_context=TrustContext(), ctx=_ctx(db_session)
    )
    assert result.status == "ok"
    assert result.content == []  # Brian never sees Mallory's memories


async def test_get_preferences_returns_saved_values(db_session: AsyncSession) -> None:
    await execute_tool(
        "set_preference",
        {"key": "units", "value": "metric"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    await execute_tool(
        "set_preference",
        {"key": "reminder_time", "value": "10am"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    result = await execute_tool(
        "get_preferences", {}, trust_context=TrustContext(), ctx=_ctx(db_session)
    )
    assert result.status == "ok"
    assert result.content == {"units": "metric", "reminder_time": "10am"}

    one = await execute_tool(
        "get_preferences", {"key": "units"}, trust_context=TrustContext(), ctx=_ctx(db_session)
    )
    assert one.content == {"units": "metric"}


async def test_get_preferences_is_owner_scoped(db_session: AsyncSession) -> None:
    await execute_tool(
        "set_preference",
        {"key": "units", "value": "metric"},
        trust_context=TrustContext(),
        ctx=_ctx_for(db_session, "mallory"),
    )
    result = await execute_tool(
        "get_preferences", {}, trust_context=TrustContext(), ctx=_ctx(db_session)
    )
    assert result.status == "ok"
    assert result.content == {}  # Brian never sees Mallory's preferences
