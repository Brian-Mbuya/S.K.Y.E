"""The three M2 tools. Deliberately minimal — the registry and policy engine are
what matter at this milestone, not the tools.
"""

from __future__ import annotations

from datetime import UTC, datetime

from sqlalchemy import or_, select

from app.models import Note
from app.permissions.policy import Risk
from app.tools.registry import ToolContext, jarvis_tool


@jarvis_tool(risk=Risk.READ)
async def get_current_time() -> dict[str, str]:
    """Return the current UTC date and time. Use for "what time/day is it"."""
    now = datetime.now(UTC)
    return {"utc": now.isoformat(), "weekday": now.strftime("%A")}


@jarvis_tool(risk=Risk.WRITE)
async def create_note(title: str, body: str, ctx: ToolContext) -> dict[str, str]:
    """Save a note. Use for durable free-text the user wants kept."""
    note = Note(user_id=ctx.user_id, title=title, body=body)
    ctx.session.add(note)
    await ctx.session.flush()
    return {"id": note.id, "title": note.title}


@jarvis_tool(risk=Risk.READ)
async def search_notes(query: str, ctx: ToolContext) -> list[dict[str, str]]:
    """Search saved notes by text. Matches note titles and bodies."""
    pattern = f"%{query}%"
    stmt = (
        select(Note)
        .where(Note.user_id == ctx.user_id)
        .where(or_(Note.title.ilike(pattern), Note.body.ilike(pattern)))
        .order_by(Note.created_at.desc())
        .limit(10)
    )
    rows = (await ctx.session.execute(stmt)).scalars().all()
    return [{"id": n.id, "title": n.title, "body": n.body} for n in rows]
