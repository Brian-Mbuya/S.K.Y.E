"""Load a profile Brian wrote (or had written) into structured memory.

    uv run python -m scripts.import_profile C:/JarvisAI/profile/brian-profile-2026-09-20.json
    uv run python -m scripts.import_profile <file> --apply

Not a blob: every leaf of the JSON becomes one memory with a claim behind it,
so "Brian is a CS student" and "Brian's units this semester are …" are
different kinds of fact. The top-level section decides the kind:

- **profile** — stable things (who he is, how he likes to be spoken to, his
  hardware, his projects, his working style). Timeless claims, importance 7.
- **context** — what is true this semester (units, priorities, the current
  strategy). Valid from today until the semester ends, importance 6; when the
  date passes, ordinary recall stops offering them as current.

Every row records where it came from (source type ``import``, the file's
name) as a *stated* relation — he said it in so many words, which is the
strongest evidence a memory can carry. Re-running with the same file is a
no-op: a fact already held from this source is skipped, not duplicated. The
truth hierarchy he wrote (explicit statement > verified local data > stored
memory > inference > never invent) is what the claims layer already does.
"""

from __future__ import annotations

import argparse
import asyncio
import json
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import get_settings
from app.db import SessionLocal
from app.memory.claims import record_claim
from app.memory.embeddings import get_embedder, safe_embed
from app.models import Memory, MemorySource
from app.self_knowledge.provenance import STATED, record_source

PROFILE_SECTIONS = {
    "user_profile",
    "career",
    "projects",
    "technical_preferences",
    "hardware",
    "work_experience",
    "personal_work_style",
    "jarvis_memory_policy",
}
CONTEXT_SECTIONS = {"education", "current_priorities", "leadership_and_networking"}
# The current semester ends here; context facts expire with it.
CONTEXT_VALID_TO = datetime(2027, 1, 1, tzinfo=UTC)


def _label(path: list[str]) -> str:
    return " · ".join(part.replace("_", " ") for part in path)


def flatten(profile: dict[str, Any]) -> list[tuple[str, str, str]]:
    """(kind, label, sentence) for every leaf. Lists become one sentence each."""
    out: list[tuple[str, str, str]] = []

    def walk(node: Any, path: list[str], kind: str) -> None:
        if isinstance(node, dict):
            for key, value in node.items():
                walk(value, path + [str(key)], kind)
        elif isinstance(node, list):
            items = [str(v) for v in node if not isinstance(v, dict | list)]
            if items:
                out.append((kind, _label(path), f"{_label(path)}: {', '.join(items)}"))
            for index, value in enumerate(node):
                if isinstance(value, dict | list):
                    walk(value, path + [str(index)], kind)
        elif node is not None:
            out.append((kind, _label(path), f"{_label(path)}: {node}"))

    for section, value in profile.items():
        kind = "profile" if section in PROFILE_SECTIONS else "context"
        if section not in PROFILE_SECTIONS and section not in CONTEXT_SECTIONS:
            kind = "profile"
        walk(value, [section], kind)
    return out


async def already_held(session: AsyncSession, user_id: str, source_id: str, content: str) -> bool:
    row = (
        await session.execute(
            select(Memory)
            .join(MemorySource, MemorySource.memory_id == Memory.id)
            .where(
                Memory.user_id == user_id,
                Memory.content == content,
                MemorySource.source_type == "import",
                MemorySource.source_id == source_id,
            )
            .limit(1)
        )
    ).scalar_one_or_none()
    return row is not None


async def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("file", type=Path)
    parser.add_argument("--apply", action="store_true", help="write the memories")
    parser.add_argument("--user", default=None)
    args = parser.parse_args()

    settings = get_settings()
    user_id = args.user or settings.jarvis_user_id
    profile = json.loads(args.file.read_text(encoding="utf-8"))
    source_id = args.file.name
    facts = flatten(profile)
    now = datetime.now(UTC)

    added = skipped = 0
    async with SessionLocal() as session:
        embedder = get_embedder(settings)
        for kind, label, sentence in facts:
            if await already_held(session, user_id, source_id, sentence):
                skipped += 1
                continue
            if not args.apply:
                print(f"{kind:8} {sentence[:110]}")
                added += 1
                continue
            embedding = await safe_embed(embedder, sentence)
            memory = Memory(
                user_id=user_id,
                content=sentence,
                kind=kind,
                importance=7 if kind == "profile" else 6,
                embedding=embedding,
                embedding_model=embedder.model_version if embedding is not None else None,
                valid_to=None if kind == "profile" else CONTEXT_VALID_TO,
            )
            session.add(memory)
            await session.flush()
            await record_claim(
                session,
                user_id,
                memory=memory,
                predicate=label,
                subject_text="Brian",
                object_text=sentence.split(": ", 1)[-1][:500],
                relation=STATED,
                asserted_at=now,
                timeless=kind == "profile",
                valid_to=None if kind == "profile" else CONTEXT_VALID_TO,
                valid_to_precision="day",
                confidence=1.0,
                now=now,
            )
            await record_source(
                session,
                user_id=user_id,
                memory_id=memory.id,
                source_type="import",
                source_id=source_id,
                relation=STATED,
                source_time=now,
                excerpt=sentence[:500],
            )
            added += 1
            print(f"{kind:8} {sentence[:110]}")
        if args.apply:
            await session.commit()

    print(f"\n{added} {'written' if args.apply else 'would be written'}, {skipped} already held")
    if not args.apply:
        print("dry run; pass --apply to write")
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
