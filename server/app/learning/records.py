"""What the P4 proposes Skye learn about him, kept as records (Brief v2, milestone 3, 2026-10-14).

A record is a hypothesis: one of the phone's open keys ("band:classday|LATE", "place:KINGS"), a
value from its closed list, and the lines of his day it rests on. The phone fetches them
(``GET /learning/records?since=``) and offers the value first on Skye's question; only his answer
(``POST /learning/records/answer``, through the phone's outbox) confirms or rejects it. A record
past ``review_at`` steers nothing, so a Dell that was off for weeks never hands the phone stale
conclusions as fresh; a new timetable sends the home-block guesses back for review at once, since a
new semester moves every block.

Reading a day or a week again replaces its proposed records; an answered one stays as he left it.
"""

from __future__ import annotations

import hashlib
from datetime import UTC, datetime, timedelta
from typing import Annotated, Any

from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field
from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.learning.reflect import Digest, facts, stretch
from app.models import KnowledgeRecord, Preference, TimetableEvent

router = APIRouter(prefix="/learning", tags=["learning"])

# How long a guess may steer before it needs his answer or a fresh reading (Brief v2: expiry).
REVIEW_DAY = timedelta(days=14)
REVIEW_WEEK = timedelta(days=28)
TIMETABLE_KEY = "learning.timetable.fingerprint"


def named(key: str) -> str:
    """ "place:KINGS" → "Kings"; "band:classday|LATE" → "class-day late night (21:00–24:00) at
    home"."""
    if key.startswith("place:"):
        return key[6:].replace("_", " ").title()
    if key.startswith("band:"):
        return f"{stretch(key[5:])} at home"
    return key


def evidence(d: Digest, key: str) -> list[str]:
    """The lines of the day's facts a key rests on: its stays, or its home block."""
    if key.startswith("place:"):
        word = named(key)
        return [x for x in facts(d).splitlines() if x.startswith(f"- {word} ")]
    if key.startswith("band:"):
        block = stretch(key[5:]).replace(" (", " block (", 1)
        return [x for x in facts(d).splitlines() if x.startswith(f"- {block}:")]
    return []


async def keep(
    session: AsyncSession,
    user_id: str,
    source: str,
    proposals: list[dict[str, str]],
    model: str,
    now: datetime,
    *,
    digests: list[Digest],
    digest_ids: list[str],
    kind: str = "preference",
    review: timedelta = REVIEW_DAY,
    lines: dict[str, list[str]] | None = None,
) -> int:
    """Replace ``source``'s proposed records with ``proposals`` (already vouched). Returns how many
    were kept. A key he already answered from this source is left as he answered it."""
    answered = set(
        (
            await session.execute(
                select(KnowledgeRecord.key).where(
                    KnowledgeRecord.user_id == user_id,
                    KnowledgeRecord.source == source,
                    KnowledgeRecord.status != "proposed",
                )
            )
        )
        .scalars()
        .all()
    )
    await session.execute(
        delete(KnowledgeRecord).where(
            KnowledgeRecord.user_id == user_id,
            KnowledgeRecord.source == source,
            KnowledgeRecord.status == "proposed",
        )
    )
    kept = 0
    for p in proposals:
        key = p["key"]
        if key in answered:
            continue
        because = (p.get("because") or "").strip()
        rests = (lines or {}).get(key) or [x for d in digests for x in evidence(d, key)]
        session.add(
            KnowledgeRecord(
                user_id=user_id,
                source=source,
                key=key,
                kind=kind,
                claim=(f"{named(key)}: {p['value']}" + (f" ({because})" if because else ""))[:300],
                value=p["value"],
                evidence=rests[:8],
                digest_ids=digest_ids,
                status="proposed",
                model=model[:255],
                updated_at=now,
                review_at=now + review,
            )
        )
        kept += 1
    return kept


def _fingerprint(rows: list[TimetableEvent]) -> str:
    parts = sorted(f"{r.course_id}|{r.weekday}|{r.start_time}|{r.end_time}" for r in rows)
    return hashlib.sha256("\n".join(parts).encode()).hexdigest()[:16]


async def review_on_new_timetable(session: AsyncSession, user_id: str, now: datetime) -> int:
    """A changed timetable (a new semester) sends every proposed home-block guess back for review
    (Brief v2: "Semester change"). Returns how many. The first look only remembers the timetable."""
    rows = list(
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
    print_now = _fingerprint(rows)
    pref = (
        await session.execute(
            select(Preference).where(Preference.user_id == user_id, Preference.key == TIMETABLE_KEY)
        )
    ).scalar_one_or_none()
    if pref is None:
        session.add(Preference(user_id=user_id, key=TIMETABLE_KEY, value={"print": print_now}))
        return 0
    if (pref.value or {}).get("print") == print_now:
        return 0
    pref.value = {"print": print_now, "changed_at": now.isoformat()}
    stale = (
        (
            await session.execute(
                select(KnowledgeRecord).where(
                    KnowledgeRecord.user_id == user_id,
                    KnowledgeRecord.status == "proposed",
                    KnowledgeRecord.key.startswith("band:"),
                    KnowledgeRecord.review_at > now,
                )
            )
        )
        .scalars()
        .all()
    )
    for r in stale:
        r.review_at = now
        r.updated_at = now
    return len(stale)


def _iso(at: datetime) -> str:
    """With its offset always (SQLite hands back naive times; they are UTC)."""
    return (at if at.tzinfo else at.replace(tzinfo=UTC)).isoformat()


def out(r: KnowledgeRecord) -> dict[str, Any]:
    return {
        "id": r.id,
        "source": r.source,
        "key": r.key,
        "kind": r.kind,
        "claim": r.claim,
        "value": r.value,
        "evidence": list(r.evidence or []),
        "status": r.status,
        "model": r.model or "",
        "updated_at": _iso(r.updated_at),
        "review_at": _iso(r.review_at),
    }


@router.get("/records")
async def records(
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
    since: datetime | None = None,
    limit: int = 200,
) -> list[dict[str, Any]]:
    """Records changed since ``since`` (all of them without it), oldest change first."""
    now = datetime.now(UTC)
    # Committed whatever it found: the first look and a new timetable with nothing to review must
    # still be remembered, or the next change is measured against nothing.
    await review_on_new_timetable(session, user_id, now)
    await session.commit()
    stmt = select(KnowledgeRecord).where(KnowledgeRecord.user_id == user_id)
    if since is not None:
        stmt = stmt.where(KnowledgeRecord.updated_at > since)
    rows = (
        (
            await session.execute(
                stmt.order_by(KnowledgeRecord.updated_at).limit(max(1, min(limit, 500)))
            )
        )
        .scalars()
        .all()
    )
    return [out(r) for r in rows]


class AnswerIn(BaseModel):
    key: str = Field(max_length=80)
    value: str = Field(max_length=60)


@router.post("/records/answer")
async def answer(
    body: AnswerIn,
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> dict[str, int]:
    """His answer to Skye's question on ``key``: every proposed record for it is confirmed when it
    guessed his value, rejected otherwise. Idempotent: a resend finds nothing still proposed."""
    now = datetime.now(UTC)
    rows = (
        (
            await session.execute(
                select(KnowledgeRecord).where(
                    KnowledgeRecord.user_id == user_id,
                    KnowledgeRecord.key == body.key,
                    KnowledgeRecord.status == "proposed",
                )
            )
        )
        .scalars()
        .all()
    )
    confirmed = 0
    for r in rows:
        right = (r.value or "").lower() == body.value.strip().lower()
        r.status = "confirmed" if right else "rejected"
        r.answered_at = now
        r.updated_at = now
        confirmed += right
    await session.commit()
    return {"confirmed": confirmed, "rejected": len(rows) - confirmed}
