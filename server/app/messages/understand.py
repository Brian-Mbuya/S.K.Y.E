"""A message the phone's rules could not place, read by the model (2026-09-23).

The phone reads every message first, with rules (``MessageReader`` on the
phone): confirmations ("4pm class iko"), class changes, events, tasks. What is
left — a line that clearly says *something* (a time, a room, a class) that no
rule placed — comes here, with the last few lines of its conversation and his
timetable, and one structured model call reads it.

Nothing here acts. The answer is checked in Python — the kind from a closed
list, the unit one of his, the date and time real — and goes back to the phone,
where it becomes a proposal he accepts in one tap, exactly like a rule's.

Spend is guarded before every call: hosted models are metered (Brian loaded
$2.75 of Gemini credit on 23 Sep "for testing before the P4 arrives, use it
sparingly"), so there is a daily call cap, a daily and a lifetime dollar cap,
and a cache — the same message is never paid for twice. A self-hosted model
(the P4) costs nothing and only the call cap applies.
"""

from __future__ import annotations

import hashlib
import logging
from datetime import UTC, date, datetime, time
from typing import Any, Literal

from pydantic import BaseModel, Field, field_validator
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.model_config import build_brain, load_models, resolve, unavailable_reason
from app.config import Settings
from app.models import Preference

logger = logging.getLogger(__name__)

ROLE = "extraction"
BUDGET_KEY = "llm.budget"
CACHE_KEY = "llm.understand.cache"
CACHE_SIZE = 200

Kind = Literal["confirm", "cancel", "move", "venue", "event", "task", "ask", "fyi", "noise"]
KINDS: tuple[str, ...] = (
    "confirm",
    "cancel",
    "move",
    "venue",
    "event",
    "task",
    "ask",
    "fyi",
    "noise",
)


class Line(BaseModel):
    sender: str | None = None
    text: str = Field(max_length=1000)
    at: str


class Slot(BaseModel):
    code: str
    weekday: int = Field(ge=0, le=6)
    start: str
    end: str
    venue: str | None = None


class UnderstandIn(BaseModel):
    conversation: str = Field(max_length=120)
    group: bool = True
    sender: str | None = Field(default=None, max_length=80)
    text: str = Field(max_length=1200)
    at: str
    now: str
    history: list[Line] = Field(default_factory=list, max_length=8)
    timetable: list[Slot] = Field(default_factory=list, max_length=40)
    units: list[str] = Field(default_factory=list, max_length=30)


class MessageReading(BaseModel):
    """What the model is asked for. Every field is checked again after it answers."""

    kind: Kind = Field(description="What this message means for Brian.")
    summary: str = Field(
        description="One short line for his screen, e.g. 'Silvia: COSC 464 at 16:00 is on'."
    )
    unit: str | None = Field(
        default=None, description="His unit code it is about, e.g. 'COSC 464', else null."
    )
    title: str | None = Field(default=None, description="For an event or task: a 1-4 word name.")
    date: str | None = Field(default=None, description="YYYY-MM-DD the thing happens, else null.")
    time: str | None = Field(default=None, description="HH:MM (24h) it starts, else null.")
    venue: str | None = Field(default=None, description="Room or place, e.g. 'BSR 302', else null.")
    needs_reply: bool = Field(
        default=False, description="True only if Brian personally is asked something."
    )
    confidence: float = Field(default=0.5, ge=0.0, le=1.0)

    @field_validator("summary")
    @classmethod
    def _short(cls, v: str) -> str:
        return v.strip()[:140]


PROMPT = """You read ONE chat message for Brian, a 4th-year Computer Science student at \
Chuka University, Kenya. Messages mix English, Swahili and Sheng: "iko"/"ipo" = it is on, \
"haiko"/"hakuna" = it is not on / there is none, "leo" = today, "kesho" = tomorrow, \
"mbogi" = crew. Class groups announce, confirm, move and cancel classes; clubs announce events.

Decide what the message means for HIM, using his timetable and the conversation:
- confirm: someone says one of HIS classes is on (give unit, date, time)
- cancel / move / venue: one of HIS classes is off, moved (give the new time), or in another room
- event: a meeting, club event, talk or match at a time and place (give title, date, time, venue)
- task: work he has to do (give a short title)
- ask: a question — needs_reply only if it is addressed to him personally
- fyi: nothing for him to do; noise: spam, promotions, stickers

Rules: never invent a unit that is not in his list; a class change is only about a day that \
class meets on his timetable; a forwarded post that says "this Wednesday which is tomorrow" \
means Wednesday; dates are relative to NOW. Keep the summary under 12 words."""


def _render(body: UnderstandIn) -> str:
    days = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"]
    table = "\n".join(
        f"- {days[s.weekday]} {s.start}-{s.end} {s.code}" + (f" in {s.venue}" if s.venue else "")
        for s in body.timetable
    )
    history = "\n".join(
        f"[{h.at[:16]}] {h.sender or '?'}: {h.text[:300]}" for h in body.history[-6:]
    )
    kind = "group" if body.group else "direct chat"
    return (
        f"{PROMPT}\n\nNOW: {body.now}\nHis units: {', '.join(body.units) or '(none)'}\n"
        f"His weekly timetable:\n{table or '(none)'}\n\n"
        f"Conversation: {body.conversation} ({kind})\n"
        f"Earlier lines:\n{history or '(none)'}\n\n"
        f"THE MESSAGE [{body.at[:16]}] {body.sender or '?'}: {body.text}"
    )


# --- checking what came back --------------------------------------------------------------


def _unit(raw: str | None, units: set[str]) -> str | None:
    if not raw:
        return None
    norm = " ".join(raw.upper().replace("-", " ").split())
    if norm in units:
        return norm
    compact = norm.replace(" ", "")
    for u in units:
        if u.replace(" ", "") == compact:
            return u
    return None


def _date(raw: str | None) -> str | None:
    if not raw:
        return None
    try:
        return date.fromisoformat(raw[:10]).isoformat()
    except ValueError:
        return None


def _time(raw: str | None) -> str | None:
    if not raw:
        return None
    try:
        return time.fromisoformat(raw.strip()[:5]).strftime("%H:%M")
    except ValueError:
        return None


def checked(
    reading: MessageReading, units: set[str], timetable: list[Slot] | None = None
) -> dict[str, Any]:
    """The model's answer, as far as Python will vouch for it.

    A class kind about a unit he does not take is not his business (fyi); a
    move with no time, an event with no time, is not actionable (fyi); a
    change to a class on a day that class does not meet is not a change (fyi —
    the model once moved Friday's COSC 451 "tomorrow", a Thursday).
    """
    kind: str = reading.kind if reading.kind in KINDS else "fyi"
    unit = _unit(reading.unit, units)
    when = _time(reading.time)
    day = _date(reading.date)
    if kind in ("confirm", "cancel", "move", "venue") and unit is None:
        kind = "fyi"
    if kind in ("confirm", "cancel", "move", "venue") and timetable and day is not None:
        weekday = date.fromisoformat(day).weekday()
        if not any(_unit(s.code, units) == unit and s.weekday == weekday for s in timetable):
            kind = "fyi"
    if kind in ("move", "event") and when is None:
        kind = "fyi"
    return {
        "kind": kind,
        "summary": reading.summary,
        "unit": unit,
        "title": (reading.title or "").strip()[:40] or None,
        "date": day,
        "time": when,
        "venue": (reading.venue or "").strip()[:40] or None,
        "needs_reply": bool(reading.needs_reply) and kind == "ask",
        "confidence": round(float(reading.confidence), 2),
        "skipped": None,
    }


# --- the budget -------------------------------------------------------------------------


async def _pref(session: AsyncSession, user_id: str, key: str) -> Preference | None:
    return (
        await session.execute(
            select(Preference).where(Preference.user_id == user_id, Preference.key == key)
        )
    ).scalar_one_or_none()


async def _put(session: AsyncSession, user_id: str, key: str, value: dict[str, Any]) -> None:
    row = await _pref(session, user_id, key)
    if row is None:
        session.add(Preference(user_id=user_id, key=key, value=value))
    else:
        row.value = value


def _today() -> str:
    return datetime.now(UTC).date().isoformat()


async def budget(session: AsyncSession, user_id: str) -> dict[str, Any]:
    """Today's calls and spend, and the total spent since the key was loaded."""
    row = await _pref(session, user_id, BUDGET_KEY)
    value = dict(row.value) if row is not None and isinstance(row.value, dict) else {}
    if value.get("day") != _today():
        value.update({"day": _today(), "calls": 0, "usd_day": 0.0})
    value.setdefault("usd_total", 0.0)
    value.setdefault("calls_total", 0)
    return value


def over_budget(spent: dict[str, Any], settings: Settings, hosted: bool) -> str | None:
    if int(spent.get("calls", 0)) >= settings.llm_daily_calls:
        return f"daily call cap ({settings.llm_daily_calls}) reached"
    if hosted and float(spent.get("usd_day", 0.0)) >= settings.llm_daily_usd:
        return f"daily spend cap (${settings.llm_daily_usd:.2f}) reached"
    if hosted and float(spent.get("usd_total", 0.0)) >= settings.llm_total_usd:
        return f"total spend cap (${settings.llm_total_usd:.2f}) reached"
    return None


def _key(body: UnderstandIn) -> str:
    raw = f"{body.conversation}|{body.sender}|{body.text}|{body.now[:10]}"
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()[:24]


async def understand(
    session: AsyncSession, settings: Settings, user_id: str, body: UnderstandIn
) -> dict[str, Any]:
    """Read one message, within budget; the answer checked, cached and returned."""
    units = {" ".join(u.upper().split()) for u in body.units}
    key = _key(body)
    cache_row = await _pref(session, user_id, CACHE_KEY)
    cache: dict[str, Any] = (
        dict(cache_row.value) if cache_row is not None and isinstance(cache_row.value, dict) else {}
    )
    if key in cache and isinstance(cache[key], dict):
        return {**cache[key], "cached": True}

    models = await load_models(session, settings)
    if (why := unavailable_reason(models, settings, ROLE)) is not None:
        return {"kind": "fyi", "summary": "", "skipped": why}
    hosted = not resolve(models, ROLE).self_hosted
    spent = await budget(session, user_id)
    if (why := over_budget(spent, settings, hosted)) is not None:
        logger.info("understand skipped: %s", why)
        return {"kind": "fyi", "summary": "", "skipped": why}

    brain = await build_brain(session, settings)
    messages = [{"role": "user", "content": _render(body)}]
    try:
        reading, usage, cost = await brain.reason_structured(
            messages, response_model=MessageReading, role=ROLE
        )
    except Exception as exc:  # the phone never waits on this; a failure is just "not read"
        logger.warning("understand failed: %s", exc)
        spent["calls"] = int(spent.get("calls", 0)) + 1
        await _put(session, user_id, BUDGET_KEY, spent)
        await session.commit()
        return {"kind": "fyi", "summary": "", "skipped": f"model error: {type(exc).__name__}"}

    if hosted and cost <= 0:
        # The provider did not price it (a model newer than LiteLLM's table): the
        # tokens at the configured rate, so the cap still means something.
        cost = (
            usage.prompt_tokens * settings.llm_usd_per_mtok_in
            + usage.completion_tokens * settings.llm_usd_per_mtok_out
        ) / 1_000_000
    out = checked(reading, units, body.timetable)
    spent["calls"] = int(spent.get("calls", 0)) + 1
    spent["calls_total"] = int(spent.get("calls_total", 0)) + 1
    if hosted:
        spent["usd_day"] = round(float(spent.get("usd_day", 0.0)) + cost, 6)
        spent["usd_total"] = round(float(spent.get("usd_total", 0.0)) + cost, 6)
    spent["tokens_in"] = int(spent.get("tokens_in", 0)) + usage.prompt_tokens
    spent["tokens_out"] = int(spent.get("tokens_out", 0)) + usage.completion_tokens
    await _put(session, user_id, BUDGET_KEY, spent)
    cache[key] = out
    if len(cache) > CACHE_SIZE:
        for stale in list(cache)[: len(cache) - CACHE_SIZE]:
            cache.pop(stale, None)
    await _put(session, user_id, CACHE_KEY, cache)
    await session.commit()
    logger.info(
        "understand kind=%s in=%d out=%d cost_usd=%.6f total_usd=%.4f",
        out["kind"],
        usage.prompt_tokens,
        usage.completion_tokens,
        cost,
        float(spent.get("usd_total", 0.0)),
    )
    return out
