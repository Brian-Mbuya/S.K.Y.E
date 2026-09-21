"""Remove the old personal routine and synthetic v5 history from Brian's Jarvis data.

Run once from server/ after deploying the cleanup:

    uv run python -m scripts.purge_personal_seed_data

This deletes only:
- routine.* preferences imported from the removed 2026-09-20 routine seed
- memories whose only provenance was that seed
- ContextEvent rows written by the synthetic device_id="seed" history generator

It does not touch the real timetable, reminders, tasks, M-Pesa ledger, or observed
phone history.
"""

from __future__ import annotations

import asyncio

from sqlalchemy import delete, select

from app.config import get_settings
from app.db import SessionLocal
from app.models import ContextEvent, Memory, MemorySource, Preference

ROUTINE_SOURCE_ID = "brian-routine-seed-2026-09-20"


async def main() -> None:
    user_id = get_settings().jarvis_user_id

    async with SessionLocal() as session:
        routine_result = await session.execute(
            delete(Preference).where(
                Preference.user_id == user_id,
                Preference.key.like("routine.%"),
            )
        )

        memory_ids = set(
            (
                await session.execute(
                    select(MemorySource.memory_id).where(
                        MemorySource.user_id == user_id,
                        MemorySource.source_type == "import",
                        MemorySource.source_id == ROUTINE_SOURCE_ID,
                    )
                )
            )
            .scalars()
            .all()
        )

        source_result = await session.execute(
            delete(MemorySource).where(
                MemorySource.user_id == user_id,
                MemorySource.source_type == "import",
                MemorySource.source_id == ROUTINE_SOURCE_ID,
            )
        )

        removed_memories = 0
        for memory_id in memory_ids:
            still_sourced = (
                await session.execute(
                    select(MemorySource.id).where(MemorySource.memory_id == memory_id).limit(1)
                )
            ).first()
            if still_sourced is None:
                result = await session.execute(delete(Memory).where(Memory.id == memory_id))
                removed_memories += getattr(result, "rowcount", 0) or 0

        history_result = await session.execute(
            delete(ContextEvent).where(
                ContextEvent.user_id == user_id,
                ContextEvent.device_id == "seed",
            )
        )

        await session.commit()

    print(
        "Removed personal seed data: "
        f"{getattr(routine_result, 'rowcount', 0) or 0} routine preferences, "
        f"{removed_memories} seed-only memories, "
        f"{getattr(source_result, 'rowcount', 0) or 0} memory sources, "
        f"{getattr(history_result, 'rowcount', 0) or 0} synthetic context events."
    )


if __name__ == "__main__":
    asyncio.run(main())
