"""Self-knowledge tools.

All READ. Jarvis may look itself up; it may not write its own record — a
capability row comes from the registry and a change row comes from git, and an
assistant that could edit either could tell you it can do things it cannot.

The time vocabulary is shared with ``memory.recall``: "what changed yesterday"
and "what did we talk about yesterday" resolve the same range, in the same
timezone, by the same code.
"""

from __future__ import annotations

from typing import Any

from sqlalchemy import Text, or_, select

from app.config import get_settings
from app.memory.recall import PERIODS, resolve_range, user_timezone
from app.models import Capability, Memory, SystemChange
from app.permissions.policy import Risk
from app.self_knowledge.availability import UNKNOWN, current
from app.self_knowledge.provenance import explain
from app.self_knowledge.service import self_state
from app.tools.registry import ToolContext, jarvis_tool

_MAX_CHANGES = 40


@jarvis_tool(risk=Risk.READ)
async def get_self_state(ctx: ToolContext) -> dict[str, Any]:
    """What you currently are: version, how many capabilities, last recorded change.

    Use this for "what version are you", "what can you do now", "what changed
    recently". Report the numbers as given. If history_ingested is false, no
    commit history has been loaded — say that, rather than saying nothing has
    changed.
    """
    return await self_state(ctx.session, app_version=get_settings().app_version)


@jarvis_tool(risk=Risk.READ)
async def get_capability(ctx: ToolContext, name: str = "") -> dict[str, Any]:
    """Whether a capability is registered, and whether it works right now.

    Use this before claiming or denying an ability — "can you read my
    notifications", "can you remind me". Pass a name or a fragment of one; omit
    it to list everything.

    Two separate facts come back and must not be merged. `available` says the
    tool is wired up. `status` says whether it would work if you tried it now:
    available / degraded / unavailable / unknown. A registered tool with status
    unavailable means "I have this and it is not working" — say that, and say
    why, rather than promising the action.

    Finding nothing means you have no registered capability for it. That is not
    the same as "this is impossible": say you have no way to do it, not that it
    cannot be done.
    """
    stmt = select(Capability)
    query = name.strip()
    if query:
        pattern = f"%{query}%"
        stmt = stmt.where(
            or_(Capability.name.ilike(pattern), Capability.description.ilike(pattern))
        )
    rows = (await ctx.session.execute(stmt.order_by(Capability.name.asc()))).scalars().all()

    if not rows:
        return {
            "query": query or None,
            "found": 0,
            "capabilities": [],
            # Deliberately not "you cannot do this". No registered capability is
            # a fact about Jarvis; impossibility is a claim about the world, and
            # they are not the same statement.
            "note": (
                "No registered capability matches. Report that you have no way to do "
                "this — a fact about you, not a claim about the world. If nothing at "
                "all is listed, capabilities have not been synced yet."
            ),
        }

    states = await current(ctx.session)
    return {
        "query": query or None,
        "found": len(rows),
        "capabilities": [
            {
                "name": row.name,
                "does": row.description,
                "permission": row.risk,
                "needs_confirmation": row.confirm_required,
                # Structural: the tool is wired up.
                "registered": row.removed_at is None,
                "removed_at": row.removed_at.isoformat() if row.removed_at else None,
                # Runtime: whether it would work if used now. Never observed
                # stays "unknown" — absence of evidence is not availability.
                "status": (states[row.name].status if row.name in states else UNKNOWN),
                "status_reason": (
                    states[row.name].reason if row.name in states else "never observed"
                ),
                "status_observed_at": (
                    states[row.name].observed_at.isoformat() if row.name in states else None
                ),
            }
            for row in rows
        ],
    }


@jarvis_tool(risk=Risk.READ)
async def search_system_changes(
    ctx: ToolContext,
    period: str = "last_7_days",
    date: str = "",
    query: str = "",
    limit: int = 20,
) -> dict[str, Any]:
    """What changed in your own code, by time or by text.

    Use this for "what did I add to you yesterday", "when did you get X",
    "why do you do Y now". Answer from the commits it returns and cite the
    short SHA and the date. If change_count is 0 either nothing changed in that
    window or no history has been ingested — get_self_state distinguishes them.

    period: one of today, yesterday, this_week, last_week, last_7_days,
    this_month, last_month, all. date is YYYY-MM-DD or a YYYY-MM-DD..YYYY-MM-DD
    span and takes precedence. query filters on the commit subject, body or a
    changed path.
    """
    tz = await user_timezone(ctx.session, ctx.user_id)
    try:
        window = resolve_range(period, tz=tz, date=date)
    except ValueError as exc:
        return {"error": str(exc), "periods": list(PERIODS)}

    stmt = select(SystemChange).where(
        SystemChange.occurred_at >= window.start_utc,
        SystemChange.occurred_at < window.end_utc,
    )
    text = query.strip()
    if text:
        pattern = f"%{text}%"
        stmt = stmt.where(
            or_(
                SystemChange.subject.ilike(pattern),
                SystemChange.body.ilike(pattern),
                # The path list is JSON; both backends store it as text, so a
                # cast makes "which commit touched the planner?" one query.
                SystemChange.files_changed.cast(Text).ilike(pattern),
            )
        )
    capped = max(1, min(int(limit), _MAX_CHANGES))
    rows = (
        (await ctx.session.execute(stmt.order_by(SystemChange.occurred_at.desc()).limit(capped)))
        .scalars()
        .all()
    )

    return {
        "range": {"period": period if not date.strip() else "explicit", **window.as_dict()},
        "query": text or None,
        "change_count": len(rows),
        "changes": [
            {
                "sha": row.git_sha[:12],
                "subject": row.subject,
                "at": row.occurred_at.isoformat(),
                "class": row.change_class,
                "files": list(row.files_changed or [])[:12],
                "lines": {"added": row.insertions, "removed": row.deletions},
            }
            for row in rows
        ],
    }


@jarvis_tool(risk=Risk.READ)
async def why_do_you_believe(
    ctx: ToolContext, fact: str = "", memory_id: str = ""
) -> dict[str, Any]:
    """Trace a stored fact back to what you were actually told.

    Use this whenever the user asks where something came from, or challenges a
    fact you stated. Pass memory_id if you have it, otherwise a fragment of the
    fact. If traceable is false, say the claim is recorded but its origin is
    not — never construct a plausible source.
    """
    target = memory_id.strip()
    if not target:
        text = fact.strip()
        if not text:
            return {"error": "pass a fact fragment or a memory_id"}
        row = (
            await ctx.session.execute(
                select(Memory)
                .where(Memory.user_id == ctx.user_id, Memory.content.ilike(f"%{text}%"))
                .order_by(Memory.valid_to.is_(None).desc(), Memory.created_at.desc())
                .limit(1)
            )
        ).scalar_one_or_none()
        if row is None:
            return {"found": False, "note": "No stored fact matches that."}
        target = row.id

    result = await explain(ctx.session, ctx.user_id, target)
    if result is None:
        return {"found": False, "note": "No such memory."}
    return {"found": True, **result}
