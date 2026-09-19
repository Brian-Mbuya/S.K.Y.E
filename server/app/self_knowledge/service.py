"""Jarvis's record of itself: what it can do, what changed, and what is deployed.

The rule this module exists to enforce is that none of those three answers may
come from the model. A capability row is synced from the tool registry; a change
row is parsed from git; a deployment row is written by whatever performed the
deploy. So "can you read my notifications?" and "what changed yesterday?" are
queries with citations rather than confident guesses.

Sequenced after conversation recall (7A) deliberately: an assistant that can
rewrite its own code but cannot say what it changed last week is not
self-improving, it is just an LLM with commit rights.
"""

from __future__ import annotations

from datetime import UTC, datetime
from typing import Any

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Capability, Deployment, SystemChange
from app.self_knowledge.changes import ParsedCommit
from app.tools.registry import REGISTRY


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


def _summary(description: str) -> str:
    """The first paragraph of a tool's docstring — what it does, not how."""
    text = " ".join(description.split())
    for stop in (". ", "? "):
        head, sep, _ = text.partition(stop)
        if sep:
            return (head + sep).strip()
    return text[:400]


async def sync_capabilities(
    session: AsyncSession, *, now: datetime | None = None
) -> dict[str, int]:
    """Bring ``capabilities`` in line with the live tool registry.

    Additive and reversible: a tool that disappears is marked ``removed_at``
    rather than deleted, so "could you do that in March?" keeps an answer, and a
    tool that comes back is revived rather than duplicated.
    """
    moment = _as_utc(now or datetime.now(UTC))
    # An empty registry means the caller forgot to import the tool modules, not
    # that Jarvis lost every ability overnight. Syncing it would mark every row
    # `removed_at` and leave him truthfully reporting that he can do nothing.
    # Refusing is the only safe reading of no evidence.
    if not REGISTRY:
        return {"added": 0, "updated": 0, "retired": 0, "revived": 0, "skipped_empty_registry": 1}

    existing = {
        row.name: row for row in (await session.execute(select(Capability))).scalars().all()
    }

    added = updated = removed = revived = 0
    for name, spec in REGISTRY.items():
        description = _summary(spec.description)
        row = existing.get(name)
        if row is None:
            session.add(
                Capability(
                    name=name,
                    kind="tool",
                    description=description,
                    risk=str(spec.policy.risk),
                    confirm_required=spec.policy.confirm_required,
                    trusted_only=spec.policy.trusted_only,
                    first_seen_at=moment,
                    last_verified_at=moment,
                )
            )
            added += 1
            continue
        if row.removed_at is not None:
            row.removed_at = None
            revived += 1
        changed = (
            row.description != description
            or row.risk != str(spec.policy.risk)
            or row.confirm_required != spec.policy.confirm_required
            or row.trusted_only != spec.policy.trusted_only
        )
        row.description = description
        row.risk = str(spec.policy.risk)
        row.confirm_required = spec.policy.confirm_required
        row.trusted_only = spec.policy.trusted_only
        row.last_verified_at = moment
        if changed:
            updated += 1

    for name, row in existing.items():
        if name not in REGISTRY and row.removed_at is None:
            row.removed_at = moment
            removed += 1

    await session.flush()
    return {"added": added, "updated": updated, "removed": removed, "revived": revived}


async def record_commits(session: AsyncSession, commits: list[ParsedCommit]) -> dict[str, int]:
    """Store parsed commits. Idempotent on ``git_sha`` — re-ingesting is a no-op.

    A commit's classification is recomputed on re-ingest, so tightening the
    autonomy table updates the history it will be judged against.
    """
    if not commits:
        return {"added": 0, "updated": 0}
    shas = [c.git_sha for c in commits]
    existing = {
        row.git_sha: row
        for row in (
            (await session.execute(select(SystemChange).where(SystemChange.git_sha.in_(shas))))
            .scalars()
            .all()
        )
    }

    added = updated = 0
    for commit in commits:
        row = existing.get(commit.git_sha)
        if row is None:
            session.add(
                SystemChange(
                    git_sha=commit.git_sha,
                    subject=commit.subject[:500],
                    body=commit.body or None,
                    author=commit.author,
                    change_class=commit.change_class,
                    autonomy=commit.autonomy,
                    files_changed=commit.files,
                    insertions=commit.insertions,
                    deletions=commit.deletions,
                    occurred_at=_as_utc(commit.occurred_at),
                )
            )
            added += 1
            continue
        row.change_class = commit.change_class
        row.autonomy = commit.autonomy
        row.files_changed = commit.files
        # A sha's subject never changes in git, so re-reading it is harmless —
        # and it is how a row stored through a wrong text decoding gets repaired.
        row.subject = commit.subject[:500]
        row.body = commit.body or None
        updated += 1

    await session.flush()
    return {"added": added, "updated": updated}


async def latest_deployment(session: AsyncSession) -> Deployment | None:
    return (
        await session.execute(select(Deployment).order_by(Deployment.promoted_at.desc()).limit(1))
    ).scalar_one_or_none()


async def self_state(session: AsyncSession, *, app_version: str) -> dict[str, Any]:
    """What Jarvis currently is: build, capabilities, and the last change it knows of.

    Everything here is counted from rows. When a count is zero the honest answer
    is that nothing has been ingested — never that nothing has happened.
    """
    live = (
        await session.execute(
            select(Capability.risk, func.count(Capability.id))
            .where(Capability.removed_at.is_(None))
            .group_by(Capability.risk)
        )
    ).all()
    retired = (
        await session.execute(
            select(func.count(Capability.id)).where(Capability.removed_at.is_not(None))
        )
    ).scalar_one()

    newest = (
        await session.execute(
            select(SystemChange).order_by(SystemChange.occurred_at.desc()).limit(1)
        )
    ).scalar_one_or_none()
    change_count = (await session.execute(select(func.count(SystemChange.id)))).scalar_one()
    deployment = await latest_deployment(session)

    return {
        "app_version": app_version,
        # The tool names this process actually serves, read from the live
        # registry rather than from the capabilities table.
        #
        # The table is a synced copy and can be stale or empty; the registry is
        # what a request will really find. A client that needs `get_study_plan`
        # can compare against this and say "your server predates the planner"
        # instead of the user discovering it by interrogating Jarvis about his
        # own abilities and getting a confident, outdated list.
        "served_tools": sorted(REGISTRY.keys()),
        "capabilities": {
            "total": sum(count for _, count in live),
            "by_risk": {risk: count for risk, count in live},
            "retired": retired,
        },
        "changes_recorded": change_count,
        "latest_change": (
            {
                "sha": newest.git_sha[:12],
                "subject": newest.subject,
                "at": _as_utc(newest.occurred_at).isoformat(),
                "class": newest.change_class,
            }
            if newest
            else None
        ),
        "deployment": (
            {
                "sha": deployment.git_sha[:12],
                "version": deployment.app_version,
                "health": deployment.health,
                "at": _as_utc(deployment.promoted_at).isoformat(),
                "rollback_target": (
                    deployment.rollback_target[:12] if deployment.rollback_target else None
                ),
            }
            if deployment
            else None
        ),
        # Said plainly so an empty table is never mistaken for a quiet week.
        "history_ingested": change_count > 0,
    }
