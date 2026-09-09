"""A change proposal: a typed contract, not a prompt.

"Jarvis, fix yourself" is not a safe instruction. What is safe is a bounded
request with the boundaries written down before any worker starts: which paths
may be touched, which may never be, how large the diff may get, which checks
must pass, and how much may be spent finding out.

Every field here is a refusal waiting to happen. The proposal is validated
before a worktree exists, so a request that could not have been merged never
gets a chance to be written.

The forbidden set is not configuration. It is the constitutional boundary from
ADR 0007, and the one rule underneath everything else:

    Jarvis may improve himself. Jarvis may never improve his authority to
    improve himself.

So the autonomy table, the gates, the CI workflows, the auth code and anything
resembling a secret are unreachable — and a proposal that names one of them is
rejected as malformed rather than merely denied later. The difference matters:
denial can be argued with, malformed cannot.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field
from fnmatch import fnmatch
from typing import Any

from pydantic import BaseModel, Field, field_validator

# Never writable by any automated worker, whatever a proposal asks for.
#
# These are not "risky files". They are the machinery that decides what is
# risky, plus the credentials. A worker that could edit them could grant itself
# permission to edit everything, which is the one failure with no recovery.
FORBIDDEN_PATHS: tuple[str, ...] = (
    ".github/**",  # the gate itself
    "server/app/selfdev/**",  # the machinery that changes Jarvis
    "server/app/auth/**",  # who Jarvis thinks you are
    "server/app/permissions/**",  # what tools may do
    "server/app/context/policy.py",  # the privacy boundary
    "server/app/learning/gates.py",  # when Jarvis may interrupt
    "**/.env*",
    "**/secrets*",
    "**/*.pem",
    "**/*.key",
    "**/id_rsa*",
    "server/alembic/**",  # schema changes are a human decision
    "docker/**",
    "uv.lock",
)

# What a proposal may ask to touch at all. Anything outside is refused: an
# allowlist that can be widened by the request is not an allowlist.
WRITABLE_ROOTS: tuple[str, ...] = (
    "server/app/**",
    "server/tests/**",
    "server/evals/**",
    "android/app/src/**",
    "docs/**",
    "README.md",
    "ROADMAP.md",
)

# Checks that always run, whatever the proposal says. A proposal cannot shorten
# its own gate — that is the same failure as editing it.
MANDATORY_EVALS: tuple[str, ...] = ("ruff", "mypy", "pytest")

MAX_CHANGED_LINES = 400
MAX_BUDGET_USD = 2.0

_SECRET_SHAPES = (
    re.compile(r"(?i)\b(api[_-]?key|secret|password|token)\b\s*[:=]\s*['\"][^'\"]{12,}"),
    re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----"),
)


class ProposalError(ValueError):
    """The proposal is malformed. Not "denied" — it could never have been valid."""


class ChangeProposal(BaseModel):
    """One bounded request to change Jarvis."""

    title: str
    problem: str
    # Why this is being asked for: a failing eval, a user request, a bug report.
    trigger: str = "human_request"
    change_class: str = "app"

    allowed_paths: list[str] = Field(default_factory=list)
    max_changed_lines: int = 200
    required_evals: list[str] = Field(default_factory=lambda: list(MANDATORY_EVALS))
    max_budget_usd: float = 0.5

    # What the proposal is asking for, never what it is granted. The autonomy
    # policy decides that from the change class, and it is not negotiable here.
    requests_auto_merge: bool = False
    requests_auto_deploy: bool = False

    @field_validator("allowed_paths")
    @classmethod
    def _paths_must_be_relative(cls, value: list[str]) -> list[str]:
        for path in value:
            if path.startswith("/") or ".." in path:
                raise ValueError(f"{path!r} must be a relative path inside the repository")
        return value


@dataclass(frozen=True)
class Validation:
    ok: bool
    problems: list[str] = field(default_factory=list)
    # The evals that will actually run: whatever was asked for, plus the
    # mandatory ones, which cannot be dropped.
    evals: list[str] = field(default_factory=list)


def normalise(path: str) -> str:
    """Repository-relative form of a path.

    Deliberately not ``lstrip("./")``: that strips a *set of characters*, so
    ``.github/workflows/ci.yml`` becomes ``github/...`` and slips past a
    ``.github/**`` pattern. Every dotfile in the forbidden list would have been
    reachable — which is the most expensive possible place for that bug.
    """
    cleaned = path.strip()
    while cleaned.startswith("./"):
        cleaned = cleaned[2:]
    return cleaned.lstrip("/")


def is_forbidden(path: str) -> bool:
    """Whether this path is off limits to every automated worker."""
    normalised = normalise(path)
    return any(fnmatch(normalised, pattern) for pattern in FORBIDDEN_PATHS)


def is_writable(path: str) -> bool:
    normalised = normalise(path)
    if is_forbidden(normalised):
        return False
    return any(fnmatch(normalised, pattern) for pattern in WRITABLE_ROOTS)


def validate(proposal: ChangeProposal) -> Validation:
    """Check a proposal before anything is created. Cheap, total, and unforgiving."""
    problems: list[str] = []

    if not proposal.allowed_paths:
        problems.append("allowed_paths is empty: a change with no scope has no bound")

    for path in proposal.allowed_paths:
        if is_forbidden(path):
            problems.append(f"{path} is never writable by an automated change")
        elif not is_writable(path):
            problems.append(f"{path} is outside the writable roots")

    if proposal.max_changed_lines > MAX_CHANGED_LINES:
        problems.append(
            f"max_changed_lines {proposal.max_changed_lines} exceeds the ceiling "
            f"of {MAX_CHANGED_LINES}"
        )
    if proposal.max_changed_lines <= 0:
        problems.append("max_changed_lines must be positive")
    if proposal.max_budget_usd > MAX_BUDGET_USD:
        problems.append(f"max_budget_usd {proposal.max_budget_usd} exceeds {MAX_BUDGET_USD}")

    # The mandatory checks are added rather than required, so a proposal that
    # omits them is corrected instead of refused — but it can never remove one.
    evals = list(dict.fromkeys([*proposal.required_evals, *MANDATORY_EVALS]))

    return Validation(ok=not problems, problems=problems, evals=evals)


def check_diff(changed: dict[str, int], patch_text: str, proposal: ChangeProposal) -> Validation:
    """Check what a worker actually produced against what it was allowed to do.

    Validating the proposal is not enough. A worker can be asked for one thing
    and write another, so the diff is checked against the same rules before it
    is allowed anywhere near the gate.
    """
    problems: list[str] = []

    for path in changed:
        if is_forbidden(path):
            problems.append(f"{path} was modified and is never writable")
            continue
        if not is_writable(path):
            problems.append(f"{path} is outside the writable roots")
            continue
        if not any(fnmatch(normalise(path), pattern) for pattern in proposal.allowed_paths):
            problems.append(f"{path} is outside this proposal's allowed_paths")

    total = sum(changed.values())
    if total > proposal.max_changed_lines:
        problems.append(f"diff is {total} lines, over the {proposal.max_changed_lines} allowed")

    for shape in _SECRET_SHAPES:
        if shape.search(patch_text):
            # Refused whole rather than scrubbed: whatever produced it needs
            # fixing, and a scrubbed diff hides that.
            problems.append("the diff contains something shaped like a credential")
            break

    return Validation(ok=not problems, problems=problems, evals=list(MANDATORY_EVALS))


def summarise(proposal: ChangeProposal) -> dict[str, Any]:
    """What this proposal is asking for, for the audit row."""
    return {
        "title": proposal.title,
        "change_class": proposal.change_class,
        "allowed_paths": list(proposal.allowed_paths),
        "max_changed_lines": proposal.max_changed_lines,
        "budget_usd": proposal.max_budget_usd,
        "requested_auto_merge": proposal.requests_auto_merge,
        "requested_auto_deploy": proposal.requests_auto_deploy,
    }
