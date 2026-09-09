"""Context tools for chat. READ only — Jarvis observes, it does not collect."""

from __future__ import annotations

from typing import Any

from app.context.service import current_context
from app.permissions.policy import Risk
from app.tools.registry import ToolContext, jarvis_tool


@jarvis_tool(risk=Risk.READ)
async def get_current_context(ctx: ToolContext) -> dict[str, Any]:
    """What the phone has reported about the user's current situation.

    Features are derived values only — a place *category* like CAMPUS, minutes
    in an app category, whether the device is charging. There are no
    coordinates, no message text and no app contents, and there is no way to
    ask for them.

    If `known` is false, nothing has been reported: say you cannot tell rather
    than guessing where the user is. `_fresh` false means the newest reading is
    stale — report it with its age ("you were on campus about two hours ago"),
    never as where they are now.
    """
    return await current_context(ctx.session, ctx.user_id)
