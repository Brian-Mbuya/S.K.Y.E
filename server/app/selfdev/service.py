"""Running one self-change attempt, end to end, and recording what happened.

The shape, which is the whole point:

    proposal → validate → worktree → (worker) → validate the diff → gate →
    autonomy decision → audit row → destroy the worktree

Every arrow before ``worker`` can refuse, and every arrow after it can refuse
again. The worker is the least important box: what makes this safe is that the
diff is checked against the same rules the proposal was, and then has to survive
ruff, mypy and the test suite in a redacted environment.

**No coding agent is wired in.** ``run_attempt`` takes the worker as a callable
so the envelope can be tested against a worker that behaves and one that does
not — which is the interesting test either way. Handing a real model the callable
is a separate, deliberate decision, and it should not be made by whoever happens
to be reading this file.
"""

from __future__ import annotations

import logging
from collections.abc import Callable
from dataclasses import dataclass, field
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from sqlalchemy.ext.asyncio import AsyncSession

from app.self_knowledge.changes import classify
from app.selfdev import worktree as wt
from app.selfdev.autonomy import Verdict, decide
from app.selfdev.gate import GateReport, run_gate
from app.selfdev.proposal import ChangeProposal, check_diff, summarise, validate

logger = logging.getLogger(__name__)

# A worker is handed a directory and asked to change it. That is the entire
# contract: no repository access, no network requirement, no credentials.
Worker = Callable[[Path, ChangeProposal], None]


@dataclass
class Attempt:
    proposal: ChangeProposal
    accepted: bool
    stage: str
    problems: list[str] = field(default_factory=list)
    changed_files: dict[str, int] = field(default_factory=dict)
    change_class: str = "app"
    gate: GateReport | None = None
    verdict: Verdict | None = None
    branch: str | None = None
    base_sha: str | None = None

    def as_dict(self) -> dict[str, Any]:
        return {
            "proposal": summarise(self.proposal),
            "accepted": self.accepted,
            "stopped_at": self.stage,
            "problems": self.problems,
            "change_class": self.change_class,
            "files": sorted(self.changed_files),
            "lines": sum(self.changed_files.values()),
            "gate": self.gate.as_dict() if self.gate else None,
            "autonomy": (
                {
                    "level": str(self.verdict.autonomy),
                    "may_merge": self.verdict.may_merge,
                    "may_deploy": self.verdict.may_deploy,
                    "reason": self.verdict.reason,
                }
                if self.verdict
                else None
            ),
            "branch": self.branch,
        }


def run_attempt(
    proposal: ChangeProposal,
    worker: Worker,
    *,
    repo: Path,
    worktree_root: Path,
    now: datetime | None = None,
    keep_worktree: bool = False,
) -> Attempt:
    """Attempt one bounded change. Returns what happened; changes nothing that runs.

    Even a fully accepted attempt only ever leaves a branch. Merging and
    deploying are separate steps a person takes, because the first time this is
    wrong should not also be the first time it is live.
    """
    check = validate(proposal)
    if not check.ok:
        # Refused before a directory exists. A request that could not have been
        # merged never gets the chance to be written.
        return Attempt(proposal, False, "proposal", check.problems)

    tree = wt.create(repo, proposal.title, root=worktree_root, now=now)
    attempt = Attempt(proposal, False, "worker", branch=tree.branch, base_sha=tree.base_sha)
    try:
        try:
            worker(tree.path, proposal)
        except Exception as exc:  # a worker that throws is a failed attempt
            attempt.problems = [f"the worker failed: {type(exc).__name__}: {exc}"]
            return attempt

        attempt.changed_files = wt.changed_files(tree, repo)
        attempt.change_class = classify(list(attempt.changed_files))
        if not attempt.changed_files:
            attempt.stage = "diff"
            attempt.problems = ["the worker changed nothing"]
            return attempt

        # The diff is checked against the same rules the proposal was. A worker
        # can be asked for one thing and write another.
        diff_check = check_diff(attempt.changed_files, wt.diff_text(tree), proposal)
        if not diff_check.ok:
            attempt.stage = "diff"
            attempt.problems = diff_check.problems
            return attempt

        attempt.stage = "gate"
        attempt.gate = run_gate(check.evals, cwd=tree.path / "server")

        attempt.stage = "autonomy"
        attempt.verdict = decide(attempt.change_class, gate_passed=attempt.gate.passed)
        attempt.accepted = attempt.gate.passed
        if not attempt.gate.passed:
            attempt.problems = [f"gate failed: {', '.join(attempt.gate.failed)}"]
        return attempt
    finally:
        if not keep_worktree:
            wt.destroy(tree, repo)


async def record(session: AsyncSession, attempt: Attempt, *, now: datetime | None = None) -> None:
    """Write the attempt into Jarvis's own history.

    Uses the 7B ``system_changes`` table, so "what have you tried to change
    about yourself?" is answered by the same query as "what changed". An attempt
    that was refused is part of that history — the refusals are the more
    interesting half.
    """
    from app.models import SystemChange

    moment = (now or datetime.now(UTC)).astimezone(UTC)
    session.add(
        SystemChange(
            git_sha=(attempt.base_sha or "0" * 40)[:40],
            subject=f"selfdev: {attempt.proposal.title}"[:500],
            body="\n".join(
                [
                    attempt.proposal.problem,
                    f"stopped at: {attempt.stage}",
                    *(f"- {p}" for p in attempt.problems),
                ]
            ),
            author="jarvis-selfdev",
            change_class=attempt.change_class,
            autonomy=str(attempt.verdict.autonomy) if attempt.verdict else "never",
            files_changed=sorted(attempt.changed_files),
            insertions=sum(attempt.changed_files.values()),
            occurred_at=moment,
        )
    )
    await session.flush()
