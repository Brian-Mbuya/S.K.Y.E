"""Conversation memory: what we said, and what we are currently doing.

Four kinds of memory cooperate but stay separate, because they have different
lifetimes and fail differently:

* **academic** — units, timetable, deadlines. Facts about the semester.
* **conversation** — the transcript, plus a rolling summary of the old part.
* **working** — the task in progress. Stored *structurally*, not as prose.
* **retrieval** — document chunks, fetched per question.

The working-memory distinction is the important one. "Completed a160–a165,
next a166–a168, Study corpus only" is state. Handing that to a model to
paraphrase into a summary is how it gets lost — the model drops the detail it
judges least interesting, which is exactly the detail "continue" depends on.
So it lives in columns, and the summary handles only the discursive part.

Context is rebuilt every turn from: instructions, summary, working memory,
recent raw messages, and the question. Never the whole transcript.
"""

from __future__ import annotations

import logging
from dataclasses import dataclass, field
from datetime import UTC, datetime
from typing import Any

from pydantic import BaseModel, Field
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.provider import BrainProvider
from app.models import (
    Conversation,
    ConversationSummary,
    ConversationWorkingMemory,
    Message,
)

logger = logging.getLogger(__name__)

# Raw messages kept verbatim. Everything older is represented by the summary.
RECENT_MESSAGES = 12
# Rough token budget for the reconstructed context, excluding the system prompt
# and tool schemas. Characters / 4 is a crude but stable approximation, and
# being crude here is fine: the budget exists to stop unbounded growth, not to
# pack the window precisely.
CONTEXT_TOKEN_BUDGET = 6000
_CHARS_PER_TOKEN = 4
# Summarise once the un-summarised tail passes this many messages.
SUMMARY_TRIGGER = 16


def _tokens(text: str) -> int:
    return max(1, len(text) // _CHARS_PER_TOKEN)


@dataclass
class WorkingState:
    """The structured half of memory, as the model should see it."""

    objective: str | None = None
    workflow: str | None = None
    current_step: str | None = None
    last_completed_step: str | None = None
    next_expected_step: str | None = None
    entities: dict[str, Any] = field(default_factory=dict)
    constraints: list[str] = field(default_factory=list)
    documents: list[str] = field(default_factory=list)

    def is_empty(self) -> bool:
        return not any(
            [
                self.objective,
                self.workflow,
                self.current_step,
                self.last_completed_step,
                self.next_expected_step,
                self.entities,
                self.constraints,
                self.documents,
            ]
        )

    def render(self) -> str:
        """A compact, unambiguous block. Verbatim, never paraphrased."""
        if self.is_empty():
            return ""
        lines = ["CURRENT TASK (persisted; survives restarts):"]
        if self.objective:
            lines.append(f"- objective: {self.objective}")
        if self.workflow:
            lines.append(f"- workflow: {self.workflow}")
        if self.current_step:
            lines.append(f"- current step: {self.current_step}")
        if self.last_completed_step:
            lines.append(f"- last completed: {self.last_completed_step}")
        if self.next_expected_step:
            lines.append(f"- next: {self.next_expected_step}")
        for key, value in self.entities.items():
            lines.append(f"- {key}: {value}")
        if self.constraints:
            lines.append("- rules that still apply: " + "; ".join(self.constraints))
        if self.documents:
            lines.append("- documents in play: " + ", ".join(self.documents))
        lines.append(
            'If the user says "continue" or similar, this is what they mean. '
            "Act on it directly; do not ask them to repeat it."
        )
        return "\n".join(lines)


# --- reading ---------------------------------------------------------------


async def get_working_state(session: AsyncSession, conversation_id: str) -> WorkingState:
    row = (
        await session.scalars(
            select(ConversationWorkingMemory).where(
                ConversationWorkingMemory.conversation_id == conversation_id
            )
        )
    ).one_or_none()
    if row is None:
        return WorkingState()
    return WorkingState(
        objective=row.current_objective,
        workflow=row.active_workflow,
        current_step=row.current_step,
        last_completed_step=row.last_completed_step,
        next_expected_step=row.next_expected_step,
        entities=dict(row.entities or {}),
        constraints=list(row.constraints or []),
        documents=list(row.referenced_documents or []),
    )


async def get_summary(session: AsyncSession, conversation_id: str) -> ConversationSummary | None:
    return (
        await session.scalars(
            select(ConversationSummary).where(
                ConversationSummary.conversation_id == conversation_id
            )
        )
    ).one_or_none()


async def recent_messages(
    session: AsyncSession, conversation_id: str, *, limit: int = RECENT_MESSAGES
) -> list[Message]:
    rows = list(
        (
            await session.scalars(
                select(Message)
                .where(Message.conversation_id == conversation_id, Message.status != "failed")
                .order_by(Message.created_at.desc(), Message.id.desc())
                .limit(limit)
            )
        ).all()
    )
    rows.reverse()
    return rows


async def build_context(
    session: AsyncSession, conversation_id: str, *, budget: int = CONTEXT_TOKEN_BUDGET
) -> tuple[str, list[dict[str, Any]]]:
    """Reconstruct a turn's context from storage.

    Returns (memory_block, recent_messages). The memory block goes into the
    system prompt; the messages are the raw tail. Older content is represented
    by the summary, so the transcript never grows without bound.
    """
    summary = await get_summary(session, conversation_id)
    working = await get_working_state(session, conversation_id)

    blocks: list[str] = []
    if summary is not None and summary.summary.strip():
        blocks.append("EARLIER IN THIS CONVERSATION:\n" + summary.summary.strip())
    rendered = working.render()
    if rendered:
        blocks.append(rendered)
    memory_block = "\n\n".join(blocks)

    messages = await recent_messages(session, conversation_id)
    # Trim oldest-first until the raw tail fits what is left of the budget. The
    # memory block is never trimmed: it is the part that must survive.
    remaining = max(budget - _tokens(memory_block), budget // 3)
    kept: list[Message] = []
    used = 0
    for message in reversed(messages):
        cost = _tokens(message.content)
        if used + cost > remaining and kept:
            break
        kept.append(message)
        used += cost
    kept.reverse()

    return memory_block, [{"role": m.role, "content": m.content} for m in kept]


# --- writing ---------------------------------------------------------------


class _ExtractedState(BaseModel):
    """What the model believes the conversation is now working on."""

    objective: str = Field(default="", description="The multi-turn goal, if there is one.")
    workflow: str = Field(default="", description="Short name for the process underway.")
    current_step: str = Field(default="")
    last_completed_step: str = Field(default="")
    next_expected_step: str = Field(default="")
    entities: dict[str, str] = Field(
        default_factory=dict,
        description="Identifiers in play: case ids, ranges, unit codes, file names.",
    )
    constraints: list[str] = Field(
        default_factory=list, description="Rules the user set that still apply."
    )
    has_task: bool = Field(default=False, description="False for small talk or a one-off question.")


_STATE_PROMPT = """You maintain the working memory of an assistant.

From the exchange below, record what the user and assistant are *currently
working on* so a later session can resume it after a restart.

Rules:
- Copy identifiers EXACTLY (case ids, ranges like a166-a168, file names, unit
  codes). These are the whole point; a paraphrase is useless.
- Carry forward rules the user set earlier that still apply.
- If this is small talk, a greeting, or a one-off question with no ongoing
  task, set has_task false and leave everything else empty.
- Never invent a task that was not discussed.
"""


async def update_working_state(
    session: AsyncSession,
    conversation_id: str,
    user_id: str,
    *,
    user_message: str,
    assistant_reply: str,
    brain: BrainProvider,
) -> WorkingState:
    """Refresh working memory after a turn.

    The existing state is passed in and the model is asked to *update* it, not
    rewrite it, so a turn that says nothing about the task cannot erase it.
    """
    existing = await get_working_state(session, conversation_id)

    messages: list[dict[str, Any]] = [
        {"role": "system", "content": _STATE_PROMPT},
        {
            "role": "user",
            "content": (
                f"Working memory so far:\n{existing.render() or '(nothing recorded yet)'}\n\n"
                f"User said:\n{user_message[:4000]}\n\n"
                f"Assistant replied:\n{assistant_reply[:4000]}"
            ),
        },
    ]
    try:
        extracted = await brain.reason(messages, response_model=_ExtractedState, role="cheap")
    except Exception as exc:
        logger.warning("working memory update failed for %s: %s", conversation_id, exc)
        return existing

    if not extracted.has_task and existing.is_empty():
        return existing

    # Merge rather than replace. A turn that does not mention the objective
    # must not clear it — that is exactly how "continue" stops working.
    merged = WorkingState(
        objective=extracted.objective.strip() or existing.objective,
        workflow=extracted.workflow.strip() or existing.workflow,
        current_step=extracted.current_step.strip() or existing.current_step,
        last_completed_step=(extracted.last_completed_step.strip() or existing.last_completed_step),
        next_expected_step=extracted.next_expected_step.strip() or existing.next_expected_step,
        entities={**existing.entities, **extracted.entities},
        constraints=list(dict.fromkeys([*existing.constraints, *extracted.constraints])),
        documents=existing.documents,
    )
    await save_working_state(session, conversation_id, user_id, merged)
    return merged


async def save_working_state(
    session: AsyncSession, conversation_id: str, user_id: str, state: WorkingState
) -> None:
    row = (
        await session.scalars(
            select(ConversationWorkingMemory).where(
                ConversationWorkingMemory.conversation_id == conversation_id
            )
        )
    ).one_or_none()
    if row is None:
        row = ConversationWorkingMemory(conversation_id=conversation_id, user_id=user_id)
        session.add(row)
    row.current_objective = state.objective
    row.active_workflow = state.workflow
    row.current_step = state.current_step
    row.last_completed_step = state.last_completed_step
    row.next_expected_step = state.next_expected_step
    row.entities = state.entities
    row.constraints = state.constraints
    row.referenced_documents = state.documents
    row.updated_at = datetime.now(UTC)
    await session.flush()


_SUMMARY_PROMPT = """Summarise this conversation so far for an assistant that
will continue it after a restart.

Keep: decisions made, unresolved questions, specific identifiers, the user's
stated preferences and constraints, and anything they asked for that has not
been delivered yet.

Drop: pleasantries, restatements, and anything already superseded.

Write it as compact notes, not prose. Be specific: "approved cases a160-a165"
is useful, "discussed some cases" is not."""


async def maybe_summarise(
    session: AsyncSession, conversation_id: str, user_id: str, *, brain: BrainProvider
) -> None:
    """Fold older messages into the summary once the tail gets long.

    Only the part not already summarised is re-read, so this stays cheap as a
    conversation grows.
    """
    total = (
        await session.scalar(
            select(func.count())
            .select_from(Message)
            .where(Message.conversation_id == conversation_id)
        )
    ) or 0
    if total < SUMMARY_TRIGGER:
        return

    summary = await get_summary(session, conversation_id)
    if summary is not None and total - summary.message_count < SUMMARY_TRIGGER // 2:
        return

    # Everything except the recent raw window is fair game to summarise.
    rows = list(
        (
            await session.scalars(
                select(Message)
                .where(Message.conversation_id == conversation_id)
                .order_by(Message.created_at, Message.id)
            )
        ).all()
    )
    older = rows[:-RECENT_MESSAGES] if len(rows) > RECENT_MESSAGES else []
    if not older:
        return

    transcript = "\n".join(f"{m.role}: {m.content[:1500]}" for m in older)
    previous = summary.summary if summary else ""
    messages: list[dict[str, Any]] = [
        {"role": "system", "content": _SUMMARY_PROMPT},
        {
            "role": "user",
            "content": (
                f"Notes so far:\n{previous or '(none)'}\n\n"
                f"Conversation to fold in:\n{transcript[:20000]}"
            ),
        },
    ]
    try:
        result = await brain.reason(messages, role="cheap")
        text = (result.text or "").strip()
    except Exception as exc:
        logger.warning("summarisation failed for %s: %s", conversation_id, exc)
        return
    if not text:
        return

    if summary is None:
        summary = ConversationSummary(conversation_id=conversation_id, user_id=user_id)
        session.add(summary)
    summary.summary = text
    summary.covered_through_message_id = older[-1].id
    summary.message_count = len(older)
    summary.updated_at = datetime.now(UTC)
    await session.flush()


async def touch_conversation(
    session: AsyncSession, conversation: Conversation, *, first_message: str | None = None
) -> None:
    """Keep the conversation list ordered, and give a new chat a name."""
    conversation.updated_at = datetime.now(UTC)
    if not conversation.title and first_message:
        title = " ".join(first_message.split())[:60]
        conversation.title = title or None
    await session.flush()
