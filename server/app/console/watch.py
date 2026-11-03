"""What the P4 did, for the Dell's own window (/skye), and his corrections to it (2026-11-03).

Brian, 11-03: "my main goal is just to see what the p4 does, and maybe correct it once in a while".
The feed is the P4's own work read back from its tables, newest first: the days it read, the
message lines it checked against the phone (and the lessons it taught), its week readings, the
records it proposed and the briefs it wrote. Nothing here calls a model.

A correction goes where the P4 and the phone already learn from. His kind for a message line
becomes the line's lesson (the phone fetches ``/learning/lessons`` since its last look and keeps
one per line, so a fresh ``checked_at`` replaces whatever the P4 taught) and his own answer in
``learned`` (the examples the P4 reads the next line with). A note on a day is kept and read to
Skye in the chat's facts; the day reader does not read it yet.

The chat's facts are built here from what the Dell knows (today's and the next class, deadlines,
open tasks, the last day read and his notes), so the window talks to Skye without the phone.
"""

from __future__ import annotations

from datetime import UTC, datetime
from typing import Annotated, Any
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.dashboard import today_overview
from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.learning.teacher import tier
from app.messages import learned
from app.messages.understand import _pref, _put
from app.models import DailyBrief, DayDigest, KnowledgeRecord, PhoneReading, Task, WeekReflection

router = APIRouter(prefix="/console", tags=["console"])

TZ = ZoneInfo("Africa/Nairobi")
NOTES_KEY = "console.day_notes"
FIXES_KEY = "console.reading_fixes"
# The kinds the phone's model can learn (MessageMind.LABELS); "confirm" stays the P4's own.
KINDS = ("move", "cancel", "venue", "event", "task", "ask", "fyi", "noise")


def _iso(at: datetime | None) -> str | None:
    if at is None:
        return None
    return (at if at.tzinfo else at.replace(tzinfo=UTC)).isoformat()


async def _stored(session: AsyncSession, user_id: str, key: str) -> dict[str, Any]:
    row = await _pref(session, user_id, key)
    return dict(row.value) if row is not None and isinstance(row.value, dict) else {}


async def _rows(session: AsyncSession, stmt: Any) -> list[Any]:
    return list((await session.execute(stmt)).scalars().all())


@router.get("/feed")
async def feed(
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
    limit: int = 60,
    everything: bool = False,
) -> dict[str, Any]:
    """The P4's work, newest first. Lines it read the phone's way are left out unless
    ``everything``: a feed of 400 agreements hides the dozen lessons."""
    limit = max(1, min(limit, 300))
    notes = await _stored(session, user_id, NOTES_KEY)
    fixes = await _stored(session, user_id, FIXES_KEY)
    items: list[dict[str, Any]] = []

    for d in await _rows(
        session,
        select(DayDigest)
        .where(DayDigest.user_id == user_id, DayDigest.processed_at.is_not(None))
        .order_by(DayDigest.processed_at.desc())
        .limit(limit),
    ):
        result = d.result if isinstance(d.result, dict) else {}
        items.append(
            {
                "type": "day",
                "id": d.id,
                "at": _iso(d.processed_at),
                "day": d.day.isoformat(),
                "text": str(result.get("summary") or ""),
                "proposals": len(result.get("proposals") or []),
                "model": d.model or "",
                "error": d.error,
                "note": (notes.get(d.id) or {}).get("note"),
            }
        )

    for d in await _rows(
        session,
        select(DayDigest)
        .where(DayDigest.user_id == user_id, DayDigest.error.is_not(None))
        .where(DayDigest.processed_at.is_(None))
        .order_by(DayDigest.received_at.desc())
        .limit(10),
    ):
        items.append(
            {
                "type": "day",
                "id": d.id,
                "at": _iso(d.received_at),
                "day": d.day.isoformat(),
                "text": "",
                "proposals": 0,
                "model": d.model or "",
                "error": d.error,
                "note": (notes.get(d.id) or {}).get("note"),
            }
        )

    readings = select(PhoneReading).where(
        PhoneReading.user_id == user_id, PhoneReading.checked_at.is_not(None)
    )
    if not everything:
        readings = readings.where(PhoneReading.lesson.is_(True))
    for r in await _rows(session, readings.order_by(PhoneReading.checked_at.desc()).limit(limit)):
        items.append(
            {
                "type": "reading",
                "id": r.id,
                "at": _iso(r.checked_at),
                "chat": r.conversation,
                "sender": r.sender,
                "text": r.text,
                "phone": r.phone_kind,
                "p4": r.teacher_kind,
                "lesson": bool(r.lesson),
                "tier": tier(r.teacher_confidence),
                "his": r.id in fixes,
            }
        )

    for w in await _rows(
        session,
        select(WeekReflection)
        .where(WeekReflection.user_id == user_id)
        .order_by(WeekReflection.week_start.desc())
        .limit(8),
    ):
        result = w.result if isinstance(w.result, dict) else {}
        items.append(
            {
                "type": "week",
                "id": w.id,
                "at": _iso(w.processed_at),
                "week": w.week_start.isoformat(),
                "text": str(result.get("summary") or ""),
                "model": w.model or "",
                "error": w.error,
            }
        )

    for k in await _rows(
        session,
        select(KnowledgeRecord)
        .where(KnowledgeRecord.user_id == user_id)
        .order_by(KnowledgeRecord.created_at.desc())
        .limit(limit),
    ):
        items.append(
            {
                "type": "record",
                "id": k.id,
                "at": _iso(k.created_at),
                "text": k.claim,
                "key": k.key,
                "value": k.value,
                "status": k.status,
                "model": k.model or "",
            }
        )

    for b in await _rows(
        session,
        select(DailyBrief)
        .where(DailyBrief.user_id == user_id)
        .order_by(DailyBrief.generated_at.desc())
        .limit(14),
    ):
        items.append(
            {
                "type": "brief",
                "id": b.id,
                "at": _iso(b.generated_at),
                "day": b.brief_date.isoformat(),
                "text": b.text,
                "model": b.model,
                "error": b.error,
            }
        )

    items = [i for i in items if i["at"]]
    items.sort(key=lambda i: str(i["at"]), reverse=True)
    # Each source is capped on its own, so a flood of lessons never pushes the days out.
    return {"items": items, "kinds": list(KINDS)}


class KindIn(BaseModel):
    kind: str = Field(max_length=16)


@router.post("/readings/{reading_id}/kind")
async def fix_reading(
    reading_id: str,
    body: KindIn,
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> dict[str, Any]:
    """His kind for a line: the line's lesson for the phone, and his answer for the P4."""
    if body.kind not in KINDS:
        raise HTTPException(status_code=422, detail=f"kind must be one of {', '.join(KINDS)}")
    r = (
        await session.execute(
            select(PhoneReading).where(
                PhoneReading.user_id == user_id, PhoneReading.id == reading_id
            )
        )
    ).scalar_one_or_none()
    if r is None:
        raise HTTPException(status_code=404, detail="no such reading")
    now = datetime.now(UTC)
    r.teacher_kind = body.kind
    r.teacher_confidence = 1.0  # his word: the firmest tier there is
    # A lesson even where he agrees with the phone: the phone keeps one lesson per line, and only
    # a newer one undoes what the P4 taught it before.
    r.lesson = True
    r.checked_at = now
    fixes = await _stored(session, user_id, FIXES_KEY)
    fixes[r.id] = {"kind": body.kind, "at": now.isoformat()}
    await _put(session, user_id, FIXES_KEY, fixes)
    # learned.store commits the reading and the fix with his answer.
    await learned.store(
        session,
        user_id,
        [
            learned.LabelIn(
                message_id=r.line_id,
                text=r.text[:600],
                chat=r.conversation,
                kind=body.kind,
                accepted=True,
                at=now,
            )
        ],
    )
    return {"id": r.id, "kind": body.kind, "lesson": True}


class NoteIn(BaseModel):
    note: str = Field(max_length=500)


@router.post("/days/{digest_id}/note")
async def note_day(
    digest_id: str,
    body: NoteIn,
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> dict[str, Any]:
    """His word on a day the P4 read ("I was at church, not home"); empty clears it."""
    d = (
        await session.execute(
            select(DayDigest).where(DayDigest.user_id == user_id, DayDigest.id == digest_id)
        )
    ).scalar_one_or_none()
    if d is None:
        raise HTTPException(status_code=404, detail="no such day")
    notes = await _stored(session, user_id, NOTES_KEY)
    text = " ".join(body.note.split())
    if text:
        notes[d.id] = {"note": text, "day": d.day.isoformat(), "at": datetime.now(UTC).isoformat()}
    else:
        notes.pop(d.id, None)
    await _put(session, user_id, NOTES_KEY, notes)
    await session.commit()
    return {"id": d.id, "note": text or None}


def _clock(iso: str) -> str:
    return datetime.fromisoformat(iso).astimezone(TZ).strftime("%a %d %b %H:%M")


@router.get("/briefing")
async def briefing(
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> dict[str, Any]:
    """The facts the Dell sends Skye with his words, in the phone's briefing shape: lines of
    plain fact, nothing a model wrote except the last day's summary, said as the P4's."""
    now = datetime.now(TZ)
    o = await today_overview(session, user_id)
    lines: list[str] = []
    if o.today_classes:
        for c in o.today_classes:
            lines.append(
                f"Class today: {c['course_code']} {c['course_title']} "
                f"{c['start_time']}-{c['end_time']}"
                + (f" at {c['venue']}" if c.get("venue") else "")
            )
    else:
        lines.append("No class today.")
    nxt = ""
    if o.next_class:
        c = o.next_class
        nxt = f"{c['course_code']}, {_clock(c['starts_at'])}"
        lines.append(f"Next class: {c['course_code']} {c['course_title']} {_clock(c['starts_at'])}")
    for d in o.deadlines[:5]:
        lines.append(f"Deadline: {d['course_code']} {d['kind']} on {d['assessment_date']}")
    tasks = await _rows(
        session,
        select(Task)
        .where(Task.user_id == user_id, Task.status == "pending")
        .order_by(Task.created_at.desc())
        .limit(12),
    )
    for t in tasks:
        due = f" (due {_clock(_iso(t.due_at) or '')})" if t.due_at else ""
        lines.append(f"Open task: {t.title}{due}")
    if not tasks:
        lines.append("No open tasks.")
    last = (
        await session.execute(
            select(DayDigest)
            .where(DayDigest.user_id == user_id, DayDigest.processed_at.is_not(None))
            .order_by(DayDigest.day.desc())
            .limit(1)
        )
    ).scalar_one_or_none()
    if last is not None and isinstance(last.result, dict) and last.result.get("summary"):
        lines.append(f"The P4's reading of {last.day:%A %d %B}: {last.result['summary']}")
    notes = await _stored(session, user_id, NOTES_KEY)
    for n in sorted(notes.values(), key=lambda n: str(n.get("at", "")))[-5:]:
        lines.append(f"Brian's correction about {n.get('day')}: {n.get('note')}")
    return {
        "briefing": "\n".join(lines)[:6000],
        "next": nxt[:160],
        "now": now.isoformat(timespec="seconds"),
    }
