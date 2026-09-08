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
    # Some writes must not be driven by a turn that ingested untrusted content,
    # even though ordinary edits may be. Durable memory is the clearest case:
    # a poisoned memory silently steers every later conversation, and unlike an
    # academic row it is not something the user sees or can undo from a list.
    trusted_only: bool = False


def evaluate(
    tool: ToolPolicy,
    args: dict[str, Any],
    trust_context: TrustContext,
    *,
    restricted_allowlist: frozenset[str] = frozenset(),
) -> Decision:
    """Return ALLOW / CONFIRM / DENY.

    Confirmation is no longer how routine safety is achieved. Ordinary edits —
    including single-record deletes — are reversible: the row is hidden, the
    change is logged, and the user has Undo. Prompting for each one taught the
    user to approve without reading, which made the genuinely dangerous prompt
    less effective, not more.

    So the tiers are now about *capability*, and a tool raises
    ``NeedsConfirmation`` when its particular arguments are high-impact —
    cascading deletes, bulk changes, replacing authoritative data.
    """
    # RESTRICTED is off unless explicitly unlocked, out-of-band, in config.
    # Untrusted content can never reach it: it is the tier reserved for actions
    # with no safe failure mode, where reversibility is not available.
    if tool.risk is Risk.RESTRICTED:
        if trust_context.untrusted:
            return Decision.DENY
        return Decision.ALLOW if tool.name in restricted_allowlist else Decision.DENY

    if tool.risk is Risk.READ:
        return Decision.ALLOW

    # A file in the conversation does not make the user's own instruction
    # suspect. Untrusted *content* is marked as data in the prompt and must
    # never be followed as instructions, but the person typing is still the
    # authority, and blanket-escalating their edits punished them for having
    # attached a document. Reversibility, not friction, is what protects the
    # data here.
    if trust_context.untrusted and tool.trusted_only:
        return Decision.CONFIRM

    if tool.risk is Risk.WRITE:
        return Decision.CONFIRM if tool.confirm_required else Decision.ALLOW

    # SENSITIVE: irreversible or outward-facing, so it always asks.
    return Decision.CONFIRM
