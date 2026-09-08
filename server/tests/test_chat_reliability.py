"""Chat turn reliability: every way a turn can fail, and what the user sees.

These exist because the same bug hid three times behind one message —
"I didn't manage a reply that time" — with HTTP 200 and nothing in the logs.
The rule now is that the fallback is only ever reached after the real failure
has been recorded, and the user's message survives it.
"""

from __future__ import annotations

import asyncio
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest
from fastapi import BackgroundTasks, HTTPException
from sqlalchemy import select

import app.chat as chat_module
from app.brain.provider import BrainResponse, ToolCall
from app.config import get_settings
from app.models import Message
from app.observability import TurnTrace
from app.permissions.policy import TrustContext
from app.tools.registry import ToolContext


@pytest.fixture
def harness(monkeypatch, db_session):
    """A chat endpoint with a scripted brain and no external services."""
    calls: list = []
    responses: list = []

    async def reason(messages, **kwargs):
        calls.append(messages)
        if not responses:
            return BrainResponse(text="ok", model="test")
        nxt = responses.pop(0)
        if isinstance(nxt, Exception):
            raise nxt
        return nxt

    monkeypatch.setattr(
        chat_module, "build_brain", AsyncMock(return_value=SimpleNamespace(reason=reason))
    )
    monkeypatch.setattr(chat_module, "get_embedder", lambda _s: None)
    monkeypatch.setattr(chat_module, "get_fcm_sender", lambda _s: None)
    monkeypatch.setattr(chat_module, "recall_context", AsyncMock(return_value=""))
    monkeypatch.setattr(chat_module, "_run_extraction", AsyncMock())
    monkeypatch.setattr(chat_module, "_update_memory", AsyncMock())
    settings = get_settings().model_copy(
        update={"gemini_api_key": "test", "jarvis_memory_extraction": False}
    )

    async def send(**kwargs):
        background = BackgroundTasks()
        result = await chat_module.chat(
            chat_module.ChatRequest(**kwargs),
            background,
            user_id="brian",
            settings=settings,
            session=db_session,
        )
        await background()
        return result

    return SimpleNamespace(send=send, calls=calls, responses=responses)


def _tool_turn(name: str, args: str = "{}") -> BrainResponse:
    return BrainResponse(
        model="test", tool_calls=[ToolCall(id=f"c{name}", name=name, arguments=args)]
    )


# --- the happy paths -------------------------------------------------------


async def test_a_trivial_message_needs_no_tools(db_session, harness) -> None:
    harness.responses.append(BrainResponse(text="Still here.", model="test"))
    result = await harness.send(message="still hitting the same problem?", attachment_ids=[])

    assert result.reply == "Still here."
    assert len(harness.calls) == 1  # one model call, no tool round-trips


async def test_a_one_tool_turn_answers(db_session, harness) -> None:
    harness.responses.extend(
        [_tool_turn("list_units"), BrainResponse(text="You have no units.", model="test")]
    )
    result = await harness.send(message="what units do I have?", attachment_ids=[])
    assert result.reply == "You have no units."


async def test_a_multi_tool_turn_answers(db_session, harness) -> None:
    harness.responses.extend(
        [
            _tool_turn("list_units"),
            _tool_turn("get_current_semester"),
            BrainResponse(text="Nothing set up yet.", model="test"),
        ]
    )
    result = await harness.send(message="summarise my semester", attachment_ids=[])
    assert result.reply == "Nothing set up yet."


# --- the failure that was hiding -------------------------------------------


async def test_a_repeated_tool_call_is_answered_from_the_first_result(db_session, harness) -> None:
    """The observed failure: the model spent every round re-running one search,
    inflating the context until the final call returned nothing."""
    harness.responses.extend(
        [
            _tool_turn("list_units"),
            _tool_turn("list_units"),  # identical — must not run again
            BrainResponse(text="Done looking.", model="test"),
        ]
    )
    result = await harness.send(message="check twice", attachment_ids=[])

    assert result.reply == "Done looking."
    tool_messages = [
        m for call in harness.calls for m in call if isinstance(m, dict) and m.get("role") == "tool"
    ]
    assert any("already_called" in m["content"] for m in tool_messages)


async def test_exhausting_tool_rounds_still_produces_an_answer(db_session, harness) -> None:
    """Running out of rounds is not a dead end: the model is asked once more
    with tools removed so it has to answer from what it has."""
    for index in range(chat_module._MAX_TOOL_ROUNDS):
        harness.responses.append(_tool_turn("list_units", f'{{"n": {index}}}'))
    harness.responses.append(BrainResponse(text="Here is what I found.", model="test"))

    result = await harness.send(message="dig deep", attachment_ids=[])
    assert result.reply == "Here is what I found."
    # The last call must have carried no tools, forcing an answer.
    assert "Do not call any more tools" in harness.calls[-1][-1]["content"]


async def test_an_empty_reply_says_what_happened(db_session, harness) -> None:
    """The old message was "I didn't manage a reply" for every cause. It now
    names the failure and tells the user their message is kept."""
    harness.responses.append(BrainResponse(text="", model="test"))
    result = await harness.send(message="hello", attachment_ids=[])

    assert "Retry" in result.reply
    assert "saved" in result.reply


# --- failures keep the user's turn -----------------------------------------


async def test_a_provider_failure_keeps_the_user_message(db_session, harness) -> None:
    """The handler used to roll back the transaction, which threw away what the
    user typed — so Retry had nothing to retry."""
    harness.responses.append(RuntimeError("provider exploded"))

    with pytest.raises(HTTPException) as exc:
        await harness.send(message="remember this important thing", attachment_ids=[])
    assert exc.value.status_code == 502

    rows = list((await db_session.scalars(select(Message))).all())
    saved = [m for m in rows if m.role == "user"]
    assert len(saved) == 1
    assert saved[0].content == "remember this important thing"
    assert saved[0].status == "failed"
    assert "RuntimeError" in (saved[0].error or "")


async def test_a_502_carries_what_a_retry_needs(db_session, harness) -> None:
    """A reference the log can be searched by, and the ids that let the phone
    resend this message rather than a second copy of it."""
    harness.responses.append(RuntimeError("upstream 500"))
    with pytest.raises(HTTPException) as exc:
        await harness.send(message="hi", attachment_ids=[])

    detail = exc.value.detail
    assert detail["ref"]
    assert detail["conversation_id"]
    assert detail["retry_of"]
    # What the user reads must not carry the exception.
    assert "RuntimeError" not in detail["message"]


async def test_retry_reuses_the_message_instead_of_duplicating_it(db_session, harness) -> None:
    harness.responses.append(RuntimeError("timeout"))
    with pytest.raises(HTTPException):
        await harness.send(message="the important question", attachment_ids=[])

    failed = (await db_session.scalars(select(Message).where(Message.role == "user"))).one()
    conversation_id = failed.conversation_id

    harness.responses.append(BrainResponse(text="Answered at last.", model="test"))
    result = await harness.send(
        message="the important question",
        conversation_id=conversation_id,
        retry_of=failed.id,
        attachment_ids=[],
    )

    assert result.reply == "Answered at last."
    assert result.conversation_id == conversation_id
    users = list((await db_session.scalars(select(Message).where(Message.role == "user"))).all())
    assert len(users) == 1, "retry must not duplicate the user's message"
    assert users[0].status == "complete"


async def test_a_cancelled_client_does_not_corrupt_the_conversation(
    db_session, harness, monkeypatch
) -> None:
    """The phone giving up mid-turn must leave the user message recoverable
    rather than half-written."""

    async def never_finishes(messages, **kwargs):
        await asyncio.sleep(30)
        return BrainResponse(text="too late", model="test")

    # Through monkeypatch so it is undone: assigning the module attribute
    # directly leaks a hanging brain into whatever test runs next.
    monkeypatch.setattr(
        chat_module, "build_brain", AsyncMock(return_value=SimpleNamespace(reason=never_finishes))
    )
    task = asyncio.create_task(harness.send(message="slow one", attachment_ids=[]))
    await asyncio.sleep(0.05)
    task.cancel()
    with pytest.raises(asyncio.CancelledError):
        await task

    saved = list((await db_session.scalars(select(Message).where(Message.role == "user"))).all())
    assert len(saved) == 1
    assert saved[0].content == "slow one"


# --- tracing ---------------------------------------------------------------


def test_a_trace_records_the_stage_it_died_at() -> None:
    trace = TurnTrace(request_id="abc123", conversation_id="conv", user_ref="hashed")
    trace.enter("model_round_2")
    trace.record_model(120, "test-model")
    trace.record_tool(30, ok=False)
    trace.finish("error", error=TimeoutError("upstream timed out"))

    fields = trace.fields()
    assert fields["request_id"] == "abc123"
    assert fields["stage"] == "model_round_2"
    assert fields["error_type"] == "TimeoutError"
    assert fields["tool_errors"] == 1
    assert fields["model_ms"] == 120


def test_a_trace_never_carries_the_user_id_in_the_clear() -> None:
    from app.observability import user_ref

    reference = user_ref("brian")
    assert reference != "brian"
    assert len(reference) == 10


async def test_tool_execution_still_runs_through_the_policy_engine(db_session) -> None:
    """The loop changes must not have bypassed the executor."""
    from app.tools.executor import execute_tool

    ctx = ToolContext(session=db_session, user_id="brian")
    result = await execute_tool("list_units", {}, trust_context=TrustContext(), ctx=ctx)
    assert result.decision == "ALLOW"
