"""Async fact extraction (Mem0-style).

After a turn, ask the model for ADD / UPDATE / DELETE / NOOP ops over the user's
durable memories and apply them. History is invalidated (``valid_to``), never
destroyed. A malformed model response is rejected and logged, never applied.
Runs in the background — it must never block the user's reply.

Two things keep the store from rotting as it grows. The model used to be shown
only the ten most-recently-*accessed* memories, so once the store passed ten
rows the memory that needed updating could simply be invisible, and the only
move left was to ADD a near-copy beside it. It is now shown the memories most
*similar* to the turn instead.

And an ADD that restates a memory the user already has supersedes it rather
than piling up next to it. That check is deterministic: recall returns five
memories per turn, so a handful of copies of one fact is the whole budget spent
on nothing, and a model is not the right thing to guard against that.
"""

from __future__ import annotations

import json
import logging
import re
from datetime import UTC, datetime
from pathlib import Path
from typing import Literal

from pydantic import BaseModel, ValidationError
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.provider import BrainProvider
from app.memory.embeddings import Embedder, safe_embed
from app.models import Memory
from app.self_knowledge.provenance import EXTRACTED, carry_forward, record_source

logger = logging.getLogger(__name__)

_PROMPT = (Path(__file__).parent.parent / "prompts" / "extraction.md").read_text(encoding="utf-8")
# How many existing memories the model is shown when deciding what to change.
_CONTEXT_LIMIT = 10
# The pool the similarity search runs over. One user; this stays small for years.
_CANDIDATE_POOL = 300
# Cosine similarity above which two memories are considered the same fact.
# Deliberately high: merging two genuinely different facts loses information,
# while an occasional missed duplicate only costs a row.
_DUPLICATE_COSINE = 0.90
# Word overlap above which two memories are the same fact. This one catches
# restatements even when embeddings are unavailable (or are the hash stub).
_DUPLICATE_OVERLAP = 0.82


class MemoryOp(BaseModel):
    op: Literal["ADD", "UPDATE", "DELETE", "NOOP"]
    id: str | None = None
    content: str | None = None
    importance: int | None = None
    reason: str | None = None
    # "fact" outlives the conversation; "task" is what we happen to be doing
    # right now, which belongs to the conversation's working memory instead.
    kind: Literal["fact", "task"] = "fact"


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


_WORD = re.compile(r"[a-z0-9]+")
# Words too common to distinguish one fact from another.
_STOPWORDS = frozenset(
    "a an and are as at be by for from has have he her his in is it its of on or "
    "she that the their they this to was were will with you your".split()
)


def _significant_words(text: str) -> set[str]:
    return {word for word in _WORD.findall(text.lower()) if word not in _STOPWORDS}


def text_overlap(left: str, right: str) -> float:
    """How much of the smaller statement is contained in the larger one.

    Containment rather than Jaccard, because "Brian is verifying cases a160-a171"
    and "Brian is verifying cases a160-a171, having completed a160-a165" are the
    same fact with one elaborated — which is a merge, not two memories.
    """
    a, b = _significant_words(left), _significant_words(right)
    if not a or not b:
        return 0.0
    return len(a & b) / min(len(a), len(b))


def cosine(left: list[float] | None, right: list[float] | None) -> float:
    if not left or not right or len(left) != len(right):
        return 0.0
    dot: float = sum(x * y for x, y in zip(left, right, strict=True))
    norm_left: float = sum(x * x for x in left) ** 0.5
    norm_right: float = sum(y * y for y in right) ** 0.5
    if norm_left == 0.0 or norm_right == 0.0:
        return 0.0
    return dot / (norm_left * norm_right)


def is_duplicate(content: str, embedding: list[float] | None, other: Memory) -> bool:
    """Whether ``content`` restates a memory the user already has."""
    if text_overlap(content, other.content) >= _DUPLICATE_OVERLAP:
        return True
    return cosine(embedding, other.embedding) >= _DUPLICATE_COSINE


async def _live_memories(session: AsyncSession, user_id: str) -> list[Memory]:
    stmt = (
        select(Memory)
        .where(Memory.user_id == user_id, Memory.valid_to.is_(None))
        .order_by(Memory.last_accessed_at.desc())
        .limit(_CANDIDATE_POOL)
    )
    return list((await session.execute(stmt)).scalars().all())


async def _relevant_memories(
    session: AsyncSession, user_id: str, turn: str, embedder: Embedder
) -> list[Memory]:
    """The memories this turn is most likely to change.

    Ordering by recency alone hid the near-duplicates: the model could not
    UPDATE a memory it was never shown. Ranking by similarity to the turn puts
    the row that should be updated in front of it.
    """
    live = await _live_memories(session, user_id)
    if len(live) <= _CONTEXT_LIMIT:
        return live

    query = await safe_embed(embedder, turn)
    scored = sorted(
        live,
        key=lambda m: max(cosine(query, m.embedding), text_overlap(turn, m.content)),
        reverse=True,
    )
    return scored[:_CONTEXT_LIMIT]


def _build_prompt(user_message: str, assistant_reply: str, recent: list[Memory]) -> str:
    existing = "\n".join(f"- (id={m.id}) {m.content}" for m in recent) or "(none)"
    return (
        _PROMPT.replace("{{EXISTING}}", existing)
        .replace("{{USER}}", user_message)
        .replace("{{ASSISTANT}}", assistant_reply)
    )


async def _apply(
    op: MemoryOp,
    *,
    session: AsyncSession,
    user_id: str,
    embedder: Embedder,
    source_message_id: str | None = None,
) -> bool:
    now = datetime.now(UTC)
    if op.kind == "task":
        # Durable memory is not where the current task lives. Storing it here
        # means every later conversation opens by recalling a job that finished
        # hours ago — which is exactly what a new chat is meant to be free of.
        logger.info("extraction: declined task state as a durable memory")
        return False
    if op.op == "ADD" and op.content:
        embedding = await safe_embed(embedder, op.content)
        existing = next(
            (
                m
                for m in await _live_memories(session, user_id)
                if is_duplicate(op.content, embedding, m)
            ),
            None,
        )
        if existing is not None:
            # The same fact, said again. Keep the newer wording and the higher
            # importance, and retire the old row rather than accumulating a
            # near-copy that will crowd out everything else at recall time.
            logger.info("extraction: merging restated memory %s", existing.id)
            existing.valid_to = now
            replacement = Memory(
                user_id=user_id,
                content=op.content,
                importance=max(
                    _clamp_importance(op.importance, existing.importance), existing.importance
                ),
                embedding=embedding,
                embedding_model=embedder.model_version,
                source_message_id=existing.source_message_id,
            )
            session.add(replacement)
            await session.flush()
            # Restating a fact must not launder a sourced claim into an
            # unsourced one, so the old row's evidence comes along.
            await carry_forward(
                session, user_id=user_id, from_memory_id=existing.id, to_memory_id=replacement.id
            )
            await _link(session, user_id, replacement, source_message_id, op.content)
            return True
        fresh = Memory(
            user_id=user_id,
            content=op.content,
            importance=_clamp_importance(op.importance, 5),
            embedding=embedding,
            embedding_model=embedder.model_version,
            source_message_id=source_message_id,
        )
        session.add(fresh)
        await session.flush()
        await _link(session, user_id, fresh, source_message_id, op.content)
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
            revised = Memory(
                user_id=user_id,
                content=op.content,
                importance=_clamp_importance(op.importance, old.importance),
                embedding=await safe_embed(embedder, op.content),
                embedding_model=embedder.model_version,
                source_message_id=old.source_message_id,
            )
            session.add(revised)
            await session.flush()
            await carry_forward(
                session, user_id=user_id, from_memory_id=old.id, to_memory_id=revised.id
            )
            await _link(session, user_id, revised, source_message_id, op.content)
            return True
    return False


async def _link(
    session: AsyncSession,
    user_id: str,
    memory: Memory,
    source_message_id: str | None,
    excerpt: str | None,
) -> None:
    """Record that this memory came from a turn, as an inference rather than a quote.

    The relation is EXTRACTED, not STATED: a model decided this was worth
    keeping, and a claim inferred from a conversation should not later be
    defended as though the user said it outright.
    """
    if not source_message_id:
        return
    await record_source(
        session,
        user_id=user_id,
        memory_id=memory.id,
        source_type="message",
        source_id=source_message_id,
        relation=EXTRACTED,
        excerpt=excerpt,
    )


async def extract_memories(
    user_message: str,
    assistant_reply: str,
    *,
    session: AsyncSession,
    user_id: str,
    brain: BrainProvider,
    embedder: Embedder,
    source_message_id: str | None = None,
) -> int:
    """Run one extraction pass and apply the ops. Returns how many were applied."""
    turn = f"{user_message}\n{assistant_reply}"
    relevant = await _relevant_memories(session, user_id, turn, embedder)
    prompt = _build_prompt(user_message, assistant_reply, relevant)
    response = await brain.reason([{"role": "user", "content": prompt}], role="extraction")

    result = parse_extraction(response.text or "")
    if result is None:
        logger.warning("extraction: rejected malformed model output")
        return 0

    applied = 0
    for op in result.ops:
        if await _apply(
            op,
            session=session,
            user_id=user_id,
            embedder=embedder,
            source_message_id=source_message_id,
        ):
            applied += 1
    await session.commit()
    return applied
