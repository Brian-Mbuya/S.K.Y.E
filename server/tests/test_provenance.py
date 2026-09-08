"""Where a memory came from.

The system prompt already required Jarvis to name its source when asked. Until
provenance existed it could only honour that for the current turn, so "where did
you get that?" was answerable in principle and not in practice. These tests hold
the line the prompt asserts: a traceable claim resolves to the words behind it,
and an untraceable one says so instead of inventing an origin.
"""

from __future__ import annotations

from datetime import UTC, datetime

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.memory.embeddings import HashEmbedder
from app.memory.extraction import MemoryOp, _apply
from app.models import Conversation, Memory, MemorySource, Message
from app.permissions.policy import TrustContext
from app.self_knowledge.provenance import EXTRACTED, STATED, explain
from app.tools.executor import execute_tool
from app.tools.registry import ToolContext


async def _turn(session: AsyncSession, text: str, message_id: str = "m1") -> Message:
    if await session.get(Conversation, "c1") is None:
        session.add(Conversation(id="c1", user_id="brian", title="About me"))
    message = Message(
        id=message_id,
        conversation_id="c1",
        role="user",
        content=text,
        created_at=datetime.now(UTC),
    )
    session.add(message)
    await session.commit()
    return message


async def test_remember_records_the_turn_it_came_from(db_session: AsyncSession) -> None:
    await _turn(db_session, "I'm left-handed, by the way")
    ctx = ToolContext(session=db_session, user_id="brian", message_id="m1")

    result = await execute_tool(
        "remember", {"fact": "Brian is left-handed"}, trust_context=TrustContext(), ctx=ctx
    )
    assert result.status == "ok"
    await db_session.commit()

    link = (await db_session.execute(select(MemorySource))).scalars().one()
    assert link.source_type == "message"
    assert link.source_id == "m1"
    # The user said it outright, which is the strongest evidence a fact carries.
    assert link.relation == STATED


async def test_a_fact_extracted_from_a_turn_is_marked_as_inference_not_quotation(
    db_session: AsyncSession,
) -> None:
    await _turn(db_session, "ugh, another 6am start tomorrow")
    applied = await _apply(
        MemoryOp(op="ADD", content="Brian dislikes early mornings", importance=5),
        session=db_session,
        user_id="brian",
        embedder=HashEmbedder(),
        source_message_id="m1",
    )
    await db_session.commit()
    assert applied

    link = (await db_session.execute(select(MemorySource))).scalars().one()
    assert link.relation == EXTRACTED, "a model's inference is not the user's words"


async def test_why_do_you_believe_resolves_a_fact_back_to_what_was_said(
    db_session: AsyncSession,
) -> None:
    await _turn(db_session, "I'm left-handed, by the way")
    ctx = ToolContext(session=db_session, user_id="brian", message_id="m1")
    await execute_tool(
        "remember", {"fact": "Brian is left-handed"}, trust_context=TrustContext(), ctx=ctx
    )
    await db_session.commit()

    answer = await execute_tool(
        "why_do_you_believe",
        {"fact": "left-handed"},
        trust_context=TrustContext(),
        ctx=ToolContext(session=db_session, user_id="brian"),
    )
    assert isinstance(answer.content, dict)
    assert answer.content["found"] is True
    assert answer.content["traceable"] is True
    source = answer.content["sources"][0]
    assert source["text"] == "I'm left-handed, by the way"
    assert source["conversation_title"] == "About me"
    assert source["role"] == "user"
    assert source["at"]


async def test_an_unsourced_memory_says_so_rather_than_inventing_an_origin(
    db_session: AsyncSession,
) -> None:
    memory = Memory(user_id="brian", content="Brian studies Computer Science", importance=7)
    db_session.add(memory)
    await db_session.commit()

    answer = await execute_tool(
        "why_do_you_believe",
        {"memory_id": memory.id},
        trust_context=TrustContext(),
        ctx=ToolContext(session=db_session, user_id="brian"),
    )
    assert isinstance(answer.content, dict)
    assert answer.content["found"] is True
    assert answer.content["traceable"] is False
    assert answer.content["sources"] == []


async def test_restating_a_fact_carries_its_evidence_onto_the_new_row(
    db_session: AsyncSession,
) -> None:
    """A supersession must not launder a sourced claim into an unsourced one."""
    await _turn(db_session, "I live in Embu")
    await _apply(
        MemoryOp(op="ADD", content="Brian lives in Embu", importance=6),
        session=db_session,
        user_id="brian",
        embedder=HashEmbedder(),
        source_message_id="m1",
    )
    await db_session.commit()
    original = (
        await db_session.execute(select(Memory).where(Memory.valid_to.is_(None)))
    ).scalar_one()

    await _turn(db_session, "actually I've moved to Nairobi", message_id="m2")
    await _apply(
        MemoryOp(op="UPDATE", id=original.id, content="Brian lives in Nairobi", importance=6),
        session=db_session,
        user_id="brian",
        embedder=HashEmbedder(),
        source_message_id="m2",
    )
    await db_session.commit()

    current = (
        await db_session.execute(select(Memory).where(Memory.valid_to.is_(None)))
    ).scalar_one()
    assert current.content == "Brian lives in Nairobi"

    traced = await explain(db_session, "brian", current.id)
    assert traced is not None
    ids = {source["id"] for source in traced["sources"]}
    # Both turns support the current belief: the one that established it and the
    # one that changed it. Neither is discarded.
    assert ids == {"m1", "m2"}

    # And the superseded row keeps its own history — invalidated, not destroyed.
    superseded = await explain(db_session, "brian", original.id)
    assert superseded is not None
    assert superseded["still_valid"] is False
    assert superseded["valid_to"] is not None
    assert [s["id"] for s in superseded["sources"]] == ["m1"]


async def test_provenance_is_scoped_to_the_user(db_session: AsyncSession) -> None:
    memory = Memory(user_id="someone-else", content="not Brian's", importance=5)
    db_session.add(memory)
    await db_session.commit()

    assert await explain(db_session, "brian", memory.id) is None


async def test_recording_the_same_source_twice_is_a_no_op(db_session: AsyncSession) -> None:
    await _turn(db_session, "I'm left-handed")
    ctx = ToolContext(session=db_session, user_id="brian", message_id="m1")
    await execute_tool(
        "remember", {"fact": "Brian is left-handed"}, trust_context=TrustContext(), ctx=ctx
    )
    await execute_tool(
        "remember", {"fact": "Brian is left-handed"}, trust_context=TrustContext(), ctx=ctx
    )
    await db_session.commit()

    links = (await db_session.execute(select(MemorySource))).scalars().all()
    # Two memories, one source link each — the triple is unique, not the message.
    assert len({link.memory_id for link in links}) == len(links)


async def test_a_tool_call_with_no_turn_behind_it_still_stores_the_memory(
    db_session: AsyncSession,
) -> None:
    """Provenance is best-effort, like embedding: worth a lot, never worth the row."""
    ctx = ToolContext(session=db_session, user_id="brian")  # no message_id
    result = await execute_tool(
        "remember", {"fact": "Brian is left-handed"}, trust_context=TrustContext(), ctx=ctx
    )
    await db_session.commit()

    assert result.status == "ok"
    assert (await db_session.execute(select(Memory))).scalars().all()
    assert (await db_session.execute(select(MemorySource))).scalars().all() == []
