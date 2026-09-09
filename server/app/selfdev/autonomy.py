"""What a change of each class is allowed to do on its own.

ADR 0007's table, as code that runs. Nothing here grants a worker anything — no
worker is wired up — but the decision function exists, is tested, and is what
any future one has to ask.

The rule underneath all of it, and the reason ``self_dev`` is ``NEVER``:

    Jarvis may improve himself. Jarvis may never improve his authority to
    improve himself.

A change that would edit the autonomy table, the gates, CI, auth or the privacy
boundary is not merely denied. It is refused at proposal time by
``proposal.FORBIDDEN_PATHS``, so it never reaches a decision at all — two
independent mechanisms for the one failure that has no recovery.
"""

from __future__ import annotations

from dataclasses import dataclass
from enum import StrEnum

from app.self_knowledge.changes import autonomy_for


class Autonomy(StrEnum):
    """How far a change of this class may go without a person."""

    AUTO = "auto"  # merge and deploy once the gate is green
    REVIEW = "review"  # branch and propose; Brian merges
    HUMAN = "human"  # branch only, and say plainly it needs a decision
    NEVER = "never"  # not attempted at all


# Classes whose changes may merge themselves once every check passes. Kept
# deliberately short: prose and tests. Everything that can change behaviour a
# user notices needs eyes on it.
AUTO_MERGE_CLASSES = frozenset({"docs", "tests"})
# And of those, what may deploy itself. Docs do not need a deploy; a test change
# does not alter the running system. So: nothing, for now, and the field exists
# so that turning it on is a visible decision rather than an oversight.
AUTO_DEPLOY_CLASSES: frozenset[str] = frozenset()


@dataclass(frozen=True)
class Verdict:
    autonomy: Autonomy
    may_merge: bool
    may_deploy: bool
    reason: str


def decide(change_class: str, *, gate_passed: bool) -> Verdict:
    """What this change may do, given its class and whether the gate is green.

    A red gate collapses everything to ``HUMAN``. There is no class whose
    changes are trusted enough to skip the checks, because the checks are the
    only reason any of this is safe.
    """
    level = Autonomy(autonomy_for(change_class))

    if level is Autonomy.NEVER:
        return Verdict(
            level,
            False,
            False,
            "changes to the machinery that changes Jarvis are never self-approved",
        )
    if not gate_passed:
        return Verdict(
            Autonomy.HUMAN,
            False,
            False,
            "the gate did not pass; nothing merges on a red gate",
        )
    if level is Autonomy.AUTO and change_class in AUTO_MERGE_CLASSES:
        return Verdict(
            level,
            True,
            change_class in AUTO_DEPLOY_CLASSES,
            f"{change_class} changes may merge once the gate is green",
        )
    if level is Autonomy.AUTO:
        # Classified auto but not on the merge list: the table and the list
        # disagree, and the safer of the two wins.
        return Verdict(Autonomy.REVIEW, False, False, f"{change_class} is not on the merge list")
    if level is Autonomy.REVIEW:
        return Verdict(level, False, False, f"{change_class} changes need a review before merging")
    return Verdict(Autonomy.HUMAN, False, False, f"{change_class} changes need a human decision")
