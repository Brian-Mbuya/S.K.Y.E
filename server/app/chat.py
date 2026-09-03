"""POST /chat — the conversation endpoint, now with tool calling.

The brain proposes tool calls; the executor (not the brain) decides whether each
one runs, parks it for confirmation, or is denied, and audits every decision.
Conversation history is still held in process memory (TEMPORARY — moves to
Postgres in M3).
"""

import json
import logging
from pathlib import Path
from typing import Any
from uuid import uuid4

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel
from sqlalchemy.ext.asyncio import AsyncSession

import app.tools.builtin  # noqa: F401  -- registers the built-in tools on import
from app.auth.jwt import get_current_user_id
from app.brain.provider import BrainProvider, BrainResponse
from app.brain.router import RoutingContext, pick_model
from app.config import Settings, get_settings
from app.db import get_session
from app.permissions.policy import TrustContext
from app.tools.executor import ToolResult, execute_tool
from app.tools.registry import ToolContext, openai_tool_specs

logger = logging.getLogger(__name__)

router = APIRouter()

_SYSTEM_PROMPT = (Path(__file__).parent / "prompts" / "system.md").read_text(encoding="utf-8")
_MAX_TOOL_ROUNDS = 3

# TEMPORARY in-process conversation store (M1/M2 only). Cleared on restart.
_HISTORY: dict[str, list[dict[str, Any]]] = {}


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

    # Rounds exhausted: one final pass without tools to force a text answer.
    final = await brain.reason(messages, model_hint=model)
    return final.text or "", (final.model or used_model)


@router.post("/chat")
async def chat(
    request: ChatRequest,
    user_id: str = Depends(get_current_user_id),
    settings: Settings = Depends(get_settings),
    session: AsyncSession = Depends(get_session),
) -> ChatResponse:
    conversation_id = request.conversation_id or uuid4().hex
    history = _HISTORY.setdefault(conversation_id, [])

    messages: list[dict[str, Any]] = [
        {"role": "system", "content": _SYSTEM_PROMPT},
        *history,
        {"role": "user", "content": request.message},
    ]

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
    ctx = ToolContext(session=session, user_id=user_id)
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

    await session.commit()

    history.append({"role": "user", "content": request.message})
    history.append({"role": "assistant", "content": reply})

    return ChatResponse(reply=reply, conversation_id=conversation_id, model=used_model)
