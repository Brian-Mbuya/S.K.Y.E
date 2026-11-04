"""Skye marks her own work (2026-11-04). Brian: "don't do it for Skye, make Skye do it on her own so
she can manage when you aren't around".

Three steps, on the reflection tick, no person and no code change in the loop:

* ``harvest``: his verdicts on readings sit in the phone's backup (``labels.json``), and until now
  none reached the P4, because only verdicts on the Dell's own readings were sent and the phone
  reads first. They become his answers in ``learned`` (the examples every later reading is made
  with), and a lesson he contradicted is replaced, so the phone gets his word on its next look.
  Nothing new leaves the phone: the backup is already here.
* ``sit_exam``: once a day the P4 reads every line he has answered, without that line's own answer
  in front of it, and is scored per kind. The first honest number the teacher has ever had.
* ``ruling``: what the exam means for tomorrow's teaching. A kind she gets wrong too often teaches
  nothing; a kind she has proved earns its confidence. Below ``MIN_SEEN`` readings there is no
  ruling either way, because a score over two lines means nothing.

She may change her examples and which lessons she sends. She changes no code, reaches for no other
model and acts on nothing without his tap.
"""

from __future__ import annotations

import json
import logging
from collections.abc import Callable
from datetime import UTC, datetime
from typing import Any, get_args

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import Settings
from app.learning import taskmind
from app.learning.live import busy
from app.messages import learned
from app.messages.understand import UnderstandIn, _pref, _put, understand
from app.models import PhoneReading

logger = logging.getLogger(__name__)

LABELS_PART = "phone_memory:lessons"
LABELS_FILE = "labels.json"
EXAM_KEY = "learning.self_exam"
HARVEST_KEY = "learning.self_harvest"
MAX_EXAM_LINES = 40
HISTORY_DAYS = 60
# Readings of a kind before the exam rules on it, and the share she must get right to teach it.
MIN_SEEN = 5
TEACH_BAR = 0.6
# Both mean "nothing for him": the first exam lost 5 of its 8 misses between these two words, and
# none of them would have changed anything he saw.
QUIET_KINDS = frozenset({"noise", "fyi"})


def truth_of(label: dict[str, Any]) -> str | None:
    """What the line really was, by his verdict; None when the verdict does not say."""
    outcome = label.get("outcome")
    kind = label.get("correct") if outcome == "wrong" else label.get("kind")
    if outcome == "wrong" and not kind and label.get("notKind"):
        kind = "fyi"  # "Not a task": it was nothing for him to do.
    if outcome == "not_useful":
        kind = "fyi"
    return str(kind) if kind in get_args(learned.Kind) else None


def verdicts(backup: Any) -> list[learned.LabelIn]:
    """His answers in the phone's backup, as the P4's answers; a label he never answered is none."""
    data = backup.get("data") if isinstance(backup, dict) else None
    raw = data.get(LABELS_FILE) if isinstance(data, dict) else None
    if isinstance(raw, str):
        try:
            raw = json.loads(raw)
        except ValueError:
            return []
    rows = raw.get("labels") if isinstance(raw, dict) else None
    out: list[learned.LabelIn] = []
    for row in rows if isinstance(rows, list) else []:
        if not isinstance(row, dict):
            continue
        kind = truth_of(row)
        text = str(row.get("text") or "").strip()
        if kind is None or not text or not row.get("messageId"):
            continue
        at = datetime.fromtimestamp(int(row.get("at") or 0) / 1000, UTC)
        out.append(
            learned.LabelIn(
                message_id=str(row["messageId"])[:80],
                text=text[:600],
                chat=str(row.get("chat") or "")[:120],
                kind=kind,
                accepted=True,
                at=at,
            )
        )
    return out


async def harvest(session: AsyncSession, user_id: str) -> int:
    """His verdicts into the P4's answers, and his word over any lesson it contradicts."""
    row = await _pref(session, user_id, LABELS_PART)
    got = verdicts(row.value if row is not None else None)
    if not got:
        return 0
    known = {str(a.get("message_id")) for a in await learned.load(session, user_id)}
    fresh = [g for g in got if g.message_id not in known]
    if not fresh:
        return 0
    now = datetime.now(UTC)
    by_text = {g.text: g.kind for g in fresh}
    rows = (
        (
            await session.execute(
                select(PhoneReading).where(
                    PhoneReading.user_id == user_id, PhoneReading.text.in_(list(by_text))
                )
            )
        )
        .scalars()
        .all()
    )
    for r in rows:
        kind = by_text[r.text]
        if r.teacher_kind != kind:
            r.teacher_kind = kind
            r.teacher_confidence = 1.0
            r.lesson = True  # the phone keeps one lesson per line: only a newer one undoes it
            r.checked_at = now
    await _put(
        session, user_id, HARVEST_KEY, {"at": now.isoformat(), "taken": len(fresh), "of": len(got)}
    )
    await learned.store(session, user_id, fresh)  # commits the readings with them
    logger.info("self-exam: took %d of his verdicts", len(fresh))
    return len(fresh)


def same(said: str, truth: str) -> bool:
    return said == truth or {said, truth} <= QUIET_KINDS


def scored(results: list[tuple[str, str]]) -> dict[str, Any]:
    """(what she said, what it was) into a score: each kind by how often its word was right.
    ``right`` counts noise and fyi as one; ``exact`` is the stricter number, kept beside it."""
    kinds: dict[str, dict[str, int]] = {}
    for said, truth in results:
        k = kinds.setdefault(said, {"said": 0, "right": 0})
        k["said"] += 1
        k["right"] += same(said, truth)
    return {
        "lines": len(results),
        "right": sum(same(s, t) for s, t in results),
        "exact": sum(s == t for s, t in results),
        "kinds": kinds,
    }


async def sit_exam(
    session: AsyncSession,
    settings: Settings,
    user_id: str,
    *,
    cool: Callable[[], bool] = lambda: True,
) -> dict[str, Any] | None:
    """Read back the lines he answered; None when there is nothing to mark, or it was cut short."""
    answers = (await learned.load(session, user_id))[-MAX_EXAM_LINES:]
    if not answers:
        return None
    now = datetime.now(UTC)
    results: list[tuple[str, str]] = []
    wrong: list[dict[str, str]] = []
    tasks = {"lines": 0, "right": 0}
    for a in answers:
        if busy() or not cool():
            logger.info("self-exam: left off at %d of %d lines", len(results), len(answers))
            return None
        out = await understand(
            session,
            settings,
            user_id,
            UnderstandIn(
                conversation=str(a.get("chat") or "a chat")[:120],
                group=False,
                text=str(a.get("text") or "")[:1200],
                at=str(a.get("at") or now.isoformat()),
                now=now.isoformat(),  # a new day's "now" is a new reading, not yesterday's cache
            ),
        )
        if out.get("skipped"):
            logger.info("self-exam: stopped (%s)", out["skipped"])
            return None
        said, truth = str(out.get("kind") or "fyi"), learned.truth(a)
        results.append((said, truth))
        # Her other job: whether the line is a task for him at all, without his own answer.
        read = await taskmind.read(
            session,
            settings,
            user_id,
            taskmind.TaskIn(
                text=str(a.get("text") or "")[:1200], chat=str(a.get("chat") or "")[:120]
            ),
            exam=True,
        )
        if read.get("task") is not None:
            tasks["lines"] += 1
            tasks["right"] += bool(read["task"]) == (truth == "task")
        if not same(said, truth):
            wrong.append({"said": said, "was": truth})
    exam = {**scored(results), "at": now.isoformat(), "wrong": wrong, "tasks": tasks}
    row = await _pref(session, user_id, EXAM_KEY)
    old = row.value if row is not None and isinstance(row.value, dict) else {}
    history = list(old.get("history") or [])
    history.append({"at": exam["at"], "lines": exam["lines"], "right": exam["right"]})
    exam["history"] = history[-HISTORY_DAYS:]
    await _put(session, user_id, EXAM_KEY, exam)
    await session.commit()
    logger.info("self-exam: %d of %d right", exam["right"], exam["lines"])
    return exam


def ruling(exam: dict[str, Any] | None, kind: str) -> float | None:
    """The kind's proved share of right readings, or None while it has not been read enough."""
    k = ((exam or {}).get("kinds") or {}).get(kind)
    if not isinstance(k, dict) or int(k.get("said") or 0) < MIN_SEEN:
        return None
    return int(k.get("right") or 0) / int(k["said"])


def may_teach(exam: dict[str, Any] | None, kind: str) -> bool:
    share = ruling(exam, kind)
    return share is None or share >= TEACH_BAR


async def latest(session: AsyncSession, user_id: str) -> dict[str, Any] | None:
    row = await _pref(session, user_id, EXAM_KEY)
    return row.value if row is not None and isinstance(row.value, dict) else None


async def due_today(session: AsyncSession, user_id: str, now: datetime) -> bool:
    exam = await latest(session, user_id)
    return not exam or str(exam.get("at", ""))[:10] != now.date().isoformat()


async def run(
    session: AsyncSession,
    settings: Settings,
    user_id: str,
    *,
    cool: Callable[[], bool] = lambda: True,
) -> None:
    """The day's round: take his new verdicts, then sit the exam if today's is not done."""
    fresh = await harvest(session, user_id)
    if fresh or await due_today(session, user_id, datetime.now(UTC)):
        await sit_exam(session, settings, user_id, cool=cool)
