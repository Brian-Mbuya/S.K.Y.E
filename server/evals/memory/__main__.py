"""Run JarvisMemEval tier 1 and print the scoreboard.

    uv run python -m evals.memory            # score against the frozen cases
    uv run python -m evals.memory --freeze   # re-freeze after a deliberate edit

Hermetic: a throwaway SQLite database per case, no network, no model.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import sys
from datetime import UTC, datetime

from sqlalchemy.ext.asyncio import async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app.db import Base
from evals.memory.benchmark import (
    CASES_PATH,
    MANIFEST_PATH,
    current_fingerprint,
    is_frozen,
    load,
)
from evals.memory.runner import run


async def _score() -> tuple[dict[str, float | None], dict[str, object]]:
    suite = load()
    problems = suite.check()
    if problems:
        for problem in problems:
            print(f"  ! {problem}")
        raise SystemExit("the suite is not scoreable")

    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    factory = async_sessionmaker(engine, expire_on_commit=False)
    report = await run(factory, suite)
    await engine.dispose()
    return report.metrics(), report.by_category()


async def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--freeze",
        action="store_true",
        help="record the current case hash and scores as the new baseline",
    )
    args = parser.parse_args()

    frozen, actual = is_frozen()
    if not frozen and not args.freeze:
        print("! cases.json does not match MANIFEST.json.")
        print("  The suite is frozen on purpose: it must not drift toward whatever")
        print("  the current implementation happens to be good at. Re-freeze only")
        print("  deliberately, with --freeze, and review the diff.")
        return 2

    metrics, by_category = await _score()

    print(f"\nJarvisMemEval tier 1 — retrieval  ({len(load().approved)} approved cases)\n")
    for name, value in metrics.items():
        rendered = "n/a" if value is None else f"{value * 100:5.1f}%"
        print(f"  {name:26} {rendered}")
    print()
    for category, bucket in sorted(by_category.items()):
        flag = "" if bucket["passed"] == bucket["total"] else f"   failed: {bucket['failed']}"
        print(f"  {category:22} {bucket['passed']}/{bucket['total']}{flag}")

    if args.freeze:
        previous = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
        MANIFEST_PATH.write_text(
            json.dumps(
                {
                    "frozen_at": previous.get("frozen_at") or datetime.now(UTC).date().isoformat(),
                    "cases_sha256": current_fingerprint(),
                    "case_count": len(load().approved),
                    "built_against": load().built_against,
                    # The original 7B numbers, kept as the architectural
                    # before/after marker. Never overwritten: losing them would
                    # make "did the new design help?" unanswerable.
                    "baseline": previous.get("baseline") or dict(metrics),
                    # What the gate enforces. Ratchets with each improvement, so
                    # a gain cannot quietly decay back to the baseline.
                    "floor": dict(metrics),
                    "floor_updated": datetime.now(UTC).date().isoformat(),
                    "note": (
                        "Frozen before the 7C entity/relation schema existed. A suite "
                        "written alongside an implementation measures how well that "
                        "implementation does what its author was already thinking "
                        "about. Re-freezing requires a reviewed diff."
                    ),
                },
                indent=2,
            )
            + "\n",
            encoding="utf-8",
        )
        print(f"\nfrozen: {CASES_PATH.name} @ {current_fingerprint()[:16]}…")
    return 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
