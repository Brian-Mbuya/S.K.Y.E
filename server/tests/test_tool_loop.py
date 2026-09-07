"""The /chat tool-calling loop, driven with a fake brain (no LLM, no network)."""

from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.provider import BrainResponse, ToolCall
from app.chat import run_conversation
from app.models import Note, ToolExecution
from app.permissions.policy import TrustContext
from app.tools.registry import ToolContext, openai_tool_specs

_MODEL = "gemini/gemini-3.8-flash"


class _FakeBrain:
    """Returns pre-scripted BrainResponses in order."""

    def __init__(self, responses: list[BrainResponse]) -> None:
        self._responses = list(responses)

    async def reason(
        self,
        messages: list[dict[str, Any]],
        *,
        tools: list[dict[str, Any]] | None = None,
        response_model: Any = None,
        role: str = "default",
    ) -> BrainResponse:
        return self._responses.pop(0)


def _tool_turn(call_id: str, name: str, arguments: str) -> BrainResponse:
    return BrainResponse(
        text=None,
        tool_calls=[ToolCall(id=call_id, name=name, arguments=arguments)],
        model=_MODEL,
    )


def _text_turn(text: str) -> BrainResponse:
    return BrainResponse(text=text, tool_calls=[], model=_MODEL)


async def _run(brain: _FakeBrain, session: AsyncSession, message: str, **kwargs: Any) -> str:
    ctx = ToolContext(session=session, user_id="brian")
    reply, _, _changed = await run_conversation(
        [{"role": "user", "content": message}],
        brain=brain,  # type: ignore[arg-type]
        ctx=ctx,
        trust_context=TrustContext(),
        tools=openai_tool_specs(),
        restricted_allowlist=frozenset(),
        role="default",
        **kwargs,
    )
    return reply


async def test_loop_runs_a_read_tool_then_answers(db_session: AsyncSession) -> None:
    brain = _FakeBrain([_tool_turn("c1", "get_current_time", "{}"), _text_turn("Here you go.")])
    reply = await _run(brain, db_session, "what time is it?")

    assert reply == "Here you go."
    audits = (await db_session.execute(select(ToolExecution))).scalars().all()
    assert any(a.tool == "get_current_time" and a.decision == "ALLOW" for a in audits)


async def test_loop_write_tool_persists_a_note(db_session: AsyncSession) -> None:
    brain = _FakeBrain(
        [
            _tool_turn("c2", "create_note", '{"title": "Groceries", "body": "milk, eggs"}'),
            _text_turn("Saved."),
        ]
    )
    reply = await _run(brain, db_session, "note: groceries")

    assert reply == "Saved."
    notes = (await db_session.execute(select(Note))).scalars().all()
    assert len(notes) == 1
    assert notes[0].title == "Groceries"


async def test_loop_blocks_success_claim_when_no_tool_ran(db_session: AsyncSession) -> None:
    brain = _FakeBrain([_text_turn("I deleted that.")])
    reply = await _run(brain, db_session, "Delete that note")

    assert reply == "I couldn't verify that action, so it has not been marked as done."


async def test_loop_does_not_block_saved_as_a_read_only_adjective(
    db_session: AsyncSession,
) -> None:
    brain = _FakeBrain([_text_turn("Your saved notes are ready to search.")])
    reply = await _run(brain, db_session, "Can I search my saved notes?")

    assert reply == "Your saved notes are ready to search."


async def test_loop_reports_tool_failure_instead_of_claiming_success(
    db_session: AsyncSession,
) -> None:
    brain = _FakeBrain(
        [
            _tool_turn("c3", "complete_task", '{"task_id": "missing"}'),
            _text_turn("Completed."),
        ]
    )
    reply = await _run(brain, db_session, "Complete that task")

    assert reply == "I couldn't complete that action: Task not found."


async def test_loop_allows_claim_matching_successful_action(db_session: AsyncSession) -> None:
    brain = _FakeBrain(
        [
            _tool_turn("c4", "create_note", '{"title": "T", "body": "B"}'),
            _text_turn("Saved."),
        ]
    )
    reply = await _run(brain, db_session, "Save this note")

    assert reply == "Saved."


async def test_loop_blocks_claim_for_a_different_successful_action(
    db_session: AsyncSession,
) -> None:
    brain = _FakeBrain(
        [
            _tool_turn("c5", "create_note", '{"title": "T", "body": "B"}'),
            _text_turn("I deleted that."),
        ]
    )
    reply = await _run(brain, db_session, "Save this note")

    assert reply == "I couldn't verify that action, so it has not been marked as done."


async def test_loop_caps_at_max_rounds(db_session: AsyncSession) -> None:
    keep_calling = _tool_turn("c", "get_current_time", "{}")
    brain = _FakeBrain([keep_calling, keep_calling, keep_calling, _text_turn("final")])
    reply = await _run(brain, db_session, "loop forever", max_rounds=3)
    assert reply == "final"
