"""Durable memory must not accumulate near-copies of one fact.

Recall returns five memories per turn. Seven restatements of "Brian is
currently verifying cases a160-a171" — which is what the live database actually
grew — spend that entire budget on a task that ended hours ago. These guard the
two mechanisms that stop it: the model is shown the memory it should update,
and an ADD that restates an existing memory supersedes it.
"""

from __future__ import annotations

import json
from types import SimpleNamespace

from sqlalchemy import select

from app.memory.embeddings import HashEmbedder
from app.memory.extraction import (
    _relevant_memories,
    cosine,
    extract_memories,
    is_duplicate,
    text_overlap,
)
from app.models import Memory

USER = "brian"


def _brain(payload: str):
    async def reason(messages, **kwargs):
        return SimpleNamespace(text=payload, model="test")

    return SimpleNamespace(reason=reason)


async def _live(session) -> list[Memory]:
    return list(
        (
            await session.scalars(
                select(Memory).where(Memory.user_id == USER, Memory.valid_to.is_(None))
            )
        ).all()
    )


# --- the similarity primitives ---------------------------------------------


def test_an_elaborated_restatement_counts_as_the_same_fact() -> None:
    assert (
        text_overlap(
            "Brian is verifying Jarvis benchmark cases a160-a171 against his study documents",
            "Brian is verifying Jarvis benchmark cases a160-a171 against his study documents, "
            "having completed a160-a165 already",
        )
        >= 0.82
    )


def test_two_different_facts_do_not_collide() -> None:
    assert (
        text_overlap(
            "Brian is taking COSC 434 this semester",
            "Brian prefers study sessions in the morning",
        )
        < 0.82
    )


def test_cosine_handles_missing_embeddings() -> None:
    assert cosine(None, [1.0, 0.0]) == 0.0
    assert cosine([0.0, 0.0], [1.0, 0.0]) == 0.0
    assert cosine([1.0, 0.0], [1.0, 0.0]) == 1.0


def test_duplicate_detection_falls_back_to_text_when_embeddings_are_absent() -> None:
    other = Memory(user_id=USER, content="Brian's test phrase is blue zebra 47", embedding=None)
    assert is_duplicate("Brian's test phrase is blue zebra 47", None, other)
    assert not is_duplicate("Brian's favourite lecturer is Dr Mwangi", None, other)


# --- the write path --------------------------------------------------------


async def test_a_restated_fact_supersedes_instead_of_piling_up(db_session) -> None:
    """The exact live failure: the same sentence, reworded, over and over."""
    embedder = HashEmbedder()
    restatements = [
        "Brian is verifying Jarvis RAG benchmark cases a160-a171 against his study documents.",
        "Brian is verifying Jarvis RAG benchmark cases a160-a171 against his study documents, "
        "having completed a160 through a165.",
        "Brian is verifying Jarvis RAG benchmark cases a160-a171 against study documents and has "
        "completed a160-a165 so far.",
    ]
    for text in restatements:
        await extract_memories(
            "…",
            "…",
            session=db_session,
            user_id=USER,
            brain=_brain(json.dumps({"ops": [{"op": "ADD", "content": text, "importance": 5}]})),
            embedder=embedder,
        )

    live = await _live(db_session)
    assert len(live) == 1, [m.content for m in live]
    assert "a160-a165" in live[0].content  # the newest wording won

    # Nothing was destroyed: the superseded versions are still on record.
    everything = list((await db_session.scalars(select(Memory))).all())
    assert len(everything) == len(restatements)
    assert sum(1 for m in everything if m.valid_to is not None) == 2


async def test_genuinely_different_facts_are_both_kept(db_session) -> None:
    embedder = HashEmbedder()
    for text in (
        "Brian is taking COSC 434 Compiler Construction this semester.",
        "Brian prefers to study early in the morning before lectures.",
    ):
        await extract_memories(
            "…",
            "…",
            session=db_session,
            user_id=USER,
            brain=_brain(json.dumps({"ops": [{"op": "ADD", "content": text}]})),
            embedder=embedder,
        )
    assert len(await _live(db_session)) == 2


async def test_a_merge_keeps_the_higher_importance(db_session) -> None:
    embedder = HashEmbedder()
    await extract_memories(
        "…",
        "…",
        session=db_session,
        user_id=USER,
        brain=_brain(
            '{"ops": [{"op": "ADD", "content": "Brian is severely allergic to peanuts", '
            '"importance": 10}]}'
        ),
        embedder=embedder,
    )
    await extract_memories(
        "…",
        "…",
        session=db_session,
        user_id=USER,
        brain=_brain(
            '{"ops": [{"op": "ADD", "content": "Brian is severely allergic to peanuts.", '
            '"importance": 3}]}'
        ),
        embedder=embedder,
    )
    live = await _live(db_session)
    assert len(live) == 1
    assert live[0].importance == 10, "a careless restatement must not downgrade a safety fact"


async def test_another_users_memory_is_never_merged_into(db_session) -> None:
    embedder = HashEmbedder()
    db_session.add(
        Memory(user_id="someone-else", content="Brian is taking COSC 434 this semester.")
    )
    await db_session.flush()

    await extract_memories(
        "…",
        "…",
        session=db_session,
        user_id=USER,
        brain=_brain(
            '{"ops": [{"op": "ADD", "content": "Brian is taking COSC 434 this semester."}]}'
        ),
        embedder=embedder,
    )
    assert len(await _live(db_session)) == 1
    other = (await db_session.scalars(select(Memory).where(Memory.user_id == "someone-else"))).one()
    assert other.valid_to is None


# --- what the model is shown -----------------------------------------------


async def test_the_model_sees_the_memory_it_should_update(db_session) -> None:
    """Ordering by recency alone is what let the duplicates through: the row
    that needed updating was never in front of the model."""
    embedder = HashEmbedder()
    target = Memory(
        user_id=USER,
        content="Brian is verifying Jarvis benchmark cases a160-a171 against study documents.",
    )
    db_session.add(target)
    for index in range(15):  # plenty of newer, unrelated memories
        db_session.add(Memory(user_id=USER, content=f"Brian likes lecture hall {index}."))
    await db_session.flush()

    relevant = await _relevant_memories(
        db_session, USER, "benchmark cases a160-a171 study documents", embedder
    )
    assert any(m.id == target.id for m in relevant)
    assert len(relevant) <= 10


# --- task state never becomes a durable fact -------------------------------


async def test_task_state_is_declined(db_session) -> None:
    """The live failure behind acceptance test F: a finished job followed the
    user into every new conversation because it was stored as a fact."""
    await extract_memories(
        "…",
        "…",
        session=db_session,
        user_id=USER,
        brain=_brain(
            json.dumps(
                {
                    "ops": [
                        {
                            "op": "ADD",
                            "kind": "task",
                            "content": "Brian is currently verifying cases a166-a168.",
                        }
                    ]
                }
            )
        ),
        embedder=HashEmbedder(),
    )
    assert await _live(db_session) == []


async def test_a_durable_fact_in_the_same_shape_is_still_stored(db_session) -> None:
    await extract_memories(
        "…",
        "…",
        session=db_session,
        user_id=USER,
        brain=_brain(
            json.dumps(
                {
                    "ops": [
                        {
                            "op": "ADD",
                            "kind": "fact",
                            "content": "Brian is in his final year at Chuka University.",
                        }
                    ]
                }
            )
        ),
        embedder=HashEmbedder(),
    )
    assert len(await _live(db_session)) == 1


async def test_recall_never_surfaces_task_memories(db_session) -> None:
    """The deterministic backstop: even a mislabelled row cannot leak into a
    later conversation."""
    from app.retrieval.service import recall_context

    db_session.add(
        Memory(user_id=USER, kind="task", content="Brian is verifying benchmark cases a166-a168.")
    )
    db_session.add(
        Memory(user_id=USER, kind="fact", content="Brian is taking COSC 434 this semester.")
    )
    await db_session.flush()

    context = await recall_context(
        db_session, USER, "benchmark cases COSC 434", embedder=HashEmbedder()
    )
    assert "a166" not in context
    assert "COSC 434" in context
