"""Retire duplicate durable memories that accumulated before dedupe existed.

The write path now merges a restated fact into the memory it restates. This
applies the same rule to the backlog: within each group of memories that say
the same thing, the newest is kept and the rest get ``valid_to`` set.

Nothing is deleted — a retired memory keeps its text and can be brought back by
clearing ``valid_to``. Run with --apply to commit; the default is a dry run.

    uv run python -m scripts.compact_memories
    uv run python -m scripts.compact_memories --apply
"""

from __future__ import annotations

import argparse
import asyncio
import json
from datetime import UTC, datetime

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.db import SessionLocal
from app.memory.extraction import is_duplicate
from app.models import Memory


async def compact(session: AsyncSession, *, apply: bool) -> int:
    live = list(
        (
            await session.scalars(
                select(Memory)
                .where(Memory.valid_to.is_(None))
                .order_by(Memory.user_id, Memory.created_at.desc())
            )
        ).all()
    )

    kept: list[Memory] = []
    retired = 0
    now = datetime.now(UTC)
    for memory in live:  # newest first, so the survivor is the newest wording
        match = next(
            (
                k
                for k in kept
                if k.user_id == memory.user_id and is_duplicate(memory.content, memory.embedding, k)
            ),
            None,
        )
        if match is None:
            kept.append(memory)
            continue
        print(f"  retire  {memory.content[:90]}")
        print(f"    kept  {match.content[:90]}\n")
        match.importance = max(match.importance, memory.importance)
        if apply:
            memory.valid_to = now
        retired += 1

    print(f"{len(live)} live memories -> {len(live) - retired} ({retired} retired)")
    if apply:
        await session.commit()
    else:
        print("dry run; pass --apply to commit")
    return retired


_RELABEL_PROMPT = """Each line below is a memory stored about a user. Say which
outlive the conversation that produced them.

- "fact" — still true next month regardless of what we were doing. Identity,
  preferences, enrolment, commitments, constraints.
- "task" — what the user and assistant happened to be doing at the time, or a
  step in it: "currently verifying cases a166-a168", "waiting for the build",
  "paused after a165".

Ask whether a different conversation next week should open by being told this.
If not, it is a task.

Return ONLY JSON: {"labels": [{"id": "<id>", "kind": "fact"|"task"}]}

Memories:
{{MEMORIES}}"""


async def relabel(session: AsyncSession, *, apply: bool) -> int:
    """Classify pre-existing memories, which were all stored before `kind` meant
    anything. A "task" label stops a memory being recalled; the row is untouched
    otherwise, so this is undone by setting kind back to "fact".
    """
    from app.brain.model_config import build_brain
    from app.config import get_settings

    live = await session.scalars(
        select(Memory).where(Memory.valid_to.is_(None), Memory.kind == "fact")
    )
    rows = list(live.all())
    if not rows:
        print("nothing to relabel")
        return 0

    brain = await build_brain(session, get_settings())
    listing = "\n".join(f"- (id={m.id}) {m.content}" for m in rows)
    response = await brain.reason(
        [{"role": "user", "content": _RELABEL_PROMPT.replace("{{MEMORIES}}", listing)}],
        role="extraction",
    )
    text = response.text or ""
    start, end = text.find("{"), text.rfind("}")
    if start == -1 or end == -1:
        print("model returned no usable JSON; nothing changed")
        return 0

    labels = {
        entry["id"]: entry["kind"]
        for entry in json.loads(text[start : end + 1]).get("labels", [])
        if isinstance(entry, dict) and "id" in entry and "kind" in entry
    }
    by_id = {m.id: m for m in rows}
    changed = 0
    for memory_id, kind in labels.items():
        memory = by_id.get(memory_id)
        if memory is None or kind != "task":
            continue
        print(f"  task  {memory.content[:100]}")
        if apply:
            memory.kind = "task"
        changed += 1

    print(f"\n{len(rows)} memories checked, {changed} reclassified as task state")
    if apply:
        await session.commit()
    else:
        print("dry run; pass --apply to commit")
    return changed


async def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apply", action="store_true", help="commit the changes")
    parser.add_argument(
        "--relabel",
        action="store_true",
        help="also reclassify old memories that are really task state",
    )
    args = parser.parse_args()
    async with SessionLocal() as session:
        await compact(session, apply=args.apply)
        if args.relabel:
            print()
            await relabel(session, apply=args.apply)


if __name__ == "__main__":
    asyncio.run(main())
