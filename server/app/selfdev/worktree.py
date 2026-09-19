"""A disposable filesystem for one change.

Git worktrees are the right primitive: one repository can have several branches
checked out at once, so a change gets a real directory to be wrong in without
touching what is running. Throwing it away is `rm -rf` plus one git command, and
nothing that happened inside it survives unless it was merged.

Nothing here merges, pushes, or deploys. Creating a place to work is separable
from deciding the work was any good, and only the second question has an
interesting answer.
"""

from __future__ import annotations

import shutil
import subprocess
from dataclasses import dataclass
from datetime import UTC, datetime
from pathlib import Path

BRANCH_PREFIX = "jarvis/selfdev"


@dataclass(frozen=True)
class Worktree:
    branch: str
    path: Path
    base_sha: str


def _git(*args: str, cwd: Path) -> subprocess.CompletedProcess[str]:
    # Explicit UTF-8: on Windows the default is the console codepage, which
    # mangles any non-ASCII byte in a diff or a subject.
    return subprocess.run(
        ["git", *args], cwd=cwd, capture_output=True, text=True, encoding="utf-8", check=False
    )


def head_sha(repo: Path) -> str:
    result = _git("rev-parse", "HEAD", cwd=repo)
    return result.stdout.strip()


def create(repo: Path, slug: str, *, root: Path, now: datetime | None = None) -> Worktree:
    """Check the current HEAD out into a fresh directory on a new branch."""
    moment = (now or datetime.now(UTC)).strftime("%Y%m%d%H%M%S")
    safe = "".join(c if c.isalnum() or c in "-_" else "-" for c in slug)[:48]
    branch = f"{BRANCH_PREFIX}/{moment}-{safe}"
    path = root / f"{moment}-{safe}"

    base = head_sha(repo)
    result = _git("worktree", "add", "-b", branch, str(path), base, cwd=repo)
    if result.returncode != 0:
        raise RuntimeError(f"could not create a worktree: {result.stderr.strip()}")
    return Worktree(branch=branch, path=path, base_sha=base)


def _stage_everything(worktree: Worktree) -> None:
    """Stage every file the worker left behind, ignored ones included.

    Without this the check is blind in the worst possible direction. ``git diff``
    against the base commit shows changes to *tracked* files only, so a worker
    that **creates** a file — ``.github/workflows/anything.yml``,
    ``server/conftest.py``, ``server/.env`` — produces an empty diff, sails past
    every forbidden-path check, and is then present on disk while the gate runs
    its own test suite. New files are exactly the case the forbidden list exists
    for, and they were the case it could not see.

    ``--force`` is deliberate: ``.gitignore`` describes what a human does not
    want committed, and has nothing to do with what an automated worker is
    allowed to write. A dotfile that git would ignore is the most interesting
    thing on the list, not the least.
    """
    _git("add", "-A", "--force", ".", cwd=worktree.path)


def changed_files(worktree: Worktree, repo: Path) -> dict[str, int]:
    """Path → lines touched, against the commit the worktree started from.

    Includes files the worker created. See ``_stage_everything``.
    """
    _stage_everything(worktree)
    result = _git("diff", "--numstat", "--cached", worktree.base_sha, cwd=worktree.path)
    changed: dict[str, int] = {}
    for line in result.stdout.splitlines():
        parts = line.split("\t")
        if len(parts) != 3:
            continue
        added, removed, path = parts
        changed[path] = (int(added) if added.isdigit() else 0) + (
            int(removed) if removed.isdigit() else 0
        )
    return changed


def diff_text(worktree: Worktree) -> str:
    """The full patch, new files included — it is scanned for credential shapes."""
    _stage_everything(worktree)
    return _git("diff", "--cached", worktree.base_sha, cwd=worktree.path).stdout


def destroy(worktree: Worktree, repo: Path) -> None:
    """Remove the worktree and its branch. Nothing about it survives.

    Deliberately forgiving: a half-created worktree still has to be removable,
    or a failed run leaves rubbish behind for ever on a machine with one disk.
    """
    _git("worktree", "remove", "--force", str(worktree.path), cwd=repo)
    if worktree.path.exists():
        shutil.rmtree(worktree.path, ignore_errors=True)
    _git("branch", "-D", worktree.branch, cwd=repo)
    _git("worktree", "prune", cwd=repo)
