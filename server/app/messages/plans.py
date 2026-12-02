"""A plan agreed in a one-to-one chat, read by the model (2026-10-27).

Brian: "I thought this would register as a task ... coz it's something am doing tomorrow ...
improve the message reading and task making engine", about a chat with Peggy in Swahili and
English: "Uko home saa ngapi?" - "Morning hours" - "Ju afterwards me hukuja kwa Linda" - "Nice,
then I'll pass by at around 9am for breakfast" - "Who wakes up at nine". The line-by-line reader
saw each line alone and filed them as questions and news; the plan lives in the thread. So the
thread goes to the model, which says whether it agrees something he will do, with whom, what, and
at what clock time, as the closed [PlanOut].

Python vouches for it before the phone makes a task: the clock time must be one the lines say (a
number, "9am", "nine", or Swahili time), the day is a day word the lines say or else the next time
that clock comes round after the last line, and the title keeps only what the lines back (else
"See <name>"). His own lines reach the phone only when the chat app shows them, so the other
side's words alone ("Who wakes up at nine") may be all there is.
"""

from __future__ import annotations

import logging
import re
from datetime import date, datetime, time, timedelta
from typing import Any

from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import Settings
from app.world import swahili_clock, swahili_day

logger = logging.getLogger(__name__)

ROLE = "extraction"
MIN_CONFIDENCE = 0.6


class ChatLine(BaseModel):
    who: str = Field(description="Who sent it: a name, or 'You' for Brian himself.")
    text: str
    at: str = Field(description="When it was sent, ISO local time.")


class PlanIn(BaseModel):
    chat: str = Field(description="The other person's name, as the chat shows it.")
    lines: list[ChatLine]
    now: str = Field(description="The phone's time, ISO with offset.")


class PlanOut(BaseModel):
    # Field order is the order the model writes (2026-10-27: with the title first, the 4B wrote
    # its reasoning into the title and never reached the clock).
    has_plan: bool = False
    clock: str = ""
    day: str = ""
    title: str = ""
    evidence: str = ""
    confidence: float = Field(default=0.0, ge=0.0, le=1.0)


SYSTEM = (
    "You read a WhatsApp chat between Brian (shown as You) and one other person. Lines may be "
    "English, Swahili or Sheng; Brian's own lines may be missing. Decide whether the chat shows a "
    "plan Brian will do: meeting them, visiting, going somewhere at a time. Answer in JSON only. "
    "clock is the agreed time as HH:MM 24-hour, taken from the lines ('nine' or '9am' in the "
    "morning is 09:00; 'saa tatu asubuhi' is 09:00; 'saa kumi na mbili' is 18:00), or empty if "
    "no time is said. day is today, tomorrow, a weekday, or empty. title is 2 to 6 English words. "
    "evidence copies the line that gives the time."
)


# "p.m." at the end of a line is read too: with a closing \b it fell back to no mark at all.
_CLOCK = re.compile(r"\b([01]?\d|2[0-3])(?::([0-5]\d))?\s*(a\.?m\.?|p\.?m\.?)?(?!\w)", re.IGNORECASE)
_WORDS = {
    "one": 1,
    "two": 2,
    "three": 3,
    "four": 4,
    "five": 5,
    "six": 6,
    "seven": 7,
    "eight": 8,
    "nine": 9,
    "ten": 10,
    "eleven": 11,
    "twelve": 12,
}
_WORD_CLOCK = re.compile(
    r"\b(" + "|".join(_WORDS) + r")(?:\s*(o'?clock|am|pm|thirty))?\b", re.IGNORECASE
)
_DAYS = ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"]
_STOP = {"with", "at", "the", "a", "an", "to", "for", "and", "in", "on", "of", "s", "see", "meet"}


def render(body: PlanIn) -> list[dict[str, str]]:
    lines = []
    for line in body.lines[-12:]:
        try:
            stamp = datetime.fromisoformat(line.at).strftime("%a %H:%M")
        except ValueError:
            stamp = line.at[:16]
        lines.append(f"[{stamp}] {line.who}: {line.text.strip()[:300]}")
    user = f"Chat with {body.chat}\n" + "\n".join(lines)
    return [
        {"role": "system", "content": SYSTEM},
        {"role": "user", "content": user},
    ]


def hours_said(text: str) -> set[int]:
    """Every hour of the day the words can mean: "9am", "9", "nine", "21:00", "saa tatu"."""
    out: set[int] = set()
    for m in _CLOCK.finditer(text):
        h = int(m.group(1))
        mark = (m.group(3) or "").lower().replace(".", "")
        if mark == "pm" and h < 12:
            h += 12
        elif mark == "am" and h == 12:
            h = 0
        out.add(h)
        if not mark and h <= 12:
            out.add((h + 12) % 24)
    for m in _WORD_CLOCK.finditer(text):
        h = _WORDS[m.group(1).lower()]
        out.update({h % 24, (h + 12) % 24})
    sw = swahili_clock(text)
    if sw:
        out.add(int(sw[:2]))
    return out


def vouch(out: PlanOut, body: PlanIn) -> dict[str, Any] | None:
    """The plan as the phone may make a task of it, or None when the lines do not back it."""
    if not out.has_plan or out.confidence < MIN_CONFIDENCE or not out.clock:
        return None
    try:
        clock = time.fromisoformat(out.clock.strip()[:5])
    except ValueError:
        return None
    words = "\n".join(line.text for line in body.lines)
    if clock.hour not in hours_said(words):
        return None
    try:
        now = datetime.fromisoformat(body.now)
    except ValueError:
        return None
    # The day and the half of the day come from the line that says the time, not the chat's last
    # line (2026-12-03): "w'll start at 8:30" sent at 19:54 is that evening's 20:30, and "builders
    # jam at 8:15 p.m." sent on Wednesday is Wednesday's; read at 23:00 both had moved to Thursday.
    anchor = next((line for line in reversed(body.lines) if clock.hour in hours_said(line.text)), None)
    if anchor is None:
        return None
    said = _at(anchor.at, now)
    day_word = _day_from_words(anchor.text.lower(), said.date())
    if day_word is None and is_bare(anchor.text, clock.hour):
        clock = nearest_after(said, clock)
    before = "\n".join(
        line.text
        for line in body.lines
        if said - timedelta(hours=3) <= _at(line.at, now) <= said
    ).lower()
    day = day_word or _day_from_words(before, said.date()) or _next_day(said, clock)
    when = datetime.combine(day, clock, tzinfo=now.tzinfo)
    if when <= now or when > now + timedelta(days=7):
        return None
    title = _backed_title(out.title, words, body.chat)
    evidence = out.evidence.strip()[:300]
    if evidence and evidence.lower() not in words.lower():
        evidence = ""
    return {"title": title, "at": when.isoformat(), "with": body.chat, "evidence": evidence}


def is_bare(text: str, hour: int) -> bool:
    """The line says this hour only as a bare clock ("8:30", "at nine"): no am/pm, no 24-hour form."""
    sw = swahili_clock(text)
    if sw and int(sw[:2]) == hour:
        return False
    h12 = 12 if hour % 12 == 0 else hour % 12
    clocks = list(_CLOCK.finditer(text))
    for m in clocks:
        h = int(m.group(1))
        if (m.group(3) and h % 12 == hour % 12) or (h > 12 and h == hour):
            return False
    if any(int(m.group(1)) == h12 and not m.group(3) for m in clocks):
        return True
    return any(
        _WORDS[m.group(1).lower()] == h12 and not (m.group(2) or "").lower().endswith(("am", "pm"))
        for m in _WORD_CLOCK.finditer(text)
    )


def nearest_after(said: datetime, clock: time) -> time:
    """A bare clock is the next time it comes round after the line was sent: 8:30 at 19:54 is 20:30."""
    am = clock.replace(hour=clock.hour % 12)
    pm = clock.replace(hour=clock.hour % 12 + 12)
    t = said.time().replace(tzinfo=None)
    if am > t:
        return am
    if pm > t:
        return pm
    return am


def _at(raw: str, now: datetime) -> datetime:
    try:
        t = datetime.fromisoformat(raw)
        return t if t.tzinfo else t.replace(tzinfo=now.tzinfo)
    except ValueError:
        return now


def _day_from_words(low: str, base: date) -> date | None:
    if re.search(r"\b(tomorrow|kesho)\b", low):
        return base + timedelta(days=1)
    if re.search(r"\b(today|tonight|leo)\b", low):
        return base
    for i, name in enumerate(_DAYS):
        if re.search(rf"\b{name}\b", low):
            return base + timedelta(days=(i - base.weekday()) % 7 or 7)
    return swahili_day(low, base)


def _next_day(after: datetime, clock: time) -> date:
    """The day that clock next comes round after the last line: "at nine" at 21:22 is tomorrow."""
    same = datetime.combine(after.date(), clock, tzinfo=after.tzinfo)
    return after.date() if same > after else after.date() + timedelta(days=1)


def _backed_title(title: str, words: str, who: str) -> str:
    low = words.lower()
    names = {n.lower() for n in re.findall(r"[A-Za-z]+", who)}
    content = [
        w
        for w in (x.removesuffix("'s") for x in re.findall(r"[a-z']+", title.lower()))
        if w not in _STOP and w not in names
    ]
    if title.strip() and content and all(w in low for w in content):
        return title.strip()[:60]
    return f"See {who}"[:60]


async def read_plan(session: AsyncSession, settings: Settings, body: PlanIn) -> dict[str, Any]:
    from app.brain.model_config import build_brain, load_models, unavailable_reason

    models = await load_models(session, settings)
    if (why := unavailable_reason(models, settings, ROLE)) is not None:
        return {"plan": None, "why": why}
    brain = await build_brain(session, settings)
    # Held to the schema by Ollama itself: through Instructor the 4B wrote its reasoning into the
    # title and left the clock empty (2026-10-27, the first live run).
    out = await brain.reason_schema(render(body), response_model=PlanOut, role=ROLE, max_tokens=400)
    plan = vouch(out, body)
    logger.info(
        "plan in chat with %s: model=%s kept=%s", body.chat[:20], out.has_plan, plan is not None
    )
    return {"plan": plan, "read": out.model_dump()}
