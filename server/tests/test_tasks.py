"""create_task / list_tasks / complete_task through the executor."""

from typing import Any

from sqlalchemy.ext.asyncio import AsyncSession

from app.permissions.policy import TrustContext
from app.tools.executor import execute_tool
from app.tools.registry import ToolContext


def _ctx(session: AsyncSession) -> ToolContext:
    return ToolContext(session=session, user_id="brian")


async def _call(session: AsyncSession, name: str, args: dict[str, Any]) -> Any:
    return await execute_tool(name, args, trust_context=TrustContext(), ctx=_ctx(session))


async def test_create_then_list(db_session: AsyncSession) -> None:
    created = await _call(db_session, "create_task", {"title": "Buy milk"})
    assert created.status == "ok"

    listed = await _call(db_session, "list_tasks", {})
    assert listed.status == "ok"
    titles = [t["title"] for t in listed.content]
    assert titles == ["Buy milk"]


async def test_complete_removes_from_open_list(db_session: AsyncSession) -> None:
    created = await _call(db_session, "create_task", {"title": "Buy milk"})
    task_id = created.content["id"]

    completed = await _call(db_session, "complete_task", {"task_id": task_id})
    assert completed.status == "ok"
    assert completed.content == {"id": task_id, "status": "done"}

    listed = await _call(db_session, "list_tasks", {})
    assert listed.content == []  # no longer pending


async def test_reopen_puts_it_back_on_the_open_list(db_session: AsyncSession) -> None:
    """Undo has to reach the data, not just the screen that drew it."""
    created = await _call(db_session, "create_task", {"title": "Buy milk"})
    task_id = created.content["id"]
    await _call(db_session, "complete_task", {"task_id": task_id})

    reopened = await _call(db_session, "reopen_task", {"task_id": task_id})
    assert reopened.content == {"id": task_id, "status": "pending"}

    listed = await _call(db_session, "list_tasks", {})
    assert [t["id"] for t in listed.content] == [task_id]
