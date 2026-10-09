"""The Dell's reader on the golden set: the real path, prompt → model → ``checked()``."""

from __future__ import annotations

import time as clock
from datetime import datetime
from typing import Any

from app.brain.provider import BrainProvider
from app.messages.understand import (
    ROLE,
    MessageReading,
    Slot,
    UnderstandIn,
    _render,
    _when,
    checked,
)
from evals.messages.benchmark import Case, Reading, Score


def body(case: Case, slots: list[dict[str, Any]]) -> UnderstandIn:
    return UnderstandIn(
        conversation=case.chat,
        group=case.group,
        sender=case.sender,
        text=case.text,
        at=case.now,
        now=case.now,
        timetable=[Slot(**s) for s in slots],
        units=sorted({s["code"] for s in slots}),
    )


async def read(
    brain: BrainProvider, case: Case, slots: list[dict[str, Any]], role: str = ROLE
) -> Reading:
    """One line as `understand()` reads it, without its cache, budget or database writes."""
    b = body(case, slots)
    units = {u.upper() for u in b.units}
    start = clock.perf_counter()
    try:
        reading, _usage, _cost = await brain.reason_structured(
            [{"role": "user", "content": _render(b)}], response_model=MessageReading, role=role
        )
    except Exception as exc:  # a failed call is no reading, as on the phone
        print(f"  ! {case.id}: {type(exc).__name__}: {str(exc)[:200]}")
        return Reading(kind=None, seconds=clock.perf_counter() - start)
    out = checked(reading, units, b.timetable, _when(b.now), b.text, "", b.group)
    return Reading(
        kind=out["kind"],
        confidence=float(out["confidence"]),
        unit=out["unit"],
        date=out["date"],
        time=out["time"],
        venue=out["venue"],
        seconds=clock.perf_counter() - start,
    )


def render_markdown(model: str, when: datetime, scores: dict[str, Score], note: str = "") -> str:
    cols = ["n", "kind", "fields", "abstain", "wrong_confident", "p50_s", "p95_s"]
    lines = [
        f"### {model} — {when:%Y-%m-%d %H:%M}",
        "",
        "| split | " + " | ".join(cols) + " |",
        "|---|" + "---|" * len(cols),
    ]
    for split in ("dev", "heldout", "all"):
        row = scores[split].row()
        lines.append(f"| {split} | " + " | ".join(str(row[c]) for c in cols) + " |")
    if note:
        lines += ["", note]
    misses = scores["all"].misses
    if misses:
        lines += (
            ["", "<details><summary>misses</summary>", ""]
            + [f"- {m}" for m in misses]
            + ["", "</details>"]
        )
    return "\n".join(lines) + "\n"
