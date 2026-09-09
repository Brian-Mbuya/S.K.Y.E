"""Where a memory came from.

The system prompt already demands that Jarvis name its source when asked. Until
now it could only do that for the current turn: a durable memory carried at most
one ``source_message_id``, and nothing resolved it back to the words that
produced it. So "where did you get that?" was answerable in principle and not in
practice.

This records the link at the moment the memory is written — the only moment the
evidence is actually known — and resolves it back to the message text on the way
out. A claim Jarvis cannot trace is one it should say it cannot trace.
"""

from __future__ import annotations

from datetime import UTC, datetime

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Conversation, Memory, MemorySource, Message

# How a memory relates to its source, in descending order of how much weight the
# claim can bear.
STATED = "stated"  # the user said it in so many words
EXTRACTED = "extracted"  # a model inferred it from the source
DERIVED = "derived"  # computed from other memories

_EXCERPT = 300


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


async def record_source(
    session: AsyncSession,
    *,
    user_id: str,
    memory_id: str,
    source_type: str,
    source_id: str,
    relation: str = STATED,
    source_time: datetime | None = None,
    excerpt: str | None = None,
) -> MemorySource | None:
    """Link a memory to one piece of evidence. Idempotent on the triple.

    Best-effort by design, like embedding: provenance is worth a lot and is
    never worth losing the memory over, so a duplicate link is a no-op and a
    missing source id is simply not recorded.
    """
    if not source_id:
        return None
    existing = (
        await session.execute(
            select(MemorySource).where(
                MemorySource.memory_id == memory_id,
                MemorySource.source_type == source_type,
                MemorySource.source_id == source_id,
            )
        )
    ).scalar_one_or_none()
    if existing is not None:
        return existing

    link = MemorySource(
        user_id=user_id,
        memory_id=memory_id,
        source_type=source_type,
        source_id=source_id,
        relation=relation,
        source_time=_as_utc(source_time) if source_time else None,
        excerpt=(excerpt or "")[:_EXCERPT] or None,
    )
    session.add(link)
    return link


async def carry_forward(
    session: AsyncSession, *, user_id: str, from_memory_id: str, to_memory_id: str
) -> int:
    """Copy a superseded memory's evidence onto the row replacing it.

    Restating a fact does not destroy why it was believed in the first place.
    Without this, every supersession quietly launders a sourced claim into an
    unsourced one, and the store gets less defensible the longer it is used.
    """
    sources = (
        (
            await session.execute(
                select(MemorySource).where(MemorySource.memory_id == from_memory_id)
            )
        )
        .scalars()
        .all()
    )
    carried = 0
    for source in sources:
        link = await record_source(
            session,
            user_id=user_id,
            memory_id=to_memory_id,
            source_type=source.source_type,
            source_id=source.source_id,
            relation=source.relation,
            source_time=source.source_time,
            excerpt=source.excerpt,
        )
        if link is not None:
            carried += 1
    return carried


async def explain(session: AsyncSession, user_id: str, memory_id: str) -> dict[str, object] | None:
    """A memory and the evidence behind it, with message text resolved.

    Returns ``sources: []`` for a memory nothing was recorded against — which is
    a real answer ("I have this written down but not where it came from"), and a
    different one from inventing a plausible origin.
    """
    memory = await session.get(Memory, memory_id)
    if memory is None or memory.user_id != user_id:
        return None

    links = (
        (
            await session.execute(
                select(MemorySource)
                .where(MemorySource.memory_id == memory_id)
                .order_by(MemorySource.source_time.asc())
            )
        )
        .scalars()
        .all()
    )

    message_ids = [link.source_id for link in links if link.source_type == "message"]
    messages: dict[str, tuple[Message, str | None]] = {}
    if message_ids:
        rows = (
            await session.execute(
                select(Message, Conversation.title)
                .join(Conversation, Conversation.id == Message.conversation_id)
                .where(Message.id.in_(message_ids))
            )
        ).all()
        messages = {message.id: (message, title) for message, title in rows}

    sources: list[dict[str, object]] = []
    for link in links:
        entry: dict[str, object] = {
            "type": link.source_type,
            "id": link.source_id,
            "relation": link.relation,
            "at": link.source_time.isoformat() if link.source_time else None,
        }
        found = messages.get(link.source_id)
        if found is not None:
            message, title = found
            entry["role"] = message.role
            entry["text"] = message.content[:_EXCERPT]
            entry["conversation_id"] = message.conversation_id
            entry["conversation_title"] = title
            entry["at"] = _as_utc(message.created_at).isoformat()
        elif link.excerpt:
            entry["text"] = link.excerpt
        sources.append(entry)

    return {
        "memory_id": memory.id,
        "fact": memory.content,
        "importance": memory.importance,
        "still_valid": memory.valid_to is None,
        "valid_from": _as_utc(memory.valid_from).isoformat() if memory.valid_from else None,
        "valid_to": _as_utc(memory.valid_to).isoformat() if memory.valid_to else None,
        "sources": sources,
        "traceable": bool(sources),
    }
