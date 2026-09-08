"""Signals a tool can raise to steer the executor.

Kept in its own module so both the tool modules and the executor can import it
without a cycle.
"""

from __future__ import annotations


class NeedsConfirmation(Exception):
    """Raised by a tool *before* acting, when these arguments are high-impact.

    Risk tiers describe a tool; this describes a call. Deleting a unit with no
    classes attached is routine and reversible, while deleting one that takes
    six timetable slots with it deserves a question — same tool, different
    consequence.

    The executor turns this into a pending action carrying ``summary`` and
    ``detail``, so the user is asked about the actual consequence rather than
    shown a generic "this operation requires confirmation".
    """

    def __init__(self, summary: str, *, detail: str = "") -> None:
        super().__init__(summary)
        self.summary = summary
        self.detail = detail
