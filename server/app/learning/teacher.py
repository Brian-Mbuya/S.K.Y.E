"""The P4 as the phone model's teacher (15 Oct, Brian: "the p4 reads the messages … created by the
local model tries to correct them or make the phone model learn whats what").

The phone's small model labels the lines its rules could not place; it sends each of those
readings here through its outbox (``POST /learning/phone-readings``). On the reflection tick,
while the card is cool and nothing live is waiting, the P4 reads each line again through the
Dell's own reader (``understand``: the 4B, his past answers as examples, and ``checked()``,
which keeps a kind only when the line backs it). Where the Dell's backed reading differs from
the phone's, the line becomes a lesson. The phone fetches lessons (``GET /learning/lessons``)
and shows the nearest ones to its model as examples, so the next similar line is read right. The
phone model's weights are never retrained (training on the P4 isn't realistic); a lesson is an
example, and anything about him stays a question until he answers.

The P4 reads each line as the phone did (22 Oct, the review Brian brought: "the P4 can teach the
phone a bad lesson"): with the chat's earlier lines, his units and his timetable, and with "now" at
the moment the message was sent, so "tomorrow" in a line checked a day late is still the day after
it was said. A class reading with no units or no timetable to check it against is no lesson: the
P4 would only be guessing, and checked() turns an unplaceable class change into fyi.
"""

from __future__ import annotations

import logging
from datetime import UTC, datetime, timedelta
from typing import Annotated, Any

from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.config import Settings
from app.db import get_session
from app.learning import selfexam
from app.messages.understand import Line, Slot, UnderstandIn, understand
from app.models import ContextEvent, Course, PhoneReading, TimetableEvent

logger = logging.getLogger(__name__)
router = APIRouter(prefix="/learning", tags=["learning"])

# A Dell reading is a correction only when checked() backed it (an unbacked kind stays at 0.3).
TEACH_AT = 0.4
# Teacher v2 (roadmap M5): his own answer is gold (kept on the phone); a reading the code's checks
# back this firmly is a candidate the phone may learn from; below it, silver: only worth asking him.
CANDIDATE_AT = 0.6


def tier(confidence: float | None) -> str:
    """How far the P4 may be trusted on a line: candidate, or silver (only worth asking)."""
    return "candidate" if (confidence or 0.0) >= CANDIDATE_AT else "silver"


MAX_ATTEMPTS = 2

# Kinds about one of his classes: only a lesson when the P4 could check them against his week.
CLASS_KINDS = frozenset({"confirm", "cancel", "move", "venue"})
# The chat's earlier lines the P4 reads with a line: how many, and from how far back.
HISTORY_LINES = 4
HISTORY_HOURS = 6


class PhoneReadingIn(BaseModel):
    line_id: str = Field(max_length=40)
    conversation: str = Field(max_length=120)
    group: bool = True
    sender: str | None = Field(default=None, max_length=80)
    text: str = Field(max_length=1200)
    at: str = Field(max_length=40)
    kind: str = Field(max_length=16)


@router.post("/phone-readings")
async def put_readings(
    body: list[PhoneReadingIn],
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> dict[str, int]:
    """Keep the phone model's readings for the P4 to check. Idempotent on the line's id."""
    have = set(
        (
            await session.execute(
                select(PhoneReading.line_id).where(
                    PhoneReading.user_id == user_id,
                    PhoneReading.line_id.in_([r.line_id for r in body] or [""]),
                )
            )
        )
        .scalars()
        .all()
    )
    stored = 0
    for r in body[:100]:
        if r.line_id in have:
            continue
        have.add(r.line_id)
        session.add(
            PhoneReading(
                user_id=user_id,
                line_id=r.line_id,
                conversation=r.conversation,
                is_group=r.group,
                sender=r.sender,
                text=r.text,
                said_at=r.at,
                phone_kind=r.kind.lower(),
                attempts=0,
            )
        )
        stored += 1
    await session.commit()
    return {"stored": stored}


def lesson(
    phone_kind: str, teacher_kind: str, confidence: float, *, knows_his_week: bool = True
) -> bool:
    """A correction worth teaching: the Dell's backed reading names another kind.

    Not when either reading is about a class and the P4 had no units or timetable to check it by.
    """
    if not knows_his_week and CLASS_KINDS & {phone_kind.lower(), teacher_kind.lower()}:
        return False
    # Moving a line between "noise" and "fyi" taught nothing (151 of the first 257, 11-04).
    if {phone_kind.lower(), teacher_kind.lower()} <= selfexam.QUIET_KINDS:
        return False
    return confidence >= TEACH_AT and teacher_kind.lower() != phone_kind.lower()


def said_at(raw: str) -> datetime | None:
    """When the message was sent, as the phone gave it; None when it can't be read."""
    try:
        at = datetime.fromisoformat(raw)
    except ValueError:
        return None
    return at if at.tzinfo else at.replace(tzinfo=UTC)


async def week_of(session: AsyncSession, user_id: str) -> tuple[list[str], list[Slot]]:
    """His units and his weekly classes, as the phone's own reader is given them."""
    courses = (
        (
            await session.execute(
                select(Course).where(Course.user_id == user_id, Course.deleted_at.is_(None))
            )
        )
        .scalars()
        .all()
    )
    codes = {c.id: c.code for c in courses}
    events = (
        (
            await session.execute(
                select(TimetableEvent).where(
                    TimetableEvent.user_id == user_id, TimetableEvent.deleted_at.is_(None)
                )
            )
        )
        .scalars()
        .all()
    )
    slots = [
        Slot(
            code=codes[e.course_id],
            weekday=e.weekday,
            start=e.start_time.strftime("%H:%M"),
            end=e.end_time.strftime("%H:%M"),
            venue=e.venue,
        )
        for e in events
        if e.course_id in codes
    ]
    return sorted(set(codes.values()))[:30], slots[:40]


async def history_of(
    session: AsyncSession, user_id: str, conversation: str, text: str, at: datetime | None
) -> list[Line]:
    """The chat's lines before this one (the notifications the phone forwarded), oldest first."""
    if at is None or not conversation.strip():
        return []
    rows = (
        (
            await session.execute(
                select(ContextEvent)
                .where(
                    ContextEvent.user_id == user_id,
                    ContextEvent.source == "notifications",
                    ContextEvent.occurred_at >= at - timedelta(hours=HISTORY_HOURS),
                    ContextEvent.occurred_at < at,
                )
                .order_by(ContextEvent.occurred_at.desc())
                .limit(200)
            )
        )
        .scalars()
        .all()
    )
    chat = conversation.casefold()
    out: list[Line] = []
    for row in rows:
        f = row.features or {}
        said = str(f.get("text") or "").strip()
        if chat not in str(f.get("title") or "").casefold() or not said or said == text.strip():
            continue
        when = row.occurred_at if row.occurred_at.tzinfo else row.occurred_at.replace(tzinfo=UTC)
        out.append(Line(text=said[:1000], at=when.isoformat()))
        if len(out) >= HISTORY_LINES:
            break
    return list(reversed(out))


async def teach(session: AsyncSession, settings: Settings, user_id: str, *, limit: int = 20) -> int:
    """Check up to [limit] unchecked readings, oldest first; returns how many were checked."""
    rows = (
        (
            await session.execute(
                select(PhoneReading)
                .where(
                    PhoneReading.user_id == user_id,
                    PhoneReading.checked_at.is_(None),
                    PhoneReading.attempts < MAX_ATTEMPTS,
                )
                .order_by(PhoneReading.received_at)
                .limit(limit)
            )
        )
        .scalars()
        .all()
    )
    done = 0
    units, slots = await week_of(session, user_id)
    exam = await selfexam.latest(session, user_id)
    for r in rows:
        r.attempts += 1
        await session.commit()
        # "Now" is when the line was said, not when the P4 got round to it.
        at = said_at(r.said_at)
        now = (at or datetime.now(UTC)).isoformat()
        out = await understand(
            session,
            settings,
            user_id,
            UnderstandIn(
                conversation=r.conversation,
                group=r.is_group,
                sender=r.sender,
                text=r.text,
                at=r.said_at,
                now=now,
                history=await history_of(session, user_id, r.conversation, r.text, at),
                timetable=slots,
                units=units,
            ),
        )
        if out.get("skipped"):
            logger.info("teacher: %s left for later (%s)", r.line_id, out["skipped"])
            break
        kind = str(out.get("kind") or "fyi")
        conf = float(out.get("confidence") or 0.0)
        # Her own exam (11-04): a kind she has proved earns its confidence, one she keeps getting
        # wrong teaches nothing. An unbacked reading stays where checked() left it.
        share = selfexam.ruling(exam, kind)
        if share is not None and conf >= TEACH_AT:
            conf = share
        r.teacher_kind = kind
        r.teacher_confidence = conf
        r.lesson = selfexam.may_teach(exam, kind) and lesson(
            r.phone_kind, kind, conf, knows_his_week=bool(units and slots)
        )
        r.checked_at = datetime.now(UTC)
        await session.commit()
        done += 1
    if done:
        logger.info("teacher: checked %d phone readings", done)
    return done


@router.get("/lessons")
async def lessons(
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
    since: datetime | None = None,
    limit: int = 100,
) -> list[dict[str, Any]]:
    """Corrections since [since], oldest first: the line, the phone's kind, the right one."""
    stmt = select(PhoneReading).where(
        PhoneReading.user_id == user_id, PhoneReading.lesson.is_(True)
    )
    if since is not None:
        stmt = stmt.where(PhoneReading.checked_at > since)
    rows = (
        (
            await session.execute(
                stmt.order_by(PhoneReading.checked_at).limit(max(1, min(limit, 300)))
            )
        )
        .scalars()
        .all()
    )
    out = []
    for r in rows:
        at = r.checked_at
        assert at is not None
        out.append(
            {
                "line_id": r.line_id,
                "conversation": r.conversation,
                "text": r.text,
                "phone_kind": r.phone_kind,
                "kind": r.teacher_kind,
                "checked_at": (at if at.tzinfo else at.replace(tzinfo=UTC)).isoformat(),
                "tier": tier(r.teacher_confidence),
            }
        )
    return out
