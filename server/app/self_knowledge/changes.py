"""Classifying a commit, and parsing git's output into rows.

Pure functions. Git is invoked by ``scripts/ingest_system_changes.py``; this
module only turns its text into records, so the classification is testable
without a repository and identical wherever it runs.

The classification is not decoration. It maps every change onto ADR 0007's
autonomy table, which means the table can be audited against real history —
"how many of the last hundred commits would this policy have let Jarvis merge
on its own?" is a query, and it should be answered before any of them is.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime

# Path prefixes → change class, most specific first. Order matters: a commit
# touching both auth and docs is an auth change, because the riskiest thing a
# change touches is what it is.
_CLASSES: tuple[tuple[str, str], ...] = (
    ("server/app/auth/", "security"),
    ("server/app/permissions/", "security"),
    ("server/app/self_knowledge/", "self_dev"),
    ("server/alembic/", "migration"),
    (".github/", "ci"),
    ("docker/", "infra"),
    ("scripts/", "infra"),
    ("server/app/planner/", "planner"),
    ("server/app/memory/", "memory"),
    ("server/app/retrieval/", "memory"),
    ("server/app/brain/", "brain"),
    ("server/app/prompts/", "brain"),
    ("android/", "android"),
    ("server/tests/", "tests"),
    ("server/evals/", "tests"),
    ("docs/", "docs"),
)

# What ADR 0007 permits for each class. Nothing here grants anything on its own —
# self-development is not built — but recording it now means the policy has a
# history to be judged against rather than being asserted on the day it matters.
_AUTONOMY: dict[str, str] = {
    "docs": "auto",
    "tests": "auto",
    "app": "review",
    "planner": "review",
    "android": "review",
    "brain": "review",
    "memory": "review",
    "migration": "human",
    "ci": "human",
    "infra": "human",
    "security": "human",
    # A change to the machinery that changes Jarvis is never self-approved.
    "self_dev": "never",
}

_SENSITIVE_NAMES = (".env", "secrets", "credentials")


@dataclass
class ParsedCommit:
    git_sha: str
    author: str
    occurred_at: datetime
    subject: str
    body: str = ""
    files: list[str] = field(default_factory=list)
    insertions: int = 0
    deletions: int = 0

    @property
    def change_class(self) -> str:
        return classify(self.files)

    @property
    def autonomy(self) -> str:
        return autonomy_for(self.change_class)


def classify(files: list[str]) -> str:
    """The class of a commit: the riskiest area any of its files falls in."""
    if not files:
        return "app"
    if any(any(marker in path for marker in _SENSITIVE_NAMES) for path in files):
        return "security"
    # Walk the table in order and take the first class that any file matches,
    # so a commit touching auth *and* docs is classified as auth.
    for prefix, name in _CLASSES:
        if any(path.startswith(prefix) for path in files):
            return name
    # ROADMAP.md and CLAUDE.md sit at the repository root, outside docs/. A
    # commit that only touches prose is a docs commit wherever the prose lives.
    if all(path.lower().endswith((".md", ".txt", ".rst")) for path in files):
        return "docs"
    return "app"


def autonomy_for(change_class: str) -> str:
    """auto / review / human / never, per ADR 0007. Unknown classes need review."""
    return _AUTONOMY.get(change_class, "review")


# git log --pretty=format:%x01%H%x1f%an%x1f%aI%x1f%s%x1f%b --numstat
RECORD = "\x01"
FIELD = "\x1f"

LOG_FORMAT = f"{RECORD}%H{FIELD}%an{FIELD}%aI{FIELD}%s{FIELD}%b"


def parse_log(output: str) -> list[ParsedCommit]:
    """Turn ``git log`` output in ``LOG_FORMAT`` with ``--numstat`` into commits.

    Tolerant of what git actually emits: binary files report ``-`` instead of a
    count, bodies contain newlines, and merges have no numstat at all. A line it
    cannot make sense of is skipped rather than aborting the ingest — a
    malformed record must not cost the whole history.
    """
    commits: list[ParsedCommit] = []
    current: ParsedCommit | None = None

    for raw in output.split(RECORD):
        chunk = raw.strip("\n")
        if not chunk:
            continue
        header, _, remainder = chunk.partition("\n")
        parts = header.split(FIELD)
        if len(parts) < 4:
            continue
        sha, author, when, subject = parts[0], parts[1], parts[2], parts[3]
        body_head = parts[4] if len(parts) > 4 else ""
        try:
            occurred_at = datetime.fromisoformat(when)
        except ValueError:
            continue

        current = ParsedCommit(
            git_sha=sha.strip(),
            author=author,
            occurred_at=occurred_at,
            subject=subject,
            body=body_head,
        )
        body_lines: list[str] = []
        for line in remainder.split("\n"):
            line = line.rstrip()
            if not line:
                continue
            columns = line.split("\t")
            if len(columns) == 3 and (columns[0].isdigit() or columns[0] == "-"):
                added, removed, path = columns
                current.files.append(path)
                current.insertions += int(added) if added.isdigit() else 0
                current.deletions += int(removed) if removed.isdigit() else 0
            else:
                # Still inside the commit body.
                body_lines.append(line)
        if body_lines:
            current.body = "\n".join(filter(None, [current.body, *body_lines]))
        commits.append(current)

    return commits
