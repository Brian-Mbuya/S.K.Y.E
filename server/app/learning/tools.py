"""Learning tools for chat. READ only.

Jarvis may explain why it stayed quiet. It may not decide to speak from inside a
conversation — proactivity runs on the server's own schedule, through the gates,
and a model that could trigger its own interruption would route around them.
"""

from __future__ import annotations

from typing import Any

from app.learning.policy import acceptance_stats
from app.permissions.policy import Risk
from app.tools.registry import ToolContext, jarvis_tool


@jarvis_tool(risk=Risk.READ)
async def get_nudge_stats(ctx: ToolContext, days: int = 30) -> dict[str, Any]:
    """How often you've interrupted the user lately, and why you mostly haven't.

    Use this for "why didn't you remind me", "do you nag me", "how often do you
    suggest things". `silence_rate` is the share of evaluations where you said
    nothing; `suppressed_by` names the rule that stopped each one — quiet hours,
    a cooldown, low confidence, or the user having said stop.

    Report those reasons as given. They are the actual rules that ran, not an
    account of your intentions.
    """
    return await acceptance_stats(ctx.session, ctx.user_id, days=days)
