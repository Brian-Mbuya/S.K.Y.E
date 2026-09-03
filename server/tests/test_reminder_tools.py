"""create_reminder / list_reminders / cancel_reminder through the executor."""

from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Reminder
from app.permissions.policy import TrustContext
from app.tools.executor import execute_tool
from app.tools.registry import ToolContext


async def _call(session: AsyncSession, name: str, args: dict[str, Any]) -> Any:
    ctx = ToolContext(session=session, user_id="brian")
    return await execute_tool(name, args, trust_context=TrustContext(), ctx=ctx)


async def test_create_reminder_schedules(db_session: AsyncSession) -> None:
    result = await _call(
        db_session,
        "create_reminder",
        {"text": "Gym", "fire_at": "2026-01-01T06:00:00", "tz": "UTC", "rrule": "FREQ=DAILY"},
    )
    assert result.status == "ok"

    rows = (await db_session.execute(select(Reminder))).scalars().all()
    assert len(rows) == 1
    assert rows[0].text == "Gym"
    assert rows[0].rrule == "FREQ=DAILY"
    assert rows[0].active is True
    assert rows[0].next_fire_at is not None


async def test_list_then_cancel(db_session: AsyncSession) -> None:
    created = await _call(
        db_session, "create_reminder", {"text": "Standup", "fire_at": "2026-01-01T09:00:00"}
    )
    reminder_id = created.content["id"]

    listed = await _call(db_session, "list_reminders", {})
    assert [r["text"] for r in listed.content] == ["Standup"]

    cancelled = await _call(db_session, "cancel_reminder", {"reminder_id": reminder_id})
    assert cancelled.content == {"id": reminder_id, "cancelled": True}

    listed_after = await _call(db_session, "list_reminders", {})
    assert listed_after.content == []
