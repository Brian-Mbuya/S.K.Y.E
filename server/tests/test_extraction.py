"""Fact-extraction tests: ops apply, history is preserved, malformed is rejected."""

import json
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.provider import BrainResponse
from app.memory.embeddings import HashEmbedder
from app.memory.extraction import extract_memories
from app.models import Memory


class _FakeBrain:
    def __init__(self, text: str) -> None:
        self._text = text

    async def reason(
        self,
        messages: list[dict[str, Any]],
        *,
        tools: list[dict[str, Any]] | None = None,
        response_model: Any = None,
        role: str = "default",
    ) -> BrainResponse:
        return BrainResponse(text=self._text, tool_calls=[], model="m")


class _BoomEmbedder:
    dim = 768
    model_version = "boom"

    async def embed(self, text: str) -> list[float]:
        raise RuntimeError("embedding backend down")


def _ops(*ops: dict[str, Any]) -> str:
    return json.dumps({"ops": list(ops)})


async def _active(session: AsyncSession, user_id: str = "brian") -> list[Memory]:
    stmt = select(Memory).where(Memory.user_id == user_id, Memory.valid_to.is_(None))
    return list((await session.execute(stmt)).scalars().all())


async def _all(session: AsyncSession) -> list[Memory]:
    return list((await session.execute(select(Memory))).scalars().all())


async def _extract(session: AsyncSession, brain: _FakeBrain, **kw: Any) -> int:
    return await extract_memories(
        "user said something",
        "assistant replied",
        session=session,
        user_id="brian",
        brain=brain,  # type: ignore[arg-type]
        embedder=kw.get("embedder", HashEmbedder()),
    )


async def test_add_creates_active_memory(db_session: AsyncSession) -> None:
    brain = _FakeBrain(
        _ops({"op": "ADD", "content": "Brian trains legs on Mondays", "importance": 7})
    )
    applied = await _extract(db_session, brain)
    assert applied == 1
    active = await _active(db_session)
    assert len(active) == 1
    assert active[0].content == "Brian trains legs on Mondays"
    assert active[0].importance == 7
    assert active[0].valid_to is None
    assert active[0].embedding is not None


async def test_update_preserves_history(db_session: AsyncSession) -> None:
    old = Memory(
        user_id="brian", content="Brian trains legs on Tuesdays", importance=5, embedding=None
    )
    db_session.add(old)
    await db_session.flush()

    brain = _FakeBrain(
        _ops(
            {
                "op": "UPDATE",
                "id": old.id,
                "content": "Brian trains legs on Mondays",
                "importance": 8,
            }
        )
    )
    applied = await _extract(db_session, brain)
    assert applied == 1

    active = await _active(db_session)
    assert len(active) == 1
    assert active[0].content == "Brian trains legs on Mondays"
    assert active[0].importance == 8

    everything = await _all(db_session)
    assert len(everything) == 2  # the old row is invalidated, not destroyed
    refreshed_old = await db_session.get(Memory, old.id)
    assert refreshed_old is not None
    assert refreshed_old.valid_to is not None


async def test_delete_is_soft(db_session: AsyncSession) -> None:
    memory = Memory(user_id="brian", content="Brian dislikes cardio", importance=4, embedding=None)
    db_session.add(memory)
    await db_session.flush()

    brain = _FakeBrain(_ops({"op": "DELETE", "id": memory.id, "reason": "changed"}))
    applied = await _extract(db_session, brain)
    assert applied == 1
    assert await _active(db_session) == []
    assert len(await _all(db_session)) == 1  # still there, just invalidated


async def test_noop_changes_nothing(db_session: AsyncSession) -> None:
    applied = await _extract(db_session, _FakeBrain(_ops({"op": "NOOP"})))
    assert applied == 0
    assert await _all(db_session) == []


async def test_malformed_output_is_rejected(db_session: AsyncSession) -> None:
    applied = await _extract(db_session, _FakeBrain("I'm not sure what to record here."))
    assert applied == 0
    assert await _all(db_session) == []


async def test_embedding_failure_does_not_lose_the_row(db_session: AsyncSession) -> None:
    brain = _FakeBrain(_ops({"op": "ADD", "content": "Brian likes strong coffee", "importance": 5}))
    applied = await _extract(db_session, brain, embedder=_BoomEmbedder())
    assert applied == 1
    rows = await _all(db_session)
    assert len(rows) == 1
    assert rows[0].content == "Brian likes strong coffee"
    assert rows[0].embedding is None  # stored anyway, just without a vector
