"""POST /chat — conversation endpoint with tool calling and durable history.

The brain proposes tool calls; the executor (not the brain) decides whether each
runs, parks it for confirmation, or is denied, and audits every decision.
Conversations and messages are persisted to Postgres, and after each turn a
background job extracts durable memories (never blocking the reply).
"""

import json
import logging
from pathlib import Path
from typing import Any
from uuid import uuid4

from fastapi import APIRouter, BackgroundTasks, Depends, HTTPException, status
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

import app.tools.builtin  # noqa: F401  -- registers the built-in tools on import
from app.auth.jwt import get_current_user_id
from app.brain.provider import BrainProvider, BrainResponse
from app.brain.router import RoutingContext, pick_model
from app.config import Settings, get_settings
from app.db import SessionLocal, get_session
from app.memory.embeddings import get_embedder
from app.memory.extraction import extract_memories
from app.models import Conversation, Message
from app.notifications.fcm import get_fcm_sender
from app.permissions.policy import TrustContext
from app.tools.executor import ToolResult, execute_tool
from app.tools.registry import ToolContext, openai_tool_specs

logger = logging.getLogger(__name__)

router = APIRouter()

_SYSTEM_PROMPT = (Path(__file__).parent / "prompts" / "system.md").read_text(encoding="utf-8")
_MAX_TOOL_ROUNDS = 3
_HISTORY_LIMIT = 20


class ChatRequest(BaseModel):
    message: str
    conversation_id: str | None = None
    think_hard: bool = False


class ChatResponse(BaseModel):
    reply: str
    conversation_id: str
    model: str


def _assistant_message(result: BrainResponse) -> dict[str, Any]:
    message: dict[str, Any] = {"role": "assistant", "content": result.text or ""}
    if result.tool_calls:
        message["tool_calls"] = [
            {
                "id": tc.id,
                "type": "function",
                "function": {"name": tc.name, "arguments": tc.arguments},
            }
            for tc in result.tool_calls
        ]
    return message


def _parse_arguments(raw: str) -> dict[str, Any]:
    try:
        data = json.loads(raw or "{}")
    except json.JSONDecodeError:
        return {}
    return data if isinstance(data, dict) else {}


def _tool_message(tool_call_id: str, result: ToolResult) -> dict[str, Any]:
    payload = {"status": result.status, "content": result.content}
    return {
        "role": "tool",
        "tool_call_id": tool_call_id,
        "content": json.dumps(payload, default=str),
    }


async def _load_history(session: AsyncSession, conversation_id: str) -> list[dict[str, Any]]:
    stmt = (
        select(Message)
        .where(Message.conversation_id == conversation_id)
        .order_by(Message.created_at.desc(), Message.id.desc())
        .limit(_HISTORY_LIMIT)
    )
    rows = list((await session.execute(stmt)).scalars().all())
    rows.reverse()
    return [{"role": m.role, "content": m.content} for m in rows]


async def run_conversation(
    messages: list[dict[str, Any]],
    *,
    brain: BrainProvider,
    ctx: ToolContext,
    trust_context: TrustContext,
    tools: list[dict[str, Any]],
    restricted_allowlist: frozenset[str],
    model: str,
    max_rounds: int = _MAX_TOOL_ROUNDS,
) -> tuple[str, str]:
    """Drive the brain/tool loop. Returns (reply_text, model_used)."""
    used_model = model
    for _ in range(max_rounds):
        result = await brain.reason(messages, tools=tools or None, model_hint=model)
        used_model = result.model or used_model
        if not result.tool_calls:
            return result.text or "", used_model

        messages.append(_assistant_message(result))
        for call in result.tool_calls:
            outcome = await execute_tool(
                call.name,
                _parse_arguments(call.arguments),
                trust_context=trust_context,
                ctx=ctx,
                restricted_allowlist=restricted_allowlist,
            )
            messages.append(_tool_message(call.id, outcome))

    final = await brain.reason(messages, model_hint=model)
    return final.text or "", (final.model or used_model)


async def _run_extraction(user_message: str, reply: str, user_id: str, settings: Settings) -> None:
    """Background: extract durable memories from the turn. Own session, own errors."""
    try:
        brain = BrainProvider(
            default_model=settings.jarvis_default_model, api_key=settings.gemini_api_key
        )
        embedder = get_embedder(settings)
        async with SessionLocal() as session:
            await extract_memories(
                user_message,
                reply,
                session=session,
                user_id=user_id,
                brain=brain,
                embedder=embedder,
            )
    except Exception as exc:  # a background failure must never surface to the user
        logger.warning("extraction task failed: %s", exc)


@router.post("/chat")
async def chat(
    request: ChatRequest,
    background_tasks: BackgroundTasks,
    user_id: str = Depends(get_current_user_id),
    settings: Settings = Depends(get_settings),
    session: AsyncSession = Depends(get_session),
) -> ChatResponse:
    conversation_id = request.conversation_id or uuid4().hex

    if await session.get(Conversation, conversation_id) is None:
        session.add(Conversation(id=conversation_id, user_id=user_id))
        await session.flush()

    session.add(
        Message(
            conversation_id=conversation_id,
            role="user",
            content=request.message,
            trust_context="trusted",
        )
    )
    await session.flush()

    history = await _load_history(session, conversation_id)
    messages: list[dict[str, Any]] = [{"role": "system", "content": _SYSTEM_PROMPT}, *history]

    model = pick_model(
        RoutingContext(needs_escalation=request.think_hard),
        default_model=settings.jarvis_default_model,
        local_fallback_enabled=settings.jarvis_local_fallback,
    )

    if model.startswith("gemini/") and not settings.gemini_api_key:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="No GEMINI_API_KEY configured on the server. Set it in the environment.",
        )

    brain = BrainProvider(default_model=model, api_key=settings.gemini_api_key)
    ctx = ToolContext(
        session=session,
        user_id=user_id,
        embedder=get_embedder(settings),
        fcm=get_fcm_sender(settings),
    )
    # The user's own message is trusted; untrusted sources arrive in later milestones.
    trust_context = TrustContext(untrusted=False)
    allowlist = frozenset(
        name.strip() for name in settings.jarvis_restricted_tools.split(",") if name.strip()
    )

    try:
        reply, used_model = await run_conversation(
            messages,
            brain=brain,
            ctx=ctx,
            trust_context=trust_context,
            tools=openai_tool_specs(),
            restricted_allowlist=allowlist,
            model=model,
        )
    except Exception as exc:  # provider/LLM failures shouldn't surface as a raw 500
        logger.warning("chat: conversation failed: %s", exc)
        await session.rollback()
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="The language model call failed — check the server logs and GEMINI_API_KEY.",
        ) from exc

    session.add(
        Message(
            conversation_id=conversation_id,
            role="assistant",
            content=reply,
            trust_context="trusted",
        )
    )
    await session.commit()

    if settings.jarvis_memory_extraction and settings.gemini_api_key:
        background_tasks.add_task(_run_extraction, request.message, reply, user_id, settings)

    return ChatResponse(reply=reply, conversation_id=conversation_id, model=used_model)
