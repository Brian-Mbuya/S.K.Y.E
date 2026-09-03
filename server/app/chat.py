"""POST /chat — the M1 conversation endpoint.

Conversation history is held in process memory and is TEMPORARY: it is lost on
restart and moves to Postgres in M3. No tools and no persistence yet.
"""

import logging
from pathlib import Path
from typing import Any
from uuid import uuid4

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel

from app.auth.jwt import get_current_user_id
from app.brain.provider import BrainProvider
from app.brain.router import RoutingContext, pick_model
from app.config import Settings, get_settings

logger = logging.getLogger(__name__)

router = APIRouter()

_SYSTEM_PROMPT = (Path(__file__).parent / "prompts" / "system.md").read_text(encoding="utf-8")

# TEMPORARY in-process conversation store (M1 only). Cleared on restart.
_HISTORY: dict[str, list[dict[str, Any]]] = {}


class ChatRequest(BaseModel):
    message: str
    conversation_id: str | None = None
    think_hard: bool = False


class ChatResponse(BaseModel):
    reply: str
    conversation_id: str
    model: str


@router.post("/chat")
async def chat(
    request: ChatRequest,
    user_id: str = Depends(get_current_user_id),
    settings: Settings = Depends(get_settings),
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
    try:
        result = await brain.reason(messages, model_hint=model)
    except Exception as exc:  # provider/LLM failures shouldn't surface as a raw 500
        logger.warning("chat: brain call failed: %s", exc)
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="The language model call failed — check the server logs and GEMINI_API_KEY.",
        ) from exc
    reply = result.text or ""

    history.append({"role": "user", "content": request.message})
    history.append({"role": "assistant", "content": reply})

    return ChatResponse(reply=reply, conversation_id=conversation_id, model=result.model)
