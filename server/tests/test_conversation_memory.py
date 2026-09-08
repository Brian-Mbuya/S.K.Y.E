"""Conversation memory: what survives a restart, and what must never be lost.

The failure these defend against is concrete. A batch of work was defined,
half of it was done, the session reset, and "continue with a166-a168 under the
same rules" got "I no longer have the case definitions" — because the task
lived in a context window rather than in the database.
"""

from __future__ import annotations

from types import SimpleNamespace

import pytest
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.memory.conversation import (
    RECENT_MESSAGES,
    WorkingState,
    build_context,
    get_working_state,
    maybe_summarise,
    save_working_state,
    touch_conversation,
    update_working_state,
)
from app.models import Conversation, ConversationSummary, Message

USER = "brian"
CONV = "conv-1"


async def _conversation(session: AsyncSession, conversation_id: str = CONV) -> Conversation:
    conversation = Conversation(id=conversation_id, user_id=USER)
    session.add(conversation)
    await session.flush()
    return conversation


async def _say(session: AsyncSession, role: str, content: str, conversation_id: str = CONV) -> None:
    session.add(Message(conversation_id=conversation_id, role=role, content=content))
    await session.flush()


def _brain(**state):
    class FakeBrain:
        async def reason(self, messages, **kwargs):
            model = kwargs.get("response_model")
            if model is None:
                return SimpleNamespace(text=state.get("summary", "notes"), model="test")
            return model(**state.get("extracted", {}))

    return FakeBrain()


# --- working memory is structural, not prose -------------------------------


async def test_working_state_renders_the_task_verbatim(db_session: AsyncSession) -> None:
    """The identifiers are the whole point. A paraphrase is useless."""
    await _conversation(db_session)
    state = WorkingState(
        objective="Phase 5 benchmark grounding",
        workflow="benchmark verification",
        last_completed_step="a160-a165",
        next_expected_step="a166-a168",
        entities={"cases": "a160-a171"},
        constraints=["Study corpus only", "no general knowledge"],
    )
    await save_working_state(db_session, CONV, USER, state)
    await db_session.commit()

    rendered = (await get_working_state(db_session, CONV)).render()
    assert "a166-a168" in rendered
    assert "a160-a165" in rendered
    assert "a160-a171" in rendered
    assert "Study corpus only" in rendered
    assert "no general knowledge" in rendered
    # And it tells the model what "continue" means.
    assert "continue" in rendered.lower()


async def test_the_task_survives_a_restart(db_session: AsyncSession) -> None:
    """C: define a160-a171, complete a160-a165, restart, say "continue"."""
    await _conversation(db_session)
    await save_working_state(
        db_session,
        CONV,
        USER,
        WorkingState(
            objective="Verify benchmark cases",
            entities={"cases": "a160-a171"},
            last_completed_step="a160-a165",
            next_expected_step="a166-a168",
            constraints=["Study materials only"],
        ),
    )
    await db_session.commit()
    db_session.expunge_all()  # nothing left in memory: as if the process restarted

    memory_block, _messages = await build_context(db_session, CONV)
    assert "a166-a168" in memory_block
    assert "Study materials only" in memory_block


async def test_a_turn_that_ignores_the_task_does_not_erase_it(
    db_session: AsyncSession,
) -> None:
    """The merge rule. A model that returns nothing about the objective must
    not be able to wipe it — that is precisely how "continue" stops working."""
    await _conversation(db_session)
    await save_working_state(
        db_session,
        CONV,
        USER,
        WorkingState(objective="Verify cases", next_expected_step="a166-a168"),
    )
    await db_session.commit()

    merged = await update_working_state(
        db_session,
        CONV,
        USER,
        user_message="thanks!",
        assistant_reply="no problem",
        brain=_brain(extracted={"has_task": False}),
    )
    assert merged.objective == "Verify cases"
    assert merged.next_expected_step == "a166-a168"


async def test_progress_advances_without_losing_the_definitions(
    db_session: AsyncSession,
) -> None:
    await _conversation(db_session)
    await save_working_state(
        db_session,
        CONV,
        USER,
        WorkingState(
            objective="Verify cases",
            entities={"cases": "a160-a171"},
            constraints=["Study corpus only"],
            next_expected_step="a160-a165",
        ),
    )
    await db_session.commit()

    merged = await update_working_state(
        db_session,
        CONV,
        USER,
        user_message="a160-a165 are done",
        assistant_reply="Recorded.",
        brain=_brain(
            extracted={
                "has_task": True,
                "last_completed_step": "a160-a165",
                "next_expected_step": "a166-a168",
            }
        ),
    )
    assert merged.last_completed_step == "a160-a165"
    assert merged.next_expected_step == "a166-a168"
    # Carried forward, not re-stated by the model:
    assert merged.entities["cases"] == "a160-a171"
    assert "Study corpus only" in merged.constraints


async def test_a_failing_memory_update_leaves_the_old_state_intact(
    db_session: AsyncSession,
) -> None:
    await _conversation(db_session)
    await save_working_state(db_session, CONV, USER, WorkingState(objective="Keep me"))
    await db_session.commit()

    class Exploding:
        async def reason(self, *a, **k):
            raise RuntimeError("provider down")

    merged = await update_working_state(
        db_session, CONV, USER, user_message="x", assistant_reply="y", brain=Exploding()
    )
    assert merged.objective == "Keep me"


# --- simple recall ---------------------------------------------------------


async def test_a_fact_from_an_earlier_turn_is_still_in_context(
    db_session: AsyncSession,
) -> None:
    """A: "my test phrase is blue zebra 47", restart, "what was my test phrase?"."""
    await _conversation(db_session)
    await _say(db_session, "user", "My test phrase is blue zebra 47.")
    await _say(db_session, "assistant", "Noted.")
    await db_session.commit()
    db_session.expunge_all()

    _memory, messages = await build_context(db_session, CONV)
    assert any("blue zebra 47" in m["content"] for m in messages)


# --- bounded context -------------------------------------------------------


async def test_context_does_not_grow_without_bound(db_session: AsyncSession) -> None:
    await _conversation(db_session)
    for index in range(60):
        await _say(db_session, "user", f"message number {index} " + "padding " * 40)
    await db_session.commit()

    _memory, messages = await build_context(db_session, CONV)
    assert len(messages) <= RECENT_MESSAGES
    assert sum(len(m["content"]) for m in messages) < 40_000


async def test_the_task_block_is_kept_even_when_the_transcript_is_trimmed(
    db_session: AsyncSession,
) -> None:
    """Trimming must never drop the active workflow — that is the one thing
    the whole mechanism exists to preserve."""
    await _conversation(db_session)
    await save_working_state(db_session, CONV, USER, WorkingState(next_expected_step="a166-a168"))
    for index in range(60):
        await _say(db_session, "user", f"filler {index} " + "x" * 500)
    await db_session.commit()

    memory_block, messages = await build_context(db_session, CONV, budget=500)
    assert "a166-a168" in memory_block
    assert messages, "some recent history should survive"


# --- summarisation ---------------------------------------------------------


async def test_older_messages_are_folded_into_a_summary(db_session: AsyncSession) -> None:
    await _conversation(db_session)
    for index in range(30):
        await _say(db_session, "user", f"turn {index}")
    await db_session.commit()

    await maybe_summarise(db_session, CONV, USER, brain=_brain(summary="decided X; pending Y"))
    await db_session.commit()

    summary = (
        await db_session.scalars(
            select(ConversationSummary).where(ConversationSummary.conversation_id == CONV)
        )
    ).one()
    assert "decided X" in summary.summary
    assert summary.message_count > 0

    memory_block, _messages = await build_context(db_session, CONV)
    assert "decided X" in memory_block


async def test_a_short_conversation_is_not_summarised(db_session: AsyncSession) -> None:
    await _conversation(db_session)
    await _say(db_session, "user", "hello")
    await db_session.commit()

    await maybe_summarise(db_session, CONV, USER, brain=_brain(summary="should not run"))
    assert (
        await db_session.scalars(
            select(ConversationSummary).where(ConversationSummary.conversation_id == CONV)
        )
    ).one_or_none() is None


# --- isolation -------------------------------------------------------------


async def test_a_new_chat_starts_with_no_working_memory(db_session: AsyncSession) -> None:
    """F: New chat must not inherit the previous conversation's task."""
    await _conversation(db_session, "old")
    await save_working_state(
        db_session, "old", USER, WorkingState(objective="Old task", next_expected_step="a166")
    )
    await _conversation(db_session, "fresh")
    await db_session.commit()

    memory_block, messages = await build_context(db_session, "fresh")
    assert memory_block == ""
    assert messages == []
    assert (await get_working_state(db_session, "fresh")).is_empty()


async def test_a_failed_turn_is_not_replayed_as_context(db_session: AsyncSession) -> None:
    """A message that never got an answer should not read as part of the
    conversation on the next turn."""
    await _conversation(db_session)
    session_message = Message(
        conversation_id=CONV, role="user", content="this one failed", status="failed"
    )
    db_session.add(session_message)
    await _say(db_session, "user", "this one worked")
    await db_session.commit()

    _memory, messages = await build_context(db_session, CONV)
    contents = [m["content"] for m in messages]
    assert "this one worked" in contents
    assert "this one failed" not in contents


async def test_a_conversation_gets_a_title_from_its_first_message(
    db_session: AsyncSession,
) -> None:
    conversation = await _conversation(db_session)
    await touch_conversation(db_session, conversation, first_message="Help me set up my semester")
    await db_session.commit()

    assert conversation.title == "Help me set up my semester"
    assert conversation.updated_at is not None


@pytest.mark.parametrize("role", ["user", "assistant"])
async def test_context_preserves_who_said_what(db_session: AsyncSession, role: str) -> None:
    await _conversation(db_session)
    await _say(db_session, role, "a specific statement")
    await db_session.commit()

    _memory, messages = await build_context(db_session, CONV)
    assert messages[0]["role"] == role
