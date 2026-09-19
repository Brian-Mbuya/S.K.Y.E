"""Conversation history recall — Jarvis's autobiography.

``memories`` holds what an extraction pass judged worth keeping. ``messages`` is
what actually happened. Those are different things, and "what did we talk about
yesterday?" is a question about the second one: an exact range over timestamps.
Answering it must not depend on whether some earlier model call decided a
conversation was important enough to extract a fact from.

So no embedding, no similarity, no judgement. The range is resolved here, in
Python, in the user's timezone, from a closed vocabulary — the model does not do
date arithmetic and does not get to decide what "yesterday" means. Every row
comes back with its message and conversation id so an answer can be traced to
the turns that support it.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from datetime import date as date_cls
from typing import Any
from zoneinfo import ZoneInfo

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.memory.temporal import MemoryQuery, TemporalMode, query_claims
from app.models import Conversation, Message, Profile
from app.permissions.policy import Risk
from app.tools.registry import ToolContext, jarvis_tool

DEFAULT_TZ = "Africa/Nairobi"

# The vocabulary the model is allowed to ask for. Anything outside it is an
# error rather than a guess, because a silently mis-resolved range produces a
# confident answer about the wrong day — which is worse than a refusal.
PERIODS = (
    "today",
    "yesterday",
    "this_week",
    "last_week",
    "last_7_days",
    "this_month",
    "last_month",
    "all",
)

# One turn can be long. Enough to summarise from, not so much that a fortnight
# of history displaces everything else in the context window.
_MAX_CONTENT = 1200
_MAX_LIMIT = 200


@dataclass(frozen=True)
class Range:
    """A resolved window, held in UTC for querying and local for display."""

    start_utc: datetime
    end_utc: datetime
    label: str
    tz: str

    def as_dict(self) -> dict[str, str]:
        zone = ZoneInfo(self.tz)
        return {
            "label": self.label,
            "start": self.start_utc.astimezone(zone).isoformat(),
            "end": self.end_utc.astimezone(zone).isoformat(),
            "timezone": self.tz,
        }


def _as_utc(dt: datetime) -> datetime:
    """Rows read back from SQLite are naive; Postgres returns them aware."""
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


def _day_bounds(day: date_cls, zone: ZoneInfo, *, days: int = 1) -> tuple[datetime, datetime]:
    """[day 00:00, day+days 00:00) in ``zone``, converted to UTC.

    Built from local midnights rather than by adding 24h to a UTC instant, so a
    DST shift moves the boundary with the clock instead of leaving an hour of
    conversation on the wrong side of it.
    """
    start = datetime.combine(day, datetime.min.time(), tzinfo=zone)
    end = datetime.combine(day + timedelta(days=days), datetime.min.time(), tzinfo=zone)
    return start.astimezone(UTC), end.astimezone(UTC)


def _label(start_local: date_cls, end_local: date_cls) -> str:
    # The unpadded day is written as ``.day`` rather than strftime's ``%-d``:
    # that flag is a glibc extension and Windows' strftime raises on it.
    if end_local - start_local == timedelta(days=1):
        return f"{start_local:%A} {start_local.day} {start_local:%B %Y}"
    last = end_local - timedelta(days=1)
    return f"{start_local.day} {start_local:%B} – {last.day} {last:%B %Y}"


def resolve_range(
    period: str = "yesterday",
    *,
    tz: str = DEFAULT_TZ,
    date: str = "",
    now: datetime | None = None,
) -> Range:
    """Turn a period name or an explicit date into UTC bounds. Never guesses.

    ``date`` (YYYY-MM-DD, or two dates as "YYYY-MM-DD..YYYY-MM-DD") wins over
    ``period`` when supplied; both endpoints are inclusive days.
    """
    zone = ZoneInfo(tz)
    today = (now or datetime.now(UTC)).astimezone(zone).date()

    if date.strip():
        raw = date.strip()
        first, _, second = raw.partition("..")
        try:
            start_day = date_cls.fromisoformat(first.strip())
            end_day = date_cls.fromisoformat(second.strip()) if second.strip() else start_day
        except ValueError as exc:
            raise ValueError(
                f"date must be YYYY-MM-DD or YYYY-MM-DD..YYYY-MM-DD, got {raw!r}"
            ) from exc
        if end_day < start_day:
            start_day, end_day = end_day, start_day
        span = (end_day - start_day).days + 1
        start_utc, end_utc = _day_bounds(start_day, zone, days=span)
        return Range(start_utc, end_utc, _label(start_day, start_day + timedelta(days=span)), tz)

    key = period.strip().lower() or "yesterday"
    if key not in PERIODS:
        raise ValueError(f"unknown period {period!r}; use one of {', '.join(PERIODS)}")

    if key == "all":
        # Far enough back to predate the project, and honest about being open.
        start_utc = datetime(2000, 1, 1, tzinfo=UTC)
        _, end_utc = _day_bounds(today, zone)
        return Range(start_utc, end_utc, "all recorded history", tz)

    if key == "today":
        first_day, span = today, 1
    elif key == "yesterday":
        first_day, span = today - timedelta(days=1), 1
    elif key == "this_week":
        first_day = today - timedelta(days=today.weekday())
        span = (today - first_day).days + 1
    elif key == "last_week":
        this_monday = today - timedelta(days=today.weekday())
        first_day, span = this_monday - timedelta(days=7), 7
    elif key == "last_7_days":
        first_day, span = today - timedelta(days=6), 7
    elif key == "this_month":
        first_day = today.replace(day=1)
        span = (today - first_day).days + 1
    else:  # last_month
        first_of_this = today.replace(day=1)
        first_day = (first_of_this - timedelta(days=1)).replace(day=1)
        span = (first_of_this - first_day).days

    start_utc, end_utc = _day_bounds(first_day, zone, days=span)
    return Range(start_utc, end_utc, _label(first_day, first_day + timedelta(days=span)), tz)


async def user_timezone(session: AsyncSession, user_id: str) -> str:
    """The user's stored timezone, or East Africa Time."""
    stored = (
        await session.execute(select(Profile.tz).where(Profile.user_id == user_id))
    ).scalar_one_or_none()
    if not stored:
        return DEFAULT_TZ
    try:
        ZoneInfo(stored)
    except Exception:
        return DEFAULT_TZ
    return stored


def _clip(text: str) -> tuple[str, bool]:
    if len(text) <= _MAX_CONTENT:
        return text, False
    return text[:_MAX_CONTENT] + "…", True


@jarvis_tool(risk=Risk.READ)
async def recall_conversations(
    ctx: ToolContext,
    period: str = "yesterday",
    date: str = "",
    query: str = "",
    limit: int = 60,
) -> dict[str, Any]:
    """Read back what was actually said in past chats, by time.

    Use this for any question about your own conversation history — "what did we
    talk about yesterday", "what did I ask you last week", "when did I tell you
    about X". This reads the real message log, so prefer it over search_memory
    (which only holds extracted facts) and never answer such a question from the
    current context alone.

    period: one of today, yesterday, this_week, last_week, last_7_days,
    this_month, last_month, all. Or pass date as YYYY-MM-DD (or
    YYYY-MM-DD..YYYY-MM-DD for a span), which takes precedence.
    query: optional text filter within that window.

    If message_count is 0 the window is genuinely empty — say you have no record
    of talking then. Do not describe conversations that are not in the result.
    """
    tz = await user_timezone(ctx.session, ctx.user_id)
    try:
        window = resolve_range(period, tz=tz, date=date)
    except ValueError as exc:
        return {"error": str(exc), "periods": list(PERIODS)}

    capped = max(1, min(int(limit), _MAX_LIMIT))
    stmt = (
        select(Message, Conversation.title)
        .join(Conversation, Conversation.id == Message.conversation_id)
        .where(
            Conversation.user_id == ctx.user_id,
            Message.created_at >= window.start_utc,
            Message.created_at < window.end_utc,
        )
        .order_by(Message.created_at.asc())
    )
    if query.strip():
        stmt = stmt.where(Message.content.ilike(f"%{query.strip()}%"))

    rows = list((await ctx.session.execute(stmt.limit(capped + 1))).all())
    truncated = len(rows) > capped
    rows = rows[:capped]

    zone = ZoneInfo(tz)
    grouped: dict[str, dict[str, Any]] = {}
    for message, title in rows:
        bucket = grouped.setdefault(
            message.conversation_id,
            {"conversation_id": message.conversation_id, "title": title, "messages": []},
        )
        content, clipped = _clip(message.content)
        entry: dict[str, Any] = {
            "id": message.id,
            "role": message.role,
            "at": _as_utc(message.created_at).astimezone(zone).isoformat(),
            "content": content,
        }
        if clipped:
            entry["clipped"] = True
        if message.status != "complete":
            # A failed turn was still typed. Saying so beats pretending the
            # user never asked, and beats implying Jarvis answered.
            entry["status"] = message.status
        bucket["messages"].append(entry)

    return {
        "range": {"period": period if not date.strip() else "explicit", **window.as_dict()},
        "message_count": len(rows),
        "conversation_count": len(grouped),
        "more_available": truncated,
        "query": query.strip() or None,
        "conversations": list(grouped.values()),
    }


@jarvis_tool(risk=Risk.READ)
async def list_conversation_days(ctx: ToolContext, days: int = 14) -> dict[str, Any]:
    """Which days you and the user actually talked, and how much, most recent first.

    Use this to check whether there is anything to recall before answering a
    vague time question, or to find the right day to pass to recall_conversations.
    A day missing from the list means nothing was said that day.
    """
    tz = await user_timezone(ctx.session, ctx.user_id)
    zone = ZoneInfo(tz)
    span = max(1, min(int(days), 365))
    today = datetime.now(UTC).astimezone(zone).date()
    start_utc, end_utc = _day_bounds(today - timedelta(days=span - 1), zone, days=span)

    stmt = (
        select(Message.created_at, Message.role)
        .join(Conversation, Conversation.id == Message.conversation_id)
        .where(
            Conversation.user_id == ctx.user_id,
            Message.created_at >= start_utc,
            Message.created_at < end_utc,
        )
    )
    rows = list((await ctx.session.execute(stmt)).all())

    buckets: dict[str, dict[str, Any]] = {}
    for created_at, role in rows:
        local = _as_utc(created_at).astimezone(zone)
        key = local.date().isoformat()
        day = buckets.setdefault(key, {"date": key, "messages": 0, "from_user": 0})
        day["messages"] += 1
        if role == "user":
            day["from_user"] += 1

    ordered = sorted(buckets.values(), key=lambda d: str(d["date"]), reverse=True)
    return {
        "timezone": tz,
        "window_days": span,
        "days_with_activity": len(ordered),
        "days": ordered,
    }


@jarvis_tool(risk=Risk.READ)
async def what_was_true(
    ctx: ToolContext,
    topic: str = "",
    on_date: str = "",
    between: str = "",
    history: bool = False,
) -> dict[str, Any]:
    """What was true at a past moment — NOT what is true now.

    Use this only for questions explicitly about the past: "what was my routine
    two weeks ago", "where was I living last year", "when did that change".
    For anything about the present, use search_memory instead — this tool
    returns facts that have since stopped being true, and presenting one of them
    as current is the worst mistake you can make with memory.

    on_date is YYYY-MM-DD (what was true that day). between is
    YYYY-MM-DD..YYYY-MM-DD. history=true returns every version of a fact in
    order, for "how did this change over time".

    Every result says `still_true`. When that is false, say so explicitly and
    give the dates — "you did X until August" — never "you do X".
    """
    tz = await user_timezone(ctx.session, ctx.user_id)
    zone = ZoneInfo(tz)

    if history:
        query = MemoryQuery(text=topic, mode=TemporalMode.HISTORY, limit=20)
    elif between.strip():
        try:
            window = resolve_range("today", tz=tz, date=between)
        except ValueError as exc:
            return {"error": str(exc)}
        query = MemoryQuery(
            text=topic, mode=TemporalMode.BETWEEN, start=window.start_utc, end=window.end_utc
        )
    elif on_date.strip():
        try:
            window = resolve_range("today", tz=tz, date=on_date)
        except ValueError as exc:
            return {"error": str(exc)}
        # Midday of the requested day: an instant inside it, so a fact that
        # started or ended that day is not decided by a midnight edge case.
        query = MemoryQuery(
            text=topic,
            mode=TemporalMode.AS_OF,
            as_of=window.start_utc + timedelta(hours=12),
        )
    else:
        return {
            "error": (
                "say when: on_date=YYYY-MM-DD, between=YYYY-MM-DD..YYYY-MM-DD, or history=true"
            ),
            "note": "For what is true now, use search_memory instead.",
        }

    rows = await query_claims(ctx.session, ctx.user_id, query)
    return {
        "mode": str(query.mode),
        "topic": topic.strip() or None,
        "count": len(rows),
        "facts": [
            {
                "fact": memory.content,
                "still_true": claim.valid_to is None and claim.status == "active",
                "true_from": claim.valid_from.astimezone(zone).isoformat()
                if claim.valid_from
                else None,
                "true_until": claim.valid_to.astimezone(zone).isoformat()
                if claim.valid_to
                else None,
                # So an imprecise date is never reported as an exact one.
                "from_precision": claim.valid_from_precision,
                "status": claim.status,
                "evidence": {3: "you said so", 2: "inferred from something you said", 1: "derived"}[
                    claim.strength
                ],
                "memory_id": memory.id,
            }
            for claim, memory in rows
        ],
    }
