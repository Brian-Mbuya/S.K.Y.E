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
import re
from datetime import UTC, date, datetime, time
from typing import Any, Literal

from pydantic import BaseModel, Field, field_validator
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.model_config import build_brain, load_models, resolve, unavailable_reason
from app.config import Settings
from app.learning.live import live_request
from app.messages import learned
from app.models import Preference
from app.world import swahili_clock, swahili_day

logger = logging.getLogger(__name__)

ROLE = "extraction"
# shared/contracts/understand.v1.json; older phones ignore the field.
CONTRACT = "understand/1"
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
    """What the model is asked for. Every field is checked again after it answers.

    ``meaning`` comes first on purpose: a small model under a JSON schema picks the
    first enum value it is offered unless it has said in words what the line means
    before it chooses (measured on the P4, 2026-10-09: 1 of 6 right without it,
    10 of 12 with it and the examples below).
    """

    meaning: str = Field(
        default="",
        description="Under 12 words: what the sender says, e.g. 'the lecturer moved it to 2pm'.",
    )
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
"mbogi" = crew, "hatakuja" = (the lecturer) will not come, "imeahirishwa" = postponed, \
"badala" = instead, "nitumie" = send me. Class groups announce, confirm, move and cancel \
classes; clubs announce events.

Decide what the message means for HIM, using his timetable and the conversation:
- confirm: someone says one of HIS classes is on (give unit, date, time)
- cancel / move / venue: one of HIS classes is off, moved (give the new time), or in another room
- event: a meeting, club event, talk or match at a time and place (give title, date, time, venue)
- task: work he has to do (give a short title)
- ask: a question — needs_reply only if it is addressed to him personally
- fyi: nothing for him to do; noise: spam, promotions, stickers

Rules: never invent a unit that is not in his list; a class change is only about a day that \
class meets on his timetable; a forwarded post that says "this Wednesday which is tomorrow" \
means Wednesday; dates are relative to NOW. Keep the summary under 12 words.

Examples (message -> kind):
"COSC 451 practical moved to 9am Friday" -> move
"The 1pm 434 class is now at 3pm" -> move
"472 imeahirishwa hadi wiki ijayo" -> cancel
"Lecturer of 435 hatakuja leo" -> cancel
"Tomorrow's 435 class will be in the new lab" -> venue
"464 iko leo 4pm" -> confirm
"Webinar on cloud careers tomorrow 6pm via Zoom" -> event
"Brian please send the slides before Friday" -> task
"Uko wapi bro?" -> ask
"Happy birthday Ann!" -> fyi
"Buy 2 get 1 free at Naivas" -> noise"""


def _render(body: UnderstandIn, learned: str = "") -> str:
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
        f"{PROMPT}{learned}\n\nNOW: {body.now}\nHis units: {', '.join(body.units) or '(none)'}\n"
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
    # "434", as the class groups write it: his one unit with that number.
    if compact.isdigit():
        same = [u for u in units if u.replace(" ", "").endswith(compact)]
        if len(same) == 1:
            return same[0]
    return None


_JUNK = {"none", "null", "n/a", "na", "tba", "tbd", "unknown", "-", ""}


def _from_text(
    text: str, units: set[str], now: datetime | None
) -> tuple[str | None, str | None, str | None]:
    """Unit, day and clock as the message itself says them, read by Python.

    What the text says beats what the model wrote back: on the P4 the 4B turned
    "tonight at 8pm" into 21:00 and "this Wednesday" into a Monday (2026-10-09).
    Only an unambiguous mention counts — one unit, one clock, one day word ("the 4pm
    one has been pushed to 5" has two clocks, so the model's reading of it stands).
    """
    low = text.lower()
    nums = set(re.findall(r"\b(\d{3})\b", text))
    found = {u for u in units for n in nums if u.replace(" ", "").endswith(n)}
    unit = next(iter(found)) if len(found) == 1 else None
    clocks = list(_CLOCK.finditer(text))
    sure = len(clocks) == 1 and bool(clocks[0].group(3) or clocks[0].group(2))
    when = _time(clocks[0].group(0), lenient=True) if sure else None
    # "saa nane" is 14:00, never 08:00: Swahili hours are read here, not by the model (2026-10-11).
    when = swahili_clock(text) or when
    day = None
    if now is not None:
        said = ("today", "tonight", "leo", "tomorrow", "kesho", *_FULL_DAYS)
        words = [w for w in said if re.search(rf"\b{w}\b", low)]
        if len(words) == 1:
            day = _date(words[0], now)
        elif not words and (sw := swahili_day(text, now.date())) is not None:
            day = sw.isoformat()
    return unit, day, when


_FULL_DAYS = ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")


_DAYS = ("mon", "tue", "wed", "thu", "fri", "sat", "sun")
_CLOCK = re.compile(r"\b(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm)?\b", re.IGNORECASE)


def _date(raw: str | None, now: datetime | None = None) -> str | None:
    """A real date. With ``now`` (the message's own clock), the words a small model
    gives back instead of one — "tomorrow", "kesho", "Wednesday" — are resolved here."""
    if not raw:
        return None
    try:
        return date.fromisoformat(raw[:10]).isoformat()
    except ValueError:
        pass
    if now is None:
        return None
    words = raw.strip().lower()
    today = now.date()
    if any(w in words for w in ("today", "tonight", "leo")):
        return today.isoformat()
    if any(w in words for w in ("tomorrow", "kesho")):
        return date.fromordinal(today.toordinal() + 1).isoformat()
    if "next week" in words or "wiki ijayo" in words:
        return None
    for i, day in enumerate(_DAYS):
        if re.search(rf"\b{day}", words):
            ahead = (i - today.weekday()) % 7
            return date.fromordinal(today.toordinal() + ahead).isoformat()
    return None


def _time(raw: str | None, lenient: bool = False) -> str | None:
    """HH:MM. ``lenient`` also takes "2pm", "8 pm", "08:00-10:00" (the first clock),
    and a bare 1–6 as the afternoon a class or event means."""
    if not raw:
        return None
    try:
        return time.fromisoformat(raw.strip()[:5]).strftime("%H:%M")
    except ValueError:
        pass
    if not lenient or (m := _CLOCK.search(raw)) is None:
        return None
    hour, minute, half = int(m.group(1)), int(m.group(2) or 0), (m.group(3) or "").lower()
    if half == "pm" and hour < 12:
        hour += 12
    elif half == "am" and hour == 12:
        hour = 0
    elif not half and 1 <= hour <= 6:
        hour += 12
    if hour > 23 or minute > 59:
        return None
    return f"{hour:02d}:{minute:02d}"


# What a line must say for a kind to be backed by its own words (the phone's rules ask the same).
_MOVED = re.compile(
    r"\b(moved?|shift\w*|instead|reschedul\w*|postpon\w*|pushed|now at|changed|badala|starts? at"
    r"|will (?:now )?be at|from \d.* to \d|not \d)",
    re.IGNORECASE,
)
_OFF = re.compile(
    r"\b(no (?:\w+ )?(?:class|classes|lec|lecture)|cancel\w*|postpon\w*|off|hakuna|haiko|hatakuja"
    r"|haitakuwa|imeahirishwa|won'?t|will not|not happening)\b",
    re.IGNORECASE,
)
_ROOM = re.compile(
    r"\b([A-Z]{2,4}\s?-?\s?[A-Z]?\d{1,3}[A-Z]?|lab|hall|room|venue|online|zoom|meet|teams)\b",
    re.IGNORECASE,
)
_VENUE_CUE = re.compile(
    r"\b(venue|room|will be (?:held )?in|shifted to|moved to|now in)\b", re.IGNORECASE
)


def _room_in(text: str, unit: str) -> str | None:
    """The room a line names for [unit]: a code with a number that is not the unit's own."""
    number = unit.split(" ")[-1]
    for m in _ROOM.finditer(text):
        token = m.group(0).strip()
        if any(c.isdigit() for c in token) and number not in token:
            return token.upper()[:40]
    return None


_ON = re.compile(r"\b(iko|ipo|on|as usual|usual time|confirmed|happening|tuko)\b", re.IGNORECASE)
_HIM = re.compile(r"\b(brian|mbuya)\b", re.IGNORECASE)


def _backed(kind: str, text: str, group: bool | None, when: str | None) -> bool:
    """Whether the line's own words back [kind]. A small model leaves its confidence at 0.5
    whatever it says (measured on the golden set, 2026-10-09: the Dell never abstained, and
    every wrong reading was one the phone would act on); a reading its line does not back is
    marked unsure (0.3), as the phone's rules mark its model's, and nothing acts on it."""
    to_him = group is False or bool(_HIM.search(text))
    match kind:
        case "move":
            return bool(_MOVED.search(text)) and when is not None
        case "cancel":
            return bool(_OFF.search(text))
        case "venue":
            return bool(_ROOM.search(text))
        case "confirm":
            return bool(_ON.search(text))
        case "event":
            return when is not None
        case "task":
            return to_him
        case "ask":
            return "?" in text or to_him
        case _:
            return True


def checked(
    reading: MessageReading,
    units: set[str],
    timetable: list[Slot] | None = None,
    now: datetime | None = None,
    text: str | None = None,
    earlier: str = "",
    group: bool | None = None,
) -> dict[str, Any]:
    """The model's answer, as far as Python will vouch for it.

    A class kind about a unit he does not take is not his business (fyi); a
    move with no time, an event with no time, is not actionable (fyi); a
    change to a class on a day that class does not meet is not a change (fyi —
    the model once moved Friday's COSC 451 "tomorrow", a Thursday).
    """
    kind: str = reading.kind if reading.kind in KINDS else "fyi"
    unit = _unit(reading.unit, units)
    when = _time(reading.time, lenient=now is not None)
    day = _date(reading.date, now)
    if text:
        said_unit, said_day, said_when = _from_text(text, units, now)
        unit = said_unit or unit
        day = said_day or day
        when = said_when or when
        # A class is only his business when the line or the chat names it, or names
        # its hour ("the 4pm one"): the 4B once read "umekula? nipigie" from his
        # mother as COSC 435 being on. Without his timetable there is nothing to check.
        number = (unit or "").split(" ")[-1]
        hours = {_time(m.group(0), lenient=True) for m in _CLOCK.finditer(text)}
        # "The 4pm one" names a class only where classes are talked about: in a direct chat a
        # time is a plan, not a unit (2026-10-10: a friend's "Its from 4:00pm" became COSC 464).
        its_hour = group is not False and any(
            _unit(s.code, units) == unit and s.start in hours for s in timetable or []
        )
        named = number in f"{text} {earlier}" or its_hour or not timetable
        if kind in ("confirm", "cancel", "move", "venue") and not named:
            kind = "fyi"
        if not named:
            unit = None
    if kind in ("confirm", "cancel", "move", "venue") and unit is None:
        kind = "fyi"
    if kind in ("confirm", "cancel", "move", "venue") and timetable and day is not None:
        weekday = date.fromisoformat(day).weekday()
        if not any(_unit(s.code, units) == unit and s.weekday == weekday for s in timetable):
            kind = "fyi"
    if kind in ("move", "event") and when is None:
        kind = "fyi"
    venue = None if (place := (reading.venue or "").strip()[:40]).lower() in _JUNK else place
    # A room change the line plainly states, read by the model as nothing (live, 2026-10-27: "Venue
    # for COSC 451 tomorrow is LAB 4" came back as noise). The rules back it as the phone's do.
    if kind in ("fyi", "noise") and text and unit and _VENUE_CUE.search(text):
        if (room := _room_in(text, unit)) is not None:
            kind, venue = "venue", room
            reading = reading.model_copy(update={"confidence": max(float(reading.confidence), 0.5)})
    return {
        "kind": kind,
        "summary": reading.summary,
        "unit": unit,
        "title": (reading.title or "").strip()[:40] or None,
        "date": day,
        "time": when,
        "venue": venue,
        "needs_reply": bool(reading.needs_reply) and kind == "ask",
        "confidence": round(
            float(reading.confidence)
            if text is None or _backed(kind, text, group, when)
            else min(float(reading.confidence), 0.3),
            2,
        ),
        "skipped": None,
        "contract": CONTRACT,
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
    calls = settings.llm_daily_calls if hosted else settings.llm_daily_calls_local
    if int(spent.get("calls", 0)) >= calls:
        return f"daily call cap ({calls}) reached"
    if hosted and float(spent.get("usd_day", 0.0)) >= settings.llm_daily_usd:
        return f"daily spend cap (${settings.llm_daily_usd:.2f}) reached"
    if hosted and float(spent.get("usd_total", 0.0)) >= settings.llm_total_usd:
        return f"total spend cap (${settings.llm_total_usd:.2f}) reached"
    return None


def _when(raw: str) -> datetime | None:
    try:
        return datetime.fromisoformat(raw)
    except ValueError:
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
    # His own answers to earlier readings, nearest first (learned.py): how the Dell learns from him.
    taught = learned.render(learned.examples(await learned.load(session, user_id), body.text))
    messages = [{"role": "user", "content": _render(body, taught)}]
    try:
        async with live_request():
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
    earlier = " ".join(h.text for h in body.history)
    out = checked(reading, units, body.timetable, _when(body.now), body.text, earlier, body.group)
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
