"""The one LLM job (ambient pivot, phase 5): a short brief, written at night.

Every other model call in the product waited on a person. This one waits on
nobody: it runs after 05:00, reads the day's timetable, the deadlines ahead,
the review queue and the last week of logged blocks, writes one short brief
and stores it. Today renders the stored text. It is allowed to take thirty
seconds. If the model is unavailable or fails, the same facts are written
out plainly by hand and the row says so — a brief made of true sentences
beats yesterday's prose about a different day.

The facts are gathered first, deterministically, and stored beside the text,
so "why did it say that?" has an answer that does not involve rerunning a
model.
"""

from __future__ import annotations

import logging
from datetime import UTC, date, datetime, time, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.provider import BrainProvider
from app.memory.recall import user_timezone
from app.models import Assessment, Course, DailyBrief, Memory, StudySession
from app.planner.service import classes_on, reviews_due

logger = logging.getLogger(__name__)

# Local hour after which the day's brief may be written. Not a cron: the Dell
# loses power, and a job that only fires at 05:00 sharp misses every morning
# it was off. The tick asks "is it past five and is today unbriefed?".
BRIEF_AFTER_HOUR = 5
DEADLINE_HORIZON_DAYS = 7
LOGGED_DAYS = 7
MAX_WORDS = 90
DETERMINISTIC = "deterministic"


class BriefText(BaseModel):
    """What the model returns. One field, so there is nothing else to trust."""

    text: str = Field(min_length=1, max_length=1200)


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


async def gather(
    session: AsyncSession, user_id: str, *, day: date, zone: ZoneInfo
) -> dict[str, Any]:
    """The facts, from rows. Nothing here is a judgement."""
    classes = [
        {
            "label": busy.label or "class",
            "start": _as_utc(busy.start).astimezone(zone).strftime("%H:%M"),
            "end": _as_utc(busy.end).astimezone(zone).strftime("%H:%M"),
        }
        for busy in await classes_on(session, user_id, day, zone)
    ]

    horizon = day + timedelta(days=DEADLINE_HORIZON_DAYS)
    rows = (
        await session.execute(
            select(Assessment, Course)
            .join(Course, Course.id == Assessment.course_id)
            .where(
                Assessment.user_id == user_id,
                Assessment.deleted_at.is_(None),
                Assessment.assessment_date >= day,
                Assessment.assessment_date <= horizon,
            )
            .order_by(Assessment.assessment_date)
        )
    ).all()
    deadlines = [
        {
            "what": a.title or a.kind,
            "unit": c.code,
            "date": a.assessment_date.isoformat(),
            "in_days": (a.assessment_date - day).days,
            "weight": a.weight,
        }
        for a, c in rows
    ]

    start_local = datetime.combine(day, time.min, tzinfo=zone)
    since = (start_local - timedelta(days=LOGGED_DAYS)).astimezone(UTC)
    sessions = (
        (
            await session.execute(
                select(StudySession).where(
                    StudySession.user_id == user_id, StudySession.created_at >= since
                )
            )
        )
        .scalars()
        .all()
    )
    logged = {
        "completed": sum(1 for s in sessions if s.outcome == "completed"),
        "partial": sum(1 for s in sessions if s.outcome == "partial"),
        "skipped": sum(1 for s in sessions if s.outcome == "skipped"),
        "minutes": sum(s.actual_minutes for s in sessions),
    }

    return {
        "date": day.isoformat(),
        "weekday": day.strftime("%A"),
        "classes": classes,
        "deadlines": deadlines,
        "reviews_due": await reviews_due(
            session, user_id, now=start_local.astimezone(UTC) + timedelta(hours=BRIEF_AFTER_HOUR)
        ),
        "last_7_days": logged,
    }


def plain_text(facts: dict[str, Any]) -> str:
    """The brief with no model at all: the facts as sentences, in a fixed order."""
    parts: list[str] = []
    classes = facts["classes"]
    if classes:
        listed = ", ".join(f"{c['label']} {c['start']}–{c['end']}" for c in classes)
        noun = "class" if len(classes) == 1 else "classes"
        parts.append(f"{facts['weekday']}: {len(classes)} {noun} — {listed}.")
    else:
        parts.append(f"{facts['weekday']}: no classes.")
    deadlines = facts["deadlines"]
    if deadlines:
        listed = ", ".join(
            f"{d['what']} ({d['unit']}) "
            + (
                "today"
                if d["in_days"] == 0
                else f"in {d['in_days']} day{'s' if d['in_days'] != 1 else ''}"
            )
            + (f", {d['weight']:.0f}%" if d.get("weight") else "")
            for d in deadlines
        )
        parts.append(f"Due this week: {listed}.")
    due = facts["reviews_due"]
    if due:
        parts.append(f"{due} review{'s' if due != 1 else ''} due.")
    logged = facts["last_7_days"]
    done = logged["completed"] + logged["partial"]
    if done or logged["skipped"]:
        parts.append(
            f"Last 7 days: {done} block{'s' if done != 1 else ''} done"
            + (f", {logged['skipped']} skipped" if logged["skipped"] else "")
            + (f", {logged['minutes']} min" if logged["minutes"] else "")
            + "."
        )
    return " ".join(parts)


# Memories that describe how the owner wants to be spoken to. Written by the
# profile import as "user profile · communication preferences · …".
VOICE_PREFIX = "user profile · communication preferences"


async def voice(session: AsyncSession, user_id: str) -> str:
    """The owner's stated communication preferences, or "" when none are stored."""
    rows = (
        (
            await session.execute(
                select(Memory.content).where(
                    Memory.user_id == user_id,
                    Memory.valid_to.is_(None),
                    Memory.content.like(f"{VOICE_PREFIX}%"),
                )
            )
        )
        .scalars()
        .all()
    )
    return "\n".join(row.removeprefix(VOICE_PREFIX).strip(" ·") for row in rows)


def _prompt(facts: dict[str, Any], voice_notes: str = "") -> list[dict[str, str]]:
    system = (
        "You write a morning brief for one student, from the facts given and nothing "
        f"else. At most {MAX_WORDS} words, second person, plain sentences, no headings, "
        "no advice that is not implied by a deadline. Never invent a time, a unit or "
        "a number. If a section is empty, leave it out."
    )
    if voice_notes:
        system += "\nHow he wants to be spoken to:\n" + voice_notes
    return [
        {"role": "system", "content": system},
        {"role": "user", "content": f"Facts:\n{facts}"},
    ]


def nothing_to_phrase(facts: dict[str, Any]) -> bool:
    """No classes, no deadlines, nothing due, nothing logged: a quiet day.

    A model handed an empty day invents one. The first live brief, from
    exactly these inputs, read "All deadlines are due. All tasks are
    completed, partial, or skipped." — so an empty day is written plainly and
    the model is not asked.
    """
    logged = facts.get("last_7_days") or {}
    return not (
        facts.get("classes")
        or facts.get("deadlines")
        or facts.get("reviews_due")
        or any(logged.get(k) for k in ("completed", "partial", "skipped"))
    )


async def _write_text(
    brain: BrainProvider | None, facts: dict[str, Any], voice_notes: str = ""
) -> tuple[str, str, str | None]:
    """(text, model, error). Falls back to the plain text, and says why."""
    if nothing_to_phrase(facts):
        return plain_text(facts), DETERMINISTIC, None
    if brain is None:
        return plain_text(facts), DETERMINISTIC, "no model available"
    try:
        result = await brain.reason(
            _prompt(facts, voice_notes), response_model=BriefText, role="cheap"
        )
    except Exception as exc:  # the job must never break the morning
        logger.warning("brief: model failed, writing the facts plainly: %s", exc)
        return plain_text(facts), DETERMINISTIC, f"{type(exc).__name__}: {exc}"[:500]
    text = " ".join(result.text.split())
    if len(text.split()) > MAX_WORDS * 2:
        # A model that ignores the limit is a model that ignored the facts too.
        return plain_text(facts), DETERMINISTIC, "model brief too long"
    return text, "model", None


async def brief_for(session: AsyncSession, user_id: str, day: date) -> DailyBrief | None:
    return (
        await session.execute(
            select(DailyBrief).where(DailyBrief.user_id == user_id, DailyBrief.brief_date == day)
        )
    ).scalar_one_or_none()


async def latest_brief(session: AsyncSession, user_id: str) -> DailyBrief | None:
    return (
        await session.execute(
            select(DailyBrief)
            .where(DailyBrief.user_id == user_id)
            .order_by(DailyBrief.brief_date.desc())
            .limit(1)
        )
    ).scalar_one_or_none()


async def write_brief(
    session: AsyncSession,
    user_id: str,
    *,
    brain: BrainProvider | None,
    now: datetime | None = None,
    force: bool = False,
) -> DailyBrief | None:
    """Write today's brief if it is time and it has not been written.

    Returns the row written, or None when nothing was due. ``force`` rewrites
    today's (a Setup change, say); otherwise one brief a day, ever.
    """
    moment = _as_utc(now or datetime.now(UTC))
    zone = ZoneInfo(await user_timezone(session, user_id))
    local = moment.astimezone(zone)
    if local.hour < BRIEF_AFTER_HOUR:
        return None
    today = local.date()
    existing = await brief_for(session, user_id, today)
    if existing is not None and not force:
        return None

    facts = await gather(session, user_id, day=today, zone=zone)
    text, model, error = await _write_text(brain, facts, await voice(session, user_id))
    if existing is None:
        existing = DailyBrief(user_id=user_id, brief_date=today)
        session.add(existing)
    existing.text = text
    existing.inputs = facts
    existing.model = model
    existing.error = error
    existing.generated_at = moment
    await session.flush()
    return existing
