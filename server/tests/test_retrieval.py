"""M8 — hybrid (lexical + vector) retrieval fused with RRF."""

from __future__ import annotations

from typing import Any

import pytest
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Memory, Note
from app.retrieval.service import _cosine, _rrf, hybrid_search, recall_context


class _KeywordEmbedder:
    """Deterministic embeddings: a dimension per keyword, plus a constant dim."""

    model_version = "test"

    async def embed(self, text: str) -> list[float]:
        t = text.lower()
        return [1.0 if "bank" in t else 0.0, 1.0 if "recipe" in t else 0.0, 1.0]


def test_cosine() -> None:
    assert _cosine([1.0, 0.0], [1.0, 0.0]) == pytest.approx(1.0)
    assert _cosine([1.0, 0.0], [0.0, 1.0]) == pytest.approx(0.0)
    assert _cosine([], [1.0]) == 0.0


def test_rrf_fuses_rankings() -> None:
    # "a" is 1st in one ranking and 2nd in the other → highest fused score.
    scores = _rrf([["a", "b", "c"], ["b", "a"]])
    ordered = sorted(scores, key=lambda i: scores[i], reverse=True)
    assert ordered[0] == "a"
    assert set(ordered) == {"a", "b", "c"}


async def _note(
    session: AsyncSession, title: str, body: str, embedding: list[float], user_id: str = "brian"
) -> Note:
    note = Note(
        user_id=user_id, title=title, body=body, embedding=embedding, embedding_model="test"
    )
    session.add(note)
    await session.flush()
    return note


@pytest.mark.asyncio
async def test_hybrid_search_ranks_relevant_first(db_session: AsyncSession) -> None:
    await _note(db_session, "Bank", "My bank pin is 4321", [1.0, 0.0, 1.0])
    await _note(db_session, "Food", "Recipe for ugali", [0.0, 1.0, 1.0])

    results = await hybrid_search(
        db_session, "brian", "what is my bank pin", embedder=_KeywordEmbedder(), limit=5
    )
    assert results
    assert "bank pin" in results[0].text.lower()  # relevant note wins both rankings


@pytest.mark.asyncio
async def test_hybrid_search_is_owner_scoped(db_session: AsyncSession) -> None:
    await _note(db_session, "Bank", "bank pin 4321", [1.0, 0.0, 1.0], user_id="mallory")
    results = await hybrid_search(
        db_session, "brian", "bank pin", embedder=_KeywordEmbedder(), limit=5
    )
    assert results == []  # Brian never retrieves Mallory's notes


@pytest.mark.asyncio
async def test_recall_context_includes_memories(db_session: AsyncSession) -> None:
    db_session.add(
        Memory(
            user_id="brian",
            content="Brian's supervisor is Dr. Otieno.",
            embedding=[1.0, 0.0, 1.0],
            embedding_model="test",
        )
    )
    await db_session.flush()
    text = await recall_context(
        db_session, "brian", "who is my supervisor", embedder=_KeywordEmbedder()
    )
    assert "Dr. Otieno" in text
    assert text.startswith("Possibly relevant")


@pytest.mark.asyncio
async def test_recall_context_empty_when_nothing_saved(db_session: AsyncSession) -> None:
    assert await recall_context(db_session, "brian", "anything", embedder=_KeywordEmbedder()) == ""


def test_search_requires_auth(client: Any) -> None:
    assert client.get("/search?q=hi").status_code == 401
