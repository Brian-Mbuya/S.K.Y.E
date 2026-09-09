"""What the user is looking at, as identifiers rather than as a screenshot.

Jarvis lives inside the app now, reachable from a unit, a question, a planner
block. Asking "why is this wrong?" while looking at COSC 464 → RSA → 2024 →
Question 3 should not require restating any of that — the app already knows, and
making the user say it out loud is the thing an assistant embedded in a screen
exists to remove.

**Identifiers only, enforced here rather than requested politely.** The client
sends ids; Jarvis resolves them through the tools it already has. The
alternative — pasting the visible document, the question text, the surrounding
list — would put an unbounded, unreviewed slice of the screen into every prompt,
and the boundary would live in whichever client happened to be sending.

``extra="forbid"`` is the same rule the context bus settled on in 7D: a payload
carrying something it should not is **rejected whole**, not quietly stripped.
Stripping teaches the client that sending it is fine, and the one time the
stripper has a gap the content is in a prompt for ever.
"""

from __future__ import annotations

import json

from pydantic import BaseModel, ConfigDict, Field

# Long enough for a UUID and nothing else. A field this size cannot smuggle a
# paragraph of a document through as an "id".
_ID = 64
_LABEL = 48


class ScreenContext(BaseModel):
    """Where the user is, in ids. Anything not named here is refused."""

    model_config = ConfigDict(extra="forbid")

    # A short slug — "unit_detail", "question", "planner_block". Not prose.
    screen: str = Field(max_length=40)

    unit_id: str | None = Field(default=None, max_length=_ID)
    # The human-readable code ("COSC 464") so a reply can name the unit without
    # a lookup. Bounded hard: it is a label, and a label is not a paragraph.
    unit_code: str | None = Field(default=None, max_length=_LABEL)
    topic_id: str | None = Field(default=None, max_length=_ID)
    document_id: str | None = Field(default=None, max_length=_ID)
    question_id: str | None = Field(default=None, max_length=_ID)
    planner_block_id: str | None = Field(default=None, max_length=_ID)
    selected_item_id: str | None = Field(default=None, max_length=_ID)


def screen_context_line(context: ScreenContext | None) -> str:
    """One JSON line for the system prompt, or nothing at all.

    Absent rather than empty when there is no context: a line reading
    ``{"screen": null}`` invites the model to reason about why it is null.
    """
    if context is None:
        return ""
    payload = {k: v for k, v in context.model_dump().items() if v is not None}
    if not payload:
        return ""
    return "Screen the user is looking at: " + json.dumps(payload, sort_keys=True)
