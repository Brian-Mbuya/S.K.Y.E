"""Async fact extraction (Mem0-style).

After a turn, ask the model for ADD / UPDATE / DELETE / NOOP ops over the user's
durable memories and apply them. History is invalidated (``valid_to``), never
destroyed. A malformed model response is rejected and logged, never applied.
Runs in the background — it must never block the user's reply.
"""

from __future__ import annotations

import json
import logging
from datetime import UTC, datetime
from pathlib import Path
from typing import Literal

from pydantic import BaseModel, ValidationError
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.provider import BrainProvider
from app.memory.embeddings import Embedder, safe_embed
from app.models import Memory

logger = logging.getLogger(__name__)

_PROMPT = (Path(__file__).parent.parent / "prompts" / "extraction.md").read_text(encoding="utf-8")
_RECENT_LIMIT = 10


class MemoryOp(BaseModel):
    op: Literal["ADD", "UPDATE", "DELETE", "NOOP"]
    id: str | None = None
    content: str | None = None
    importance: int | None = None
    reason: str | None = None


class ExtractionResult(BaseModel):
    ops: list[MemoryOp]


def parse_extraction(text: str) -> ExtractionResult | None:
    """Parse the model's JSON, tolerating code fences and surrounding prose."""
    start, end = text.find("{"), text.rfind("}")
    if start == -1 or end == -1 or end < start:
        return None
    try:
        return ExtractionResult.model_validate_json(text[start : end + 1])
    except (ValidationError, json.JSONDecodeError):
        return None


def _clamp_importance(value: int | None, default: int) -> int:
    if value is None:
        return default
    return max(1, min(10, value))


async def _recent_memories(session: AsyncSession, user_id: str) -> list[Memory]:
    stmt = (
        select(Memory)
        .where(Memory.user_id == user_id, Memory.valid_to.is_(None))
        .order_by(Memory.last_accessed_at.desc())
        .limit(_RECENT_LIMIT)
    )
    return list((await session.execute(stmt)).scalars().all())


def _build_prompt(user_message: str, assistant_reply: str, recent: list[Memory]) -> str:
    existing = "\n".join(f"- (id={m.id}) {m.content}" for m in recent) or "(none)"
    return (
        _PROMPT.replace("{{EXISTING}}", existing)
        .replace("{{USER}}", user_message)
        .replace("{{ASSISTANT}}", assistant_reply)
    )


async def _apply(op: MemoryOp, *, session: AsyncSession, user_id: str, embedder: Embedder) -> bool:
    now = datetime.now(UTC)
    if op.op == "ADD" and op.content:
        session.add(
            Memory(
                user_id=user_id,
                content=op.content,
                importance=_clamp_importance(op.importance, 5),
                embedding=await safe_embed(embedder, op.content),
                embedding_model=embedder.model_version,
            )
        )
        return True
    if op.op == "DELETE" and op.id:
        old = await session.get(Memory, op.id)
        if old is not None and old.user_id == user_id and old.valid_to is None:
            old.valid_to = now
            return True
    if op.op == "UPDATE" and op.id and op.content:
        old = await session.get(Memory, op.id)
        if old is not None and old.user_id == user_id and old.valid_to is None:
            old.valid_to = now
            session.add(
                Memory(
                    user_id=user_id,
                    content=op.content,
                    importance=_clamp_importance(op.importance, old.importance),
                    embedding=await safe_embed(embedder, op.content),
                    embedding_model=embedder.model_version,
                    source_message_id=old.source_message_id,
                )
            )
            return True
    return False


async def extract_memories(
    user_message: str,
    assistant_reply: str,
    *,
    session: AsyncSession,
    user_id: str,
    brain: BrainProvider,
    embedder: Embedder,
) -> int:
    """Run one extraction pass and apply the ops. Returns how many were applied."""
    recent = await _recent_memories(session, user_id)
    prompt = _build_prompt(user_message, assistant_reply, recent)
    response = await brain.reason([{"role": "user", "content": prompt}], role="extraction")

    result = parse_extraction(response.text or "")
    if result is None:
        logger.warning("extraction: rejected malformed model output")
        return 0

    applied = 0
    for op in result.ops:
        if await _apply(op, session=session, user_id=user_id, embedder=embedder):
            applied += 1
    await session.commit()
    return applied
