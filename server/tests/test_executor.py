"""Executor tests — validation, policy enforcement, dispatch, and auditing."""

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Note, PendingAction, ToolExecution
from app.permissions.policy import Risk, TrustContext
from app.tools.executor import execute_tool
from app.tools.registry import ToolContext, jarvis_tool

# A throwaway SENSITIVE tool, registered for these tests only. Its side effect is
# observable so we can prove CONFIRM does not execute it.
_SIDE_EFFECTS: list[str] = []


@jarvis_tool(risk=Risk.SENSITIVE)
async def sensitive_delete(target: str, ctx: ToolContext) -> dict[str, str]:
    """Throwaway SENSITIVE tool used by the executor tests."""
    _SIDE_EFFECTS.append(target)
    return {"deleted": target}


async def _count(session: AsyncSession, model: type) -> int:
    rows = (await session.execute(select(model))).scalars().all()
    return len(rows)


async def test_write_tool_executes_and_audits_exactly_once(db_session: AsyncSession) -> None:
    ctx = ToolContext(session=db_session, user_id="brian")
    result = await execute_tool(
        "create_note", {"title": "T", "body": "B"}, trust_context=TrustContext(), ctx=ctx
    )

    assert result.decision == "ALLOW"
    assert result.status == "ok"
    assert await _count(db_session, Note) == 1
    audits = (await db_session.execute(select(ToolExecution))).scalars().all()
    assert len(audits) == 1
    assert audits[0].tool == "create_note"
    assert audits[0].tier == "WRITE"
    assert audits[0].decision == "ALLOW"
    assert audits[0].trust_context == "trusted"


async def test_read_tool_allows(db_session: AsyncSession) -> None:
    ctx = ToolContext(session=db_session, user_id="brian")
    result = await execute_tool("get_current_time", {}, trust_context=TrustContext(), ctx=ctx)
    assert result.decision == "ALLOW"
    assert result.status == "ok"
    assert "utc" in result.content


async def test_a_write_in_a_tainted_turn_runs_and_is_audited_as_such(
    db_session: AsyncSession,
) -> None:
    """An attachment no longer blocks the user's own edit.

    What remains is the audit trail: the row records that this turn had
    untrusted content in it, so an unexpected change can be traced.
    """
    ctx = ToolContext(session=db_session, user_id="brian")
    result = await execute_tool(
        "create_note",
        {"title": "T", "body": "B"},
        trust_context=TrustContext(untrusted=True),
        ctx=ctx,
    )

    assert result.decision == "ALLOW"
    assert result.status == "ok"
    assert await _count(db_session, Note) == 1
    audits = (await db_session.execute(select(ToolExecution))).scalars().all()
    assert len(audits) == 1
    assert audits[0].decision == "ALLOW"
    assert audits[0].trust_context == "untrusted"


async def test_sensitive_tool_confirms_without_executing(db_session: AsyncSession) -> None:
    _SIDE_EFFECTS.clear()
    ctx = ToolContext(session=db_session, user_id="brian")
    result = await execute_tool(
        "sensitive_delete", {"target": "everything"}, trust_context=TrustContext(), ctx=ctx
    )

    assert result.decision == "CONFIRM"
    assert result.status == "confirmation_required"
    assert result.pending_action_id is not None
    assert _SIDE_EFFECTS == []  # the tool body never ran
    pending = (await db_session.execute(select(PendingAction))).scalars().all()
    assert len(pending) == 1
    assert pending[0].tool == "sensitive_delete"
    assert await _count(db_session, ToolExecution) == 1


async def test_invalid_args_rejected_before_dispatch(db_session: AsyncSession) -> None:
    ctx = ToolContext(session=db_session, user_id="brian")
    # 'body' is required; omitting it is a malformed call.
    result = await execute_tool(
        "create_note", {"title": "only title"}, trust_context=TrustContext(), ctx=ctx
    )

    assert result.status == "rejected"
    assert result.decision is None
    assert await _count(db_session, Note) == 0
    assert await _count(db_session, ToolExecution) == 0  # rejected before any audit


async def test_unknown_tool_is_reported(db_session: AsyncSession) -> None:
    ctx = ToolContext(session=db_session, user_id="brian")
    result = await execute_tool("does_not_exist", {}, trust_context=TrustContext(), ctx=ctx)
    assert result.status == "unknown_tool"
    assert await _count(db_session, ToolExecution) == 0


async def test_tool_error_payload_is_not_reported_as_success(db_session: AsyncSession) -> None:
    ctx = ToolContext(session=db_session, user_id="brian")
    result = await execute_tool(
        "complete_task", {"task_id": "missing"}, trust_context=TrustContext(), ctx=ctx
    )

    assert result.ok is False
    assert result.status == "error"
    assert result.content == {"error": "Task not found."}
    audits = (await db_session.execute(select(ToolExecution))).scalars().all()
    assert len(audits) == 1
    assert audits[0].status == "error"
