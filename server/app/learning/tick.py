"""The proactive tick: the only place Jarvis speaks without being spoken to.

Everything upstream of this is a read. The planner ranks, the context bus
reduces, the seam proposes and the gates refuse — none of it reaches the user.
This module is where a decision becomes a notification, which is why it is the
smallest module in the phase and has no judgement of its own.

Three properties it has to keep.

**Off unless asked for.** The tick is opt-in (``PROACTIVE_ENABLED``). An
assistant that starts interrupting because it was deployed is not a feature.
And once on, a fraction of what it would say is withheld (``PROACTIVE_HOLDOUT_RATE``)
so the log has a control group — see ``policy.PolicyConfig``.

**Reads the situation, never accepts it.** The context comes from what the phone
already ingested through the consent boundary, not from the caller. There is no
argument to this function that can invent a place, so there is no route by which
a client can talk Jarvis into a notification.

**Says only what was decided.** The wording is a fixed sentence per action plus
the reasons the deterministic layer produced. No model writes the copy — the
one thing worse than an unhelpful nudge is a fluent one that is wrong.
"""

from __future__ import annotations

import logging
from datetime import UTC, datetime
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.context.service import current_context
from app.learning.candidates import evaluate
from app.learning.policy import PolicyConfig
from app.models import Device
from app.notifications.fcm import FCMSender

logger = logging.getLogger(__name__)

# One fixed line per action. Deliberately flat and slightly boring: the reasons
# carry the specifics, and a notification that oversells itself gets dismissed
# once and ignored forever.
HEADLINES: dict[str, str] = {
    "LEAVE_FOR_CLASS": "Time to leave",
    "SURFACE_COMMITMENT": "You said you'd do this",
    "CHARGE_NOW": "Charge your phone",
    "UNUSUAL_DRAIN": "Battery draining faster than usual",
    "UNPLUG": "Unplug",
    "TAKE_A_BREAK": "Two hours on the screen",
    "FINANCIAL_WARNING": "Money",
    "SLEEP_NOW": "Sleep",
    "WAKE_UP": "Up",
    "WIND_DOWN": "Wind down",
    "CHARGE_OVERNIGHT": "Charger, for the night",
    "CHARGE_BEFORE_LEAVING": "Charge before you go",
    "CAT_AT_RISK": "Revision gap",
}


def compose(action: str, reasons: list[str]) -> tuple[str, str]:
    """Title and body for one decision. Deterministic, and short by construction."""
    title = HEADLINES.get(action, "Jarvis")
    body = "; ".join(reasons[:2]) if reasons else "Worth a look."
    return title, body


async def deliver(
    session: AsyncSession, fcm: FCMSender, user_id: str, decision: dict[str, Any]
) -> int:
    """Push one decision to the user's active devices. Returns devices reached."""
    title, body = compose(decision["action"], list(decision.get("reasons") or []))
    devices = (
        (
            await session.execute(
                select(Device).where(Device.user_id == user_id, Device.active.is_(True))
            )
        )
        .scalars()
        .all()
    )
    reached = 0
    for device in devices:
        result = await fcm.send(
            device.fcm_token,
            title=title,
            body=body,
            data={
                "type": "nudge",
                "action": decision["action"],
                "recommendation_id": decision.get("recommendation_id") or "",
            },
        )
        if result.unregistered:
            device.active = False
            logger.info("deactivated unregistered device %s", device.id)
        else:
            reached += 1
    return reached


async def run_once(
    session: AsyncSession,
    fcm: FCMSender,
    user_id: str,
    *,
    now: datetime | None = None,
    policy: PolicyConfig | None = None,
) -> dict[str, Any]:
    """One evaluation, delivered if it survived the gates and the holdout.

    The row is written either way — including for the overwhelming majority of
    ticks that decide nothing. That row is the evidence that silence was the
    right call, and without it the policy can only ever learn from talking.
    """
    moment = now or datetime.now(UTC)
    snapshot = await current_context(session, user_id, now=moment)
    decision = await evaluate(
        session, user_id, context=snapshot["features"], now=moment, policy=policy
    )
    decision["context_known"] = snapshot["known"]
    decision["delivered_to"] = (
        await deliver(session, fcm, user_id, decision) if decision["speaks"] else 0
    )
    return decision
