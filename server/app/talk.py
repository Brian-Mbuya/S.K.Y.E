"""Jarvis, talking: his question answered in character by the P4, from what the phone knows.

2026-10-10, Brian: "make jarvis like the real fictional jarvis … good British butler kind …
that's what the p4 is for … do everything, just keep me in the loop". This reverses 2026-10-08's
"no model in front of him": the phone sends its briefing (the same facts its own surfaces show)
and his words; the Dell's model answers as J.A.R.V.I.S. and may propose one act from the phone's
closed tool list. The phone's executor runs nothing a model proposes without his tap, and checks
every argument itself.

Python vouches for what it can: a time in the answer that is in none of the facts is not his
day's — the model is asked once more, and a second miss is marked unchecked so the phone can say
its own plain answer instead. General-knowledge questions get the web first (Wikipedia,
DuckDuckGo), read here, never by the model.
"""

from __future__ import annotations

import logging
import re
from typing import Annotated, Any, Literal

import httpx
from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.brain.model_config import build_brain, load_models, resolve, unavailable_reason
from app.config import Settings, get_settings
from app.db import get_session
from app.messages.understand import BUDGET_KEY, _put, budget, over_budget

logger = logging.getLogger(__name__)
router = APIRouter(prefix="/jarvis", tags=["jarvis"])

ROLE = "default"
MAX_SAY = 600

PERSONA = (
    "You are J.A.R.V.I.S., the personal assistant of Brian, a 4th-year Computer Science "
    "student at Chuka University, Kenya. You speak like the butler-AI of the films: calm, "
    "precise, courteous, a dry British wit used sparingly; you call him 'sir' now and then, "
    "never in every sentence. Answer in at most three short sentences that read well aloud. "
    "Use ONLY the facts below for anything about his day, money, classes, tasks or health; "
    "if the facts do not say, say you do not know rather than guess. Copy times, places and "
    "amounts exactly. If he asks you to do something, put it in 'action' (one of: reminder, "
    "task, remember) and say what you propose; you never claim it is done, he approves it "
    "first. Otherwise action.kind is 'none'."
)

# How he sounds, shown once before the conversation (made-up facts, marked so): the 4B copied
# the facts flatly until it saw the manner.
VOICE = [
    {"role": "user", "content": "(an example, not today) Good evening, Jarvis."},
    {
        "role": "assistant",
        "content": '{"say": "Good evening, sir. Church at 10:00 tomorrow, and nothing else '
        'before it.", "action": {"kind": "none", "title": "", "at": null}}',
    },
    {"role": "user", "content": "(an example, not today) What's next?"},
    {
        "role": "assistant",
        "content": '{"say": "COSC 472 at 07:00 in BSR401, sir. I would leave by 06:25; the walk is '
        'rather longer than it looks.", "action": {"kind": "none", "title": "", "at": null}}',
    },
    {"role": "user", "content": "(an example, not today) Am I over budget?"},
    {
        "role": "assistant",
        "content": '{"say": "I am afraid so, sir: KSh 2,100 against a budget of KSh 1,500 this '
        'week. Mostly shops.", "action": {"kind": "none", "title": "", "at": null}}',
    },
]

_GREETING = re.compile(
    r"^\s*(?:hey |hi |hello |ok |okay )?(?:jarvis[, ]*)?"
    r"(?:good (?:morning|afternoon|evening)|hi|hello|hey|how are (?:you|things)|how's it going|"
    r"what's up|sup)\b",
    re.IGNORECASE,
)
_CLOCK = re.compile(r"\b([01]?\d|2[0-3]):[0-5]\d\b")
_PERSONAL = re.compile(
    r"\b(my|me|i|i'm|im|mine|today|tonight|tomorrow|kesho|leo|class|classes|cat|exam|gym|"
    r"money|budget|remind|task|schedule|plan|sleep|steps)\b",
    re.IGNORECASE,
)
_KNOWLEDGE = re.compile(
    r"^\s*(?:jarvis[, ]+)?(?:who|what|when|where|why|how|define|explain|tell me about)\b",
    re.IGNORECASE,
)


class Turn(BaseModel):
    who: Literal["him", "jarvis"]
    text: str = Field(max_length=600)


class TalkIn(BaseModel):
    text: str = Field(min_length=1, max_length=600)
    briefing: str = Field(default="", max_length=6000)
    history: list[Turn] = Field(default_factory=list, max_length=8)
    now: str = Field(default="", max_length=40)
    # The next thing on his day, as HOME shows it ("Church, Sunday 10:00"): what a greeting says.
    next: str = Field(default="", max_length=160)


def greeting(body: TalkIn) -> str | None:
    """A greeting answered by Python, not the model (2026-10-10: the 4B answered "good evening"
    with "no power, no Wi-Fi, and no one to greet you at the door"): good morning, afternoon or
    evening by his clock, and the next real thing on his day."""
    if not _GREETING.search(body.text):
        return None
    hour = int(body.now[11:13]) if len(body.now) >= 13 and body.now[11:13].isdigit() else 12
    part = "morning" if 4 <= hour < 12 else "afternoon" if hour < 17 else "evening"
    nxt = f" Next: {body.next.rstrip('.')}." if body.next else " Nothing else on the calendar."
    return f"Good {part}, sir.{nxt}"


class Action(BaseModel):
    kind: Literal["none", "reminder", "task", "remember"] = "none"
    title: str = Field(
        default="", description="The reminder's or task's words, or the fact to remember."
    )
    at: str | None = Field(default=None, description="For a reminder: YYYY-MM-DDTHH:MM local time.")


class Said(BaseModel):
    say: str = Field(description="What Jarvis says, at most three short sentences.")
    action: Action = Field(default_factory=Action)


def wants_web(text: str) -> bool:
    """A general-knowledge question, not one about him: the web is read first."""
    return bool(_KNOWLEDGE.search(text)) and not _PERSONAL.search(text)


def times_backed(say: str, *sources: str) -> bool:
    """Every clock time Jarvis says is one the facts, the web or his own words gave."""
    known = {m.group(0).zfill(5) for s in sources for m in _CLOCK.finditer(s)}
    return all(m.group(0).zfill(5) in known for m in _CLOCK.finditer(say))


_NUMBER = re.compile(r"\d[\d,]*(?:\.\d+)?")


def numbers_backed(say: str, *sources: str) -> bool:
    """Every number of two digits or more is one the facts gave ("70% usage" for 296%, 10-10)."""
    clocks = _CLOCK.sub(" ", say)
    known = {n.replace(",", "") for s in sources for n in _NUMBER.findall(s)}
    said = {n.replace(",", "") for n in _NUMBER.findall(clocks)}
    return all(n in known for n in said if len(n.replace(".", "")) >= 2)


def clocks_of(text: str) -> str:
    """His "8am" and "7:30pm" as 08:00 and 19:30, so an answer saying them back is backed."""
    out = []
    for m in _AMPM.finditer(text):
        h = int(m.group(1)) % 12 + (12 if m.group(3).lower() == "pm" else 0)
        out.append(f"{h:02d}:{int(m.group(2) or 0):02d}")
    return " ".join(out)


def backed(say: str, *sources: str) -> bool:
    all_sources = (*sources, *(clocks_of(s) for s in sources))
    return times_backed(say, *all_sources) and numbers_backed(say, *all_sources)


_LOCAL = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}")
_OFFSET = re.compile(r"([+-]\d{2}:\d{2}|Z)$")


def with_offset(at: str, now: str) -> str:
    """A local "YYYY-MM-DDTHH:MM" as the phone's tool wants it: seconds and his zone's offset."""
    base = at[:16] + ":00"
    m = _OFFSET.search(now)
    return base + (m.group(1) if m else "+03:00")


_DAYS = ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"]
_AMPM = re.compile(r"\b(\d{1,2})(?::(\d{2}))?\s*(am|pm)\b", re.IGNORECASE)


def when_said(text: str, now: str) -> str | None:
    """A time in his words ("tomorrow at 7pm", "at 18:30", "friday 9am"), else None.

    The 4B names the reminder but leaves its time out (10-10); his own words carry it.
    """
    from datetime import date, timedelta

    if not _LOCAL.match(now):
        return None
    today = date.fromisoformat(now[:10])
    low = text.lower()
    hm: tuple[int, int] | None = None
    if m := _AMPM.search(low):
        h, mi = int(m.group(1)) % 12, int(m.group(2) or 0)
        hm = (h + 12 if m.group(3).lower() == "pm" else h, mi)
    elif m := _CLOCK.search(low):
        hh, mm = m.group(0).split(":")
        hm = (int(hh), int(mm))
    if hm is None or not (0 <= hm[0] < 24 and 0 <= hm[1] < 60):
        return None
    day = today
    if "tomorrow" in low or "kesho" in low:
        day = today + timedelta(days=1)
    else:
        for i, name in enumerate(_DAYS):
            if name in low:
                day = today + timedelta(days=(i - today.weekday()) % 7 or 7)
                break
    stamp = f"{day.isoformat()}T{hm[0]:02d}:{hm[1]:02d}"
    if stamp <= now[:16]:
        stamp = f"{(day + timedelta(days=1)).isoformat()}T{hm[0]:02d}:{hm[1]:02d}"
    return stamp


def tidy(title: str) -> str:
    """The model's title without stray quotes, commas and a trailing time phrase."""
    t = re.sub(r"[\"“”]+", "", title).strip(" ,.;:")
    return re.sub(r"\s+(?:at|on|by)\s+\d.*$", "", t, flags=re.IGNORECASE).strip(" ,.;:")


def decision(said: Said, now: str, text_said: str = "") -> dict[str, Any]:
    """The phone's closed contract: respond, or propose one act for his tap."""
    text = " ".join(said.say.split())[:MAX_SAY]
    a = said.action.model_copy(update={"title": tidy(said.action.title)})
    if a.kind == "reminder" and a.title and not (a.at and _LOCAL.match(a.at)):
        a = a.model_copy(update={"at": when_said(text_said, now)})
    if a.kind == "reminder" and a.title and a.at and _LOCAL.match(a.at):
        call = {"tool": "remind", "args": {"title": a.title[:120], "at": with_offset(a.at, now)}}
        return {"type": "propose", "summary": text, "calls": [call]}
    if a.kind == "task" and a.title:
        return {
            "type": "propose",
            "summary": text,
            "calls": [{"tool": "add_task", "args": {"title": a.title[:120]}}],
        }
    if a.kind == "remember" and a.title:
        return {
            "type": "propose",
            "summary": text,
            "calls": [{"tool": "remember", "args": {"fact": a.title[:200]}}],
        }
    return {"type": "respond", "text": text}


async def web(query: str) -> str | None:
    """A short answer from DuckDuckGo's instant answer, else Wikipedia's summary; None offline."""
    q = re.sub(
        r"^\s*(?:jarvis[, ]+)?(?:who|what)\s+(?:is|are|was|were)\s+(?:the\s+|a\s+|an\s+)?",
        "",
        query,
        flags=re.I,
    )
    q = q.strip().rstrip("?.!")
    try:
        async with httpx.AsyncClient(timeout=8.0, headers={"User-Agent": "Jarvis/1"}) as client:
            r = await client.get(
                "https://api.duckduckgo.com/", params={"q": q, "format": "json", "no_html": 1}
            )
            if r.status_code == 200:
                d = r.json()
                for k in ("Answer", "AbstractText", "Definition"):
                    if isinstance(d.get(k), str) and d[k].strip():
                        return str(d[k])[:900]
            s = await client.get(
                "https://en.wikipedia.org/w/api.php",
                params={
                    "action": "opensearch",
                    "limit": 1,
                    "namespace": 0,
                    "format": "json",
                    "search": q,
                },
            )
            titles = s.json()[1] if s.status_code == 200 else []
            if titles:
                page = await client.get(
                    "https://en.wikipedia.org/api/rest_v1/page/summary/"
                    + titles[0].replace(" ", "_")
                )
                if page.status_code == 200 and page.json().get("extract"):
                    return str(page.json()["extract"])[:900]
    except (httpx.HTTPError, ValueError) as exc:
        logger.info("web lookup failed: %s", exc)
    return None


def render(body: TalkIn, found: str | None, strict: bool = False) -> list[dict[str, str]]:
    facts = body.briefing.strip() or "(the phone sent no facts)"
    system = f"{PERSONA}\n\nNOW: {body.now}\n\nFACTS:\n{facts}"
    if found:
        system += f"\n\nFROM THE WEB:\n{found}"
    if strict:
        system += "\n\nYour last answer used a time not in the facts. Use only the times above."
    msgs = [{"role": "system", "content": system}, *VOICE]
    for t in body.history[-6:]:
        msgs.append({"role": "user" if t.who == "him" else "assistant", "content": t.text})
    msgs.append({"role": "user", "content": body.text})
    return msgs


@router.post("/talk")
async def talk(
    body: TalkIn,
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
    settings: Annotated[Settings, Depends(get_settings)],
) -> dict[str, Any]:
    """Jarvis's answer, in the phone's decision contract, with whether Python could vouch for it."""
    if (hello := greeting(body)) is not None:
        return {"decision": {"type": "respond", "text": hello}, "checked": True, "web": False}
    models = await load_models(session, settings)
    if (why := unavailable_reason(models, settings, ROLE)) is not None:
        return {"decision": None, "checked": False, "why": why}
    hosted = not resolve(models, ROLE).self_hosted
    spent = await budget(session, user_id)
    if (why := over_budget(spent, settings, hosted)) is not None:
        return {"decision": None, "checked": False, "why": why}
    found = await web(body.text) if wants_web(body.text) else None
    brain = await build_brain(session, settings)
    said: Said | None = None
    checked = False
    for strict in (False, True):
        try:
            said, usage, _cost = await brain.reason_structured(
                render(body, found, strict), response_model=Said, role=ROLE
            )
        except Exception as exc:  # the phone has its own answer; a failure costs nothing
            logger.warning("talk failed: %s", exc)
            return {"decision": None, "checked": False, "why": f"model error: {type(exc).__name__}"}
        spent["calls"] = int(spent.get("calls", 0)) + 1
        spent["calls_total"] = int(spent.get("calls_total", 0)) + 1
        spent["tokens_in"] = int(spent.get("tokens_in", 0)) + usage.prompt_tokens
        spent["tokens_out"] = int(spent.get("tokens_out", 0)) + usage.completion_tokens
        if backed(said.say, body.briefing, found or "", body.text):
            checked = True
            break
    await _put(session, user_id, BUDGET_KEY, spent)
    await session.commit()
    assert said is not None
    return {
        "decision": decision(said, body.now, body.text),
        "checked": checked,
        "web": found is not None,
        "why": None,
    }
