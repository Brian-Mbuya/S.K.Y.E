"""Load git history into ``system_changes``, so Jarvis can cite its own past.

Run after a deploy (or from a post-merge hook):

    uv run python -m scripts.ingest_system_changes            # last 200 commits
    uv run python -m scripts.ingest_system_changes --all
    uv run python -m scripts.ingest_system_changes --since 2026-09-01

Idempotent on the commit SHA, so running it twice is free and running it after
every deploy is the intended usage. Git is invoked here rather than inside the
app: the container has no repository, and the assistant must not be able to
reach a shell to write its own history.
"""

from __future__ import annotations

import argparse
import asyncio
import subprocess
import sys
from pathlib import Path

# Importing these is what puts the tools in the registry. Without them this
# script syncs an *empty* registry, which reported "0 added" and looked like a
# success while leaving Jarvis unable to verify a single one of his own
# capabilities.
import app.academics.assistant_tools  # noqa: F401
import app.academics.tools  # noqa: F401
import app.context.tools  # noqa: F401
import app.execution.diagnostics  # noqa: F401
import app.learning.tools  # noqa: F401
import app.memory.recall  # noqa: F401
import app.planner.tools  # noqa: F401
import app.self_knowledge.tools  # noqa: F401
import app.tools.builtin  # noqa: F401
from app.db import SessionLocal
from app.self_knowledge.changes import LOG_FORMAT, parse_log
from app.self_knowledge.service import record_commits, sync_capabilities

REPO_ROOT = Path(__file__).resolve().parents[2]


def read_log(*, limit: int | None, since: str | None) -> str:
    command = [
        "git",
        "log",
        "--no-merges",
        f"--pretty=format:{LOG_FORMAT}",
        "--numstat",
    ]
    if since:
        command.append(f"--since={since}")
    if limit:
        command.append(f"-n{limit}")
    # git writes UTF-8; without saying so, Windows decodes it in the console
    # codepage and every em dash in a subject lands in the table as "â€”".
    result = subprocess.run(
        command, cwd=REPO_ROOT, capture_output=True, text=True, encoding="utf-8", check=False
    )
    if result.returncode != 0:
        raise SystemExit(f"git log failed: {result.stderr.strip()}")
    return result.stdout


async def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--all", action="store_true", help="every commit, not just the last 200")
    parser.add_argument("--since", help="a git date, e.g. 2026-09-01")
    parser.add_argument(
        "--limit", type=int, default=200, help="how many commits to read (default 200)"
    )
    parser.add_argument(
        "--skip-capabilities", action="store_true", help="do not re-sync the capability list"
    )
    args = parser.parse_args()

    commits = parse_log(read_log(limit=None if args.all else args.limit, since=args.since))
    if not commits:
        print("no commits parsed")
        return 1

    async with SessionLocal() as session:
        result = await record_commits(session, commits)
        capabilities = {} if args.skip_capabilities else await sync_capabilities(session)
        await session.commit()

    print(f"commits: {result['added']} added, {result['updated']} refreshed ({len(commits)} read)")
    if capabilities:
        print(
            f"capabilities: {capabilities['added']} added, {capabilities['updated']} updated, "
            f"{capabilities['removed']} retired, {capabilities['revived']} revived"
        )
    return 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
