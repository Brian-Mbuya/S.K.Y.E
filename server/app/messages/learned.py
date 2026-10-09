"""His answers to the Dell's readings, read back as examples.

2026-10-09, Brian: "training the p4 model". When the Dell reads a line the phone's rules could not
place, the phone makes a card of it; his Accept or Ignore is the truth about that reading. Those
answers come back here — only for lines the Dell itself read, so nothing reaches the Dell that it
had not already been sent — and every later reading is made with the answers nearest to the new
line in front of the model. In-context learning, not weights: no training run, no new dependency,
and an answer he gave this morning counts this afternoon. An ignored card means the line was
nothing for him to act on, so it teaches "fyi".

The golden set's held-out lines are synthetic and never come from here, so learning from his
answers never tunes on them.
"""

from __future__ import annotations

import re
from datetime import UTC, datetime
from typing import Any, Literal

from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

LABELS_KEY = "llm.understand.labels"
MAX_LABELS = 500
MAX_EXAMPLES = 6

Kind = Literal["confirm", "cancel", "move", "venue", "event", "task", "ask", "fyi", "noise"]

_WORD = re.compile(r"[a-z0-9]{3,}")
_STOP = frozenset(
    "the and for you are this that with have will from your our all not but was its it's".split()
)


class LabelIn(BaseModel):
    """One answer: the line, what the Dell said it was, and whether he took the card."""

    message_id: str = Field(min_length=1, max_length=80)
    text: str = Field(min_length=1, max_length=600)
    chat: str = Field(default="", max_length=120)
    kind: Kind
    accepted: bool
    at: datetime


def _words(text: str) -> set[str]:
    return {w for w in _WORD.findall(text.lower()) if w not in _STOP}


def truth(label: dict[str, Any]) -> str:
    """What the line was: the kind he took, or "fyi" when he ignored the card."""
    return str(label.get("kind")) if label.get("accepted") else "fyi"


def merge(stored: list[dict[str, Any]], incoming: list[LabelIn]) -> list[dict[str, Any]]:
    """The stored answers with [incoming] added; one per message, the newest answer winning."""
    by_id = {str(row.get("message_id")): row for row in stored}
    for label in incoming:
        by_id[label.message_id] = {
            "message_id": label.message_id,
            "text": label.text,
            "chat": label.chat,
            "kind": label.kind,
            "accepted": label.accepted,
            "at": label.at.astimezone(UTC).isoformat(),
        }
    rows = sorted(by_id.values(), key=lambda r: str(r.get("at", "")))
    return rows[-MAX_LABELS:]


def examples(
    labels: list[dict[str, Any]], text: str, k: int = MAX_EXAMPLES
) -> list[tuple[str, str]]:
    """The answers nearest to [text] by shared words, then the newest; (line, kind)."""
    if not labels:
        return []
    mine = _words(text)
    scored = sorted(
        enumerate(labels),
        key=lambda il: (len(mine & _words(str(il[1].get("text", "")))), il[0]),
        reverse=True,
    )
    chosen: list[dict[str, Any]] = []
    for _, row in scored:
        if row.get("text") == text:
            continue  # never its own answer: the line is being read, not looked up
        chosen.append(row)
        if len(chosen) >= k:
            break
    return [(" ".join(str(r.get("text", "")).split())[:160], truth(r)) for r in chosen]


def render(pairs: list[tuple[str, str]]) -> str:
    if not pairs:
        return ""
    lines = "\n".join(f'"{text}" -> {kind}' for text, kind in pairs)
    return f"\n\nHow Brian himself answered earlier lines like this one (message -> kind):\n{lines}"


async def load(session: AsyncSession, user_id: str) -> list[dict[str, Any]]:
    from app.messages.understand import _pref

    row = await _pref(session, user_id, LABELS_KEY)
    value = row.value if row is not None and isinstance(row.value, dict) else {}
    rows = value.get("labels", [])
    return [r for r in rows if isinstance(r, dict)] if isinstance(rows, list) else []


async def store(session: AsyncSession, user_id: str, incoming: list[LabelIn]) -> int:
    """Keep [incoming], idempotent on the message id. Returns how many answers are kept."""
    from app.messages.understand import _put

    rows = merge(await load(session, user_id), incoming)
    await _put(session, user_id, LABELS_KEY, {"labels": rows})
    await session.commit()
    return len(rows)
