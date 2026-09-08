"""Group near-duplicate documents ingested before grouping existed.

Detection now runs at upload. This applies the same rule to what is already
there. Nothing is deleted or merged: each document keeps its file, its pages and
its provenance, and the group only affects how results are counted.

    uv run python -m scripts.regroup_documents            # dry run
    uv run python -m scripts.regroup_documents --apply
"""

from __future__ import annotations

import argparse
import asyncio

from sqlalchemy import select

from app.config import get_settings
from app.db import SessionLocal
from app.models import Document
from app.retrieval.duplicates import regroup_all


async def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apply", action="store_true", help="commit the grouping")
    parser.add_argument("--user", default=None, help="defaults to the configured user")
    args = parser.parse_args()
    user_id = args.user or get_settings().jarvis_user_id

    async with SessionLocal() as session:
        grouped = await regroup_all(session, user_id)

        rows = list(
            (
                await session.scalars(
                    select(Document)
                    .where(
                        Document.user_id == user_id,
                        Document.deleted_at.is_(None),
                        Document.duplicate_group_id.is_not(None),
                    )
                    .order_by(Document.duplicate_group_id, Document.created_at)
                )
            ).all()
        )
        current = None
        for row in rows:
            if row.duplicate_group_id != current:
                current = row.duplicate_group_id
                print(f"\ngroup {str(current)[:8]}:")
            mark = "canonical" if row.canonical_document_id == row.id else "duplicate"
            print(f"  {mark:9}  {row.filename}")

        print(f"\n{grouped} document(s) in {len({r.duplicate_group_id for r in rows})} group(s)")
        if args.apply:
            await session.commit()
            print("committed")
        else:
            print("dry run; pass --apply to commit")


if __name__ == "__main__":
    asyncio.run(main())
