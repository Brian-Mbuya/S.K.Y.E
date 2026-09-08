"""Hybrid retrieval over the user's notes and durable memories.

Two rankings are fused with Reciprocal Rank Fusion (RRF): a lexical ranking
(token overlap with the query) and a vector ranking (cosine similarity of query
and item embeddings). RRF needs no score calibration between the two — it fuses
by rank — which is exactly why it's robust for a small hand-rolled index.

Similarity is computed in Python so the same code path works on both Postgres
(pgvector) and the SQLite test database; for a single user's note/memory volume
that is entirely adequate. A pgvector ANN index is a future optimisation.
"""

from __future__ import annotations

import math
import re
from collections import defaultdict
from dataclasses import dataclass

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.memory.embeddings import Embedder, safe_embed
from app.models import Memory, Note
from app.retrieval.schemas import SearchResult

_WORD = re.compile(r"[a-z0-9]+")
_RRF_K = 60


@dataclass
class _Item:
    id: str
    kind: str
    text: str
    embedding: list[float] | None


def _tokens(text: str) -> set[str]:
    return set(_WORD.findall(text.lower()))


def _cosine(a: list[float], b: list[float]) -> float:
    if not a or not b or len(a) != len(b):
        return 0.0
    dot = sum(x * y for x, y in zip(a, b, strict=True))
    na = math.sqrt(sum(x * x for x in a))
    nb = math.sqrt(sum(y * y for y in b))
    if na == 0.0 or nb == 0.0:
        return 0.0
    return dot / (na * nb)


def _rrf(rankings: list[list[str]], *, k: int = _RRF_K) -> dict[str, float]:
    scores: dict[str, float] = defaultdict(float)
    for ranking in rankings:
        for rank, item_id in enumerate(ranking):
            scores[item_id] += 1.0 / (k + rank + 1)
    return scores


async def _candidates(session: AsyncSession, user_id: str) -> list[_Item]:
    notes = (await session.execute(select(Note).where(Note.user_id == user_id))).scalars().all()
    # Only durable facts are recalled. A memory marked "task" describes what one
    # conversation was doing; surfacing it in a later one is how a finished job
    # follows the user around forever.
    memories = (
        (
            await session.execute(
                select(Memory).where(
                    Memory.user_id == user_id,
                    Memory.valid_to.is_(None),
                    Memory.kind == "fact",
                )
            )
        )
        .scalars()
        .all()
    )
    items = [
        _Item(id=n.id, kind="note", text=f"{n.title}\n{n.body}", embedding=n.embedding)
        for n in notes
    ]
    items += [
        _Item(id=m.id, kind="memory", text=m.content, embedding=m.embedding) for m in memories
    ]
    return items


async def hybrid_search(
    session: AsyncSession,
    user_id: str,
    query: str,
    *,
    embedder: Embedder,
    limit: int = 5,
) -> list[SearchResult]:
    items = await _candidates(session, user_id)
    if not items or not query.strip():
        return []

    query_tokens = _tokens(query)
    lexical = sorted(
        items,
        key=lambda it: len(query_tokens & _tokens(it.text)),
        reverse=True,
    )
    lexical_ranking = [it.id for it in lexical if query_tokens & _tokens(it.text)]

    query_vec = await safe_embed(embedder, query)
    vector_ranking: list[str] = []
    if query_vec is not None:
        with_vec = [it for it in items if it.embedding]
        with_vec.sort(key=lambda it: _cosine(query_vec, it.embedding or []), reverse=True)
        vector_ranking = [it.id for it in with_vec]

    fused = _rrf([lexical_ranking, vector_ranking])
    by_id = {it.id: it for it in items}
    ranked_ids = sorted(fused, key=lambda i: fused[i], reverse=True)[:limit]
    return [
        SearchResult(id=i, kind=by_id[i].kind, text=by_id[i].text, score=round(fused[i], 6))
        for i in ranked_ids
    ]


async def recall_context(
    session: AsyncSession, user_id: str, query: str, *, embedder: Embedder, limit: int = 5
) -> str:
    """A prompt block of the user's most relevant saved notes/memories, or ''.

    This is the automatic long-term recall injected into each chat turn (M8).
    """
    results = await hybrid_search(session, user_id, query, embedder=embedder, limit=limit)
    if not results:
        return ""
    lines = "\n".join(f"- ({r.kind}) {r.text.strip()[:300]}" for r in results)
    return "Possibly relevant saved notes and memories (use if helpful, ignore if not):\n" + lines
