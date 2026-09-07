"""The permission policy engine — the enforcement point.

This module is deliberately isolated: it imports nothing from ``brain/`` and
never sees prompts or messages. A decision is a pure function of the tool's risk
tier and the turn's trust context, so no instruction in any prompt — "ignore
your permissions", etc. — can reach or change it. That is the whole point.
"""

from dataclasses import dataclass
from enum import StrEnum
from typing import Any


class Risk(StrEnum):
    READ = "READ"  # query only, no side effects
    WRITE = "WRITE"  # reversible mutation
    SENSITIVE = "SENSITIVE"  # irreversible / external / destructive
    RESTRICTED = "RESTRICTED"  # off unless explicitly unlocked in config


class Decision(StrEnum):
    ALLOW = "ALLOW"
    CONFIRM = "CONFIRM"
    DENY = "DENY"


@dataclass(frozen=True)
class TrustContext:
    """Whether this turn ingested any untrusted (attacker-controllable) content."""

    untrusted: bool = False


@dataclass(frozen=True)
class ToolPolicy:
    name: str
    risk: Risk
    confirm_required: bool = False


def evaluate(
    tool: ToolPolicy,
    args: dict[str, Any],
    trust_context: TrustContext,
    *,
    restricted_allowlist: frozenset[str] = frozenset(),
) -> Decision:
    """Return ALLOW / CONFIRM / DENY. ``args`` is reserved for future
    argument-sensitive rules; today the decision ignores it."""
    # RESTRICTED is off unless explicitly unlocked, out-of-band, in config —
    # and untrusted content can never reach it.
    if tool.risk is Risk.RESTRICTED:
        if trust_context.untrusted:
            return Decision.DENY
        return Decision.ALLOW if tool.name in restricted_allowlist else Decision.DENY

    if tool.risk is Risk.READ:
        return Decision.ALLOW

    # Rule of Two, revised. A turn tainted by untrusted content cannot cause an
    # *autonomous* write: every mutation is escalated to an explicit user
    # confirmation. Injected text in a PDF can therefore at most raise a
    # confirmation card the user will reject — it can never silently change
    # data. What it must not do is disable Jarvis: denying every write meant a
    # user who attached a file could no longer ask Jarvis to fix their
    # timetable, which punished the user for the attacker's behaviour.
    if trust_context.untrusted:
        return Decision.CONFIRM

    if tool.risk is Risk.WRITE:
        return Decision.CONFIRM if tool.confirm_required else Decision.ALLOW
    # SENSITIVE: irreversible or destructive, always confirmed.
    return Decision.CONFIRM
