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

The chat's facts are built here from what the Dell knows (classes the group announced, deadlines,
open tasks, the last day read and his notes), so the window talks to Skye without the phone. Classes
follow the phone's rule (``brain/Announced``, Brian 11-04: "the timetable is usually just for
formalities, whatsapp is what we use"): a slot is a class only on a day the class group confirmed
it. The Dell hears those confirmations when the phone backs up its events, about once a day, so the
facts also carry the group's latest lines the phone sent here for a second reading.
"""

from __future__ import annotations

import re
from datetime import UTC, date, datetime, timedelta
from typing import Annotated, Any
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel, Field
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.dashboard import today_overview
from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.learning import portrait, selfexam
from app.learning.teacher import tier
from app.messages import learned
from app.messages.understand import _pref, _put
from app.models import (
    Course,
    DailyBrief,
    DayDigest,
    KnowledgeRecord,
    PhoneReading,
    Task,
    TimetableEvent,
    WeekReflection,
)

router = APIRouter(prefix="/console", tags=["console"])

TZ = ZoneInfo("Africa/Nairobi")
NOTES_KEY = "console.day_notes"
FIXES_KEY = "console.reading_fixes"
# The kinds the phone's model can learn (MessageMind.LABELS); "confirm" stays the P4's own.
KINDS = ("move", "cancel", "venue", "event", "task", "ask", "fyi", "noise")
EVENTS_KEY = "phone_memory:events"
GROUP_LINES = 6
GROUP_HOURS = 48
# A login someone posted in the group is not a fact for the model to repeat (Brian, 11-04).
LOGIN_WORDS = re.compile(
    r"pass ?word|passcode|nenosiri|credentials?|\b(?:pin|otp|login|log ?in)\b", re.IGNORECASE
)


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


def heard(events: Any, today: date, now_ms: int) -> list[tuple[date, str]]:
    """The class days the group confirmed in the last week, from today on: (date, unit)."""
    found: set[tuple[date, str]] = set()
    for e in events if isinstance(events, list) else []:
        if not isinstance(e, dict) or e.get("type") != "ClassConfirmed":
            continue
        if int(e.get("at") or 0) < now_ms - 7 * 86_400_000:
            continue
        bits = str(e.get("ref") or "").split(":")
        if len(bits) != 3 or bits[0].lower() != "class":
            continue
        try:
            day = date.fromisoformat(bits[2])
        except ValueError:
            continue
        if day >= today:
            found.add((day, bits[1]))
    return sorted(found)


async def _announced(
    session: AsyncSession, user_id: str, now: datetime
) -> tuple[list[str], str, str | None]:
    """The lines for the classes the group announced, what's next, and when the phone last spoke."""
    stored = await _stored(session, user_id, EVENTS_KEY)
    days = heard(stored.get("data"), now.date(), int(now.timestamp() * 1000))
    slots = (
        await session.execute(
            select(TimetableEvent, Course)
            .join(Course, TimetableEvent.course_id == Course.id)
            .where(Course.user_id == user_id)
        )
    ).all()
    lines: list[str] = []
    nxt = ""
    for day, unit in days:
        slot = next(
            (
                (ev, c)
                for ev, c in slots
                if c.code.upper() == unit.upper() and ev.weekday == day.weekday()
            ),
            None,
        )
        when = f"{day:%a %d %b}"
        if slot is None:
            lines.append(f"Class announced in the class group: {unit} on {when}")
            nxt = nxt or f"{unit}, {when}"
            continue
        ev, c = slot
        hours = f"{ev.start_time:%H:%M}-{ev.end_time:%H:%M}"
        room = f" at {ev.venue}" if ev.venue else ""
        lines.append(
            f"Class announced in the class group: {unit} {c.title} on {when} {hours}{room}"
        )
        nxt = nxt or f"{unit}, {when} {ev.start_time:%H:%M}"
    if not lines:
        lines.append("No class has been announced in the class group for today or the coming days.")
    return lines, nxt, stored.get("saved_at")


async def _group_lines(session: AsyncSession, user_id: str, now: datetime) -> list[str]:
    """What the class group said lately, as it was said: only the lines the phone sent here."""
    rows = await _rows(
        session,
        select(PhoneReading)
        .where(
            PhoneReading.user_id == user_id,
            func.lower(PhoneReading.conversation).like("%eb1%cs%23%"),
        )
        .order_by(PhoneReading.said_at.desc())
        .limit(GROUP_LINES),
    )
    lines: list[str] = []
    for r in reversed(rows):
        try:
            said = datetime.fromisoformat(r.said_at)
        except ValueError:
            continue
        if said.tzinfo is None or now - said > timedelta(hours=GROUP_HOURS):
            continue
        if LOGIN_WORDS.search(r.text):
            continue
        words = " ".join(r.text.split())[:160]
        lines.append(f"Class group said ({said.astimezone(TZ):%a %d %b %H:%M}): {words}")
    return lines


@router.get("/briefing")
async def briefing(
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> dict[str, Any]:
    """The facts the Dell sends Skye with his words, in the phone's briefing shape: lines of
    plain fact, nothing a model wrote except the last day's summary, said as the P4's."""
    now = datetime.now(TZ)
    o = await today_overview(session, user_id)
    lines = ["His classes are decided in the WhatsApp class group EB1/CS/23, not by a timetable."]
    announced, nxt, heard_at = await _announced(session, user_id, now)
    lines.extend(announced)
    if heard_at:
        lines.append(f"The phone last sent its class news at {_clock(heard_at)}.")
    lines.extend(await _group_lines(session, user_id, now))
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


@router.get("/self")
async def her_own_view(
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> dict[str, Any]:
    """What she knows about him, and how her own exam went."""
    return {
        "claims": await portrait.claims(session, user_id),
        "facts": await portrait.facts(session, user_id),
        "exam": await selfexam.latest(session, user_id),
        "min_seen": selfexam.MIN_SEEN,
        "bar": selfexam.TEACH_BAR,
    }


@router.post("/claims/{claim_id}/wrong")
async def claim_is_wrong(
    claim_id: str,
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> dict[str, Any]:
    """He says this is wrong: she stops saying it."""
    await portrait.mark_wrong(session, user_id, claim_id)
    return {"id": claim_id, "wrong": True}
