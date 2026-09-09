"""The built-in tools. Kept deliberately small; the registry and policy engine
are what matter. All writers that store free text also embed it on write.
"""

from __future__ import annotations

from datetime import UTC, datetime
from typing import Any
from zoneinfo import ZoneInfo

from sqlalchemy import or_, select

from app.memory.claims import retire_claim
from app.memory.embeddings import safe_embed
from app.models import Memory, Note, Preference, Profile, Reminder, Task
from app.permissions.policy import Risk
from app.self_knowledge.provenance import STATED, record_source
from app.tools.registry import ToolContext, jarvis_tool


@jarvis_tool(risk=Risk.READ)
async def get_current_time(timezone: str = "Africa/Nairobi") -> dict[str, str]:
    """Return local date/time. Defaults to East Africa Time; use device timezone if provided."""
    now = datetime.now(ZoneInfo(timezone))
    return {
        "local": now.isoformat(),
        "timezone": timezone,
        "utc": now.astimezone(UTC).isoformat(),
        "weekday": now.strftime("%A"),
    }


# --- notes ---------------------------------------------------------------------


@jarvis_tool(risk=Risk.WRITE)
async def create_note(title: str, body: str, ctx: ToolContext) -> dict[str, str]:
    """Save a note. Use for durable free-text the user wants kept."""
    embedding = await safe_embed(ctx.embedder, body)
    note = Note(
        user_id=ctx.user_id,
        title=title,
        body=body,
        embedding=embedding,
        embedding_model=ctx.embedder.model_version if embedding is not None else None,
    )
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


@jarvis_tool(risk=Risk.SENSITIVE)
async def delete_note(note_id: str, ctx: ToolContext) -> dict[str, Any]:
    """Permanently delete a note by its id. This is irreversible."""
    note = await ctx.session.get(Note, note_id)
    if note is None or note.user_id != ctx.user_id:
        return {"error": "Note not found."}
    await ctx.session.delete(note)
    await ctx.session.flush()
    return {"deleted": note_id}


# --- memory --------------------------------------------------------------------


@jarvis_tool(risk=Risk.WRITE, trusted_only=True)
async def remember(fact: str, ctx: ToolContext) -> dict[str, str]:
    """Store a durable fact about the user that should persist across sessions."""
    embedding = await safe_embed(ctx.embedder, fact)
    memory = Memory(
        user_id=ctx.user_id,
        content=fact,
        importance=6,
        embedding=embedding,
        embedding_model=ctx.embedder.model_version if embedding is not None else None,
    )
    ctx.session.add(memory)
    await ctx.session.flush()
    # The user said this in so many words, so the relation is "stated" — the
    # strongest kind of evidence a memory can carry.
    if ctx.message_id:
        memory.source_message_id = ctx.message_id
        await record_source(
            ctx.session,
            user_id=ctx.user_id,
            memory_id=memory.id,
            source_type="message",
            source_id=ctx.message_id,
            relation=STATED,
            excerpt=fact,
        )
        await ctx.session.flush()
    return {"id": memory.id, "remembered": fact}


@jarvis_tool(risk=Risk.WRITE, trusted_only=True)
async def forget(query: str, ctx: ToolContext) -> dict[str, int]:
    """Forget stored facts matching a text query. Invalidates, never hard-deletes."""
    stmt = select(Memory).where(
        Memory.user_id == ctx.user_id,
        Memory.valid_to.is_(None),
        Memory.content.ilike(f"%{query}%"),
    )
    rows = (await ctx.session.execute(stmt)).scalars().all()
    now = datetime.now(UTC)
    for memory in rows:
        # Through retire_claim, so the temporal layer closes with the memory.
        # Two places deciding what is still true is two places to disagree.
        await retire_claim(ctx.session, ctx.user_id, memory_id=memory.id, at=now)
    await ctx.session.flush()
    return {"forgotten": len(rows)}


# Embeds the query before it can search.
@jarvis_tool(risk=Risk.READ, expected_seconds=2.0)
async def search_memory(ctx: ToolContext, query: str = "") -> list[dict[str, Any]]:
    """Recall durable facts saved about the user. Pass a query to filter by text, or
    leave it empty for the most important recent facts. Forgotten facts are never
    returned. Use this before saying you don't know something about the user."""
    stmt = select(Memory).where(Memory.user_id == ctx.user_id, Memory.valid_to.is_(None))
    if query.strip():
        stmt = stmt.where(Memory.content.ilike(f"%{query.strip()}%"))
    stmt = stmt.order_by(Memory.importance.desc(), Memory.created_at.desc()).limit(10)
    rows = (await ctx.session.execute(stmt)).scalars().all()
    return [{"id": m.id, "fact": m.content, "importance": m.importance} for m in rows]


# --- profile & preferences -----------------------------------------------------


@jarvis_tool(risk=Risk.READ)
async def get_profile(ctx: ToolContext) -> dict[str, str | None]:
    """Return the user's profile (display name, timezone)."""
    profile = (
        await ctx.session.execute(select(Profile).where(Profile.user_id == ctx.user_id))
    ).scalar_one_or_none()
    if profile is None:
        return {"display_name": None, "tz": "Africa/Nairobi"}
    return {"display_name": profile.display_name, "tz": profile.tz}


@jarvis_tool(risk=Risk.WRITE, trusted_only=True)
async def set_preference(key: str, value: str, ctx: ToolContext) -> dict[str, str]:
    """Set a user preference (a key/value setting)."""
    existing = (
        await ctx.session.execute(
            select(Preference).where(Preference.user_id == ctx.user_id, Preference.key == key)
        )
    ).scalar_one_or_none()
    if existing is None:
        ctx.session.add(Preference(user_id=ctx.user_id, key=key, value=value))
    else:
        existing.value = value
    await ctx.session.flush()
    return {"key": key, "value": value}


@jarvis_tool(risk=Risk.READ)
async def get_preferences(ctx: ToolContext, key: str = "") -> dict[str, Any]:
    """Read the user's saved preferences as key/value pairs. Pass a key to read just
    that one, or leave it empty to read them all. Use this before asking the user for
    a setting you may already have."""
    stmt = select(Preference).where(Preference.user_id == ctx.user_id)
    if key.strip():
        stmt = stmt.where(Preference.key == key.strip())
    stmt = stmt.order_by(Preference.key).limit(100)
    rows = (await ctx.session.execute(stmt)).scalars().all()
    return {p.key: p.value for p in rows}


# --- tasks ---------------------------------------------------------------------


@jarvis_tool(risk=Risk.WRITE)
async def create_task(title: str, ctx: ToolContext, detail: str = "") -> dict[str, str]:
    """Create a to-do task."""
    task = Task(user_id=ctx.user_id, title=title, detail=detail or None)
    ctx.session.add(task)
    await ctx.session.flush()
    return {"id": task.id, "title": task.title}


@jarvis_tool(risk=Risk.WRITE)
async def complete_task(task_id: str, ctx: ToolContext) -> dict[str, Any]:
    """Mark a task complete by its id."""
    task = await ctx.session.get(Task, task_id)
    if task is None or task.user_id != ctx.user_id:
        return {"error": "Task not found."}
    task.status = "done"
    task.completed_at = datetime.now(UTC)
    await ctx.session.flush()
    return {"id": task.id, "status": "done"}


@jarvis_tool(risk=Risk.WRITE)
async def reopen_task(task_id: str, ctx: ToolContext) -> dict[str, Any]:
    """Put a completed task back on the open list (undo a completion)."""
    task = await ctx.session.get(Task, task_id)
    if task is None or task.user_id != ctx.user_id:
        return {"error": "Task not found."}
    task.status = "pending"
    task.completed_at = None
    await ctx.session.flush()
    return {"id": task.id, "status": "pending"}


@jarvis_tool(risk=Risk.READ)
async def list_tasks(ctx: ToolContext) -> list[dict[str, str]]:
    """List the user's open (pending) tasks."""
    stmt = (
        select(Task)
        .where(Task.user_id == ctx.user_id, Task.status == "pending")
        .order_by(Task.created_at)
    )
    rows = (await ctx.session.execute(stmt)).scalars().all()
    return [{"id": t.id, "title": t.title} for t in rows]


# --- reminders -----------------------------------------------------------------


def _parse_fire_at(fire_at: str, tz_name: str) -> datetime:
    dt = datetime.fromisoformat(fire_at)
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=ZoneInfo(tz_name))
    return dt.astimezone(UTC)


@jarvis_tool(risk=Risk.WRITE)
async def create_reminder(
    text: str, fire_at: str, ctx: ToolContext, rrule: str = "", tz: str = "Africa/Nairobi"
) -> dict[str, str]:
    """Schedule a reminder. Pass fire_at as an ISO 8601 datetime (the first time
    it should fire) and, for a repeating reminder, an RFC 5545 rrule string like
    "FREQ=DAILY". Do the natural-language time parsing yourself — pass a concrete
    datetime and timezone; the tool does not parse prose."""
    fire_utc = _parse_fire_at(fire_at, tz)
    reminder = Reminder(
        user_id=ctx.user_id,
        text=text,
        rrule=rrule or None,
        tz=tz,
        dtstart=fire_utc,
        next_fire_at=fire_utc,
        active=True,
    )
    ctx.session.add(reminder)
    await ctx.session.flush()
    return {"id": reminder.id, "text": text, "next_fire_at": fire_utc.isoformat()}


@jarvis_tool(risk=Risk.READ)
async def list_reminders(ctx: ToolContext) -> list[dict[str, str]]:
    """List the user's active (scheduled) reminders."""
    stmt = (
        select(Reminder)
        .where(Reminder.user_id == ctx.user_id, Reminder.active.is_(True))
        .order_by(Reminder.next_fire_at)
    )
    rows = (await ctx.session.execute(stmt)).scalars().all()
    return [
        {
            "id": r.id,
            "text": r.text,
            "next_fire_at": r.next_fire_at.isoformat() if r.next_fire_at else "",
        }
        for r in rows
    ]


@jarvis_tool(risk=Risk.WRITE)
async def cancel_reminder(reminder_id: str, ctx: ToolContext) -> dict[str, Any]:
    """Cancel a scheduled reminder by its id."""
    reminder = await ctx.session.get(Reminder, reminder_id)
    if reminder is None or reminder.user_id != ctx.user_id:
        return {"error": "Reminder not found."}
    reminder.active = False
    reminder.next_fire_at = None
    await ctx.session.flush()
    return {"id": reminder.id, "cancelled": True}
