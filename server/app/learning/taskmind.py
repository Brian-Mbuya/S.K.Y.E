"""The P4 decides whether a message is a task for him, and names it (2026-11-04, step 2 of "make
Skye do it on her own").

Of the 12 tasks messages made in the week to 3 Nov he marked 5 as not tasks and cleared 5 more. The
phone's model gives one word and rules cut the line into a title, so slang stayed untranslated and a
phone number could become a name. Here the P4 reads the line with its chat and answers the question
that matters: does someone want something from him, and what. It writes the name. His answers and
his own renames go in front of it as examples, so it learns from him and not from a person tuning
rules.

Python vouches, as everywhere: no phone number or link in a name, and every number or capitalised
name in it must come from the message, its chat or its earlier lines. A name it will not vouch for
is no task. The phone's executor still creates the task; nothing here reaches his list directly.
"""

from __future__ import annotations

import json
import logging
import re
from typing import Annotated, Any

from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.brain.model_config import brain_unavailable, build_brain
from app.config import Settings, get_settings
from app.db import get_session
from app.learning.live import live_request
from app.messages import learned
from app.messages.understand import _pref

logger = logging.getLogger(__name__)
router = APIRouter(prefix="/learning", tags=["learning"])

ROLE = "default"
EVENTS_PART = "phone_memory:events"
MAX_RENAMES = 4
MAX_WORDS = 9
PHONE = re.compile(r"\+?\d[\d\s-]{6,}\d")
LINK = re.compile(r"https?://|www\.|\.com\b|\.ke\b", re.IGNORECASE)
NUMBER = re.compile(r"\d+")
NAME = re.compile(r"\b[A-Z][a-z]{2,}\b")
# A name that says nothing is no name: "Send Eric something" for a line it did not understand.
VAGUE = re.compile(
    r"\b(something|someone|somebody|anything|stuff|things?|message)\b", re.IGNORECASE
)
HIS_NAMES = re.compile(r"\b(brian|mbuya|otieno)\b|@all\b", re.IGNORECASE)

PROMPT = """You decide whether ONE chat message gives Brian a task, and name it. Brian is a \
student \
at Chuka University, Kenya. Messages mix English, Swahili and Sheng.

Most messages are NOT tasks. Say yes only if the words plainly ask Brian to do a specific \
thing he has not \
done yet and could forget: send, bring, pay, make, edit, fill in. If you cannot say exactly \
what and for whom, \
or the message is unclear to you, it is not a task. Read the earlier lines to see who is \
speaking to whom.

It is NOT a task:
- jokes, teasing, chat, feelings, greetings, plans he is only talking about
- the sender talking about himself or herself ("I'd rather have a cheap PC", "I'm looking for \
it")
- a question that only needs a reply in the chat
- a reply to him ("yes please", "sawa", "I'll try")
- something the sender will do, or what someone else should do
- adverts, bills, company messages, posts to a whole group that do not name him

The title is a short command in plain English, 3 to 7 words: translate Swahili and Sheng, and \
name the \
person when it helps. Never copy the message. Examples:
"Bro nitumie zile notes za 435 leo" from Eric -> task, "Send Eric the COSC 435 notes"
"Niko na njaa sana" -> no task
"Tuma ile picha" from Mel -> task, "Send Mel the picture"
"Unaenda kesho?" -> no task, it only needs a reply
"Kulienda aje?" -> no task, it only needs a reply
"Nimechoka na hii kazi" -> no task
"Dear customer, pay your bill to avoid disconnection" from a company -> no task"""


class Earlier(BaseModel):
    sender: str | None = Field(default=None, max_length=80)
    text: str = Field(max_length=600)


class TaskIn(BaseModel):
    text: str = Field(min_length=1, max_length=1200)
    chat: str = Field(default="", max_length=120)
    group: bool = False
    sender: str | None = Field(default=None, max_length=80)
    history: list[Earlier] = Field(default_factory=list, max_length=6)


class TaskRead(BaseModel):
    meaning: str = Field(
        default="", description="Under 12 words in English: who wants what from whom."
    )
    for_him: bool = Field(description="True only if Brian himself is asked to do a specific thing.")
    title: str | None = Field(default=None, description="The command, 3 to 7 words, else null.")


def vouch(title: str, body: TaskIn) -> str | None:
    """Why this name may not stand, or None. Its numbers and names must come from the message."""
    words = title.split()
    if not 2 <= len(words) <= MAX_WORDS:
        return "length"
    if PHONE.search(title) or LINK.search(title):
        return "a number or link for a name"
    if VAGUE.search(title):
        return "it does not say what"
    source = " ".join([body.text, body.chat, body.sender or "", *(h.text for h in body.history)])
    source += " " + " ".join(h.sender or "" for h in body.history)
    low = source.lower()
    for n in NUMBER.findall(title):
        if n not in source:
            return f"the number {n} is not in the message"
    # The first word is a command's capital, not a name.
    for name in NAME.findall(" ".join(words[1:])):
        if name.lower() not in low and name not in {"Brian"}:
            return f"the name {name} is not in the message"
    return None


async def renames(session: AsyncSession, user_id: str) -> list[tuple[str, str]]:
    """His own renames of tasks messages made, newest last: the phone's backup carries them."""
    row = await _pref(session, user_id, EVENTS_PART)
    data = row.value.get("data") if row is not None and isinstance(row.value, dict) else None
    out: list[tuple[str, str]] = []
    for e in data if isinstance(data, list) else []:
        if isinstance(e, dict) and e.get("type") == "TaskRenamed":
            ctx = e.get("ctx")
            if isinstance(ctx, str):
                try:
                    ctx = json.loads(ctx)
                except ValueError:
                    continue
            if isinstance(ctx, dict) and ctx.get("from") and ctx.get("to"):
                out.append((str(ctx["from"])[:80], str(ctx["to"])[:80]))
    return out[-MAX_RENAMES:]


def render(body: TaskIn, taught: str, named: list[tuple[str, str]], strict: str = "") -> str:
    earlier = "\n".join(f"{h.sender or '?'}: {h.text[:300]}" for h in body.history[-4:])
    names = "\n".join(f'"{a}" -> he renamed it "{b}"' for a, b in named)
    return (
        f"{PROMPT}{taught}"
        + (f"\n\nHow Brian renamed tasks you named:\n{names}" if names else "")
        + f"\n\nChat: {body.chat or 'a chat'} ({'group' if body.group else 'one to one'})"
        + f"\nEarlier lines:\n{earlier or '(none)'}"
        + f"\n\nTHE MESSAGE from {body.sender or body.chat or '?'}: {body.text}"
        + (f"\n\n{strict}" if strict else "")
    )


async def read(
    session: AsyncSession, settings: Settings, user_id: str, body: TaskIn, *, exam: bool = False
) -> dict[str, Any]:
    """{"task": bool, "title": ...}; "task" is None when the P4 could not be asked (ask again).
    In her exam (``exam``) she does not get to look up his own answer to the line."""
    # A post to a whole group is his only if it names him: the 4B took "register guys" as his.
    if body.group and not HIS_NAMES.search(body.text):
        return {"task": False, "title": None, "why": "a post to the group that does not name him"}
    answers = await learned.load(session, user_id)
    if not exam:
        for a in answers:
            if a.get("text") == body.text[:600] and learned.truth(a) != "task":
                return {"task": False, "title": None, "why": "he said this line is not a task"}
    if (why := await brain_unavailable(session, settings, role=ROLE)) is not None:
        return {"task": None, "title": None, "why": str(why)}
    brain = await build_brain(session, settings)
    taught = learned.render(learned.examples(answers, body.text))
    named = await renames(session, user_id)
    strict = ""
    for _ in range(2):
        try:
            async with live_request():
                out, _usage, _cost = await brain.reason_structured(
                    [{"role": "user", "content": render(body, taught, named, strict)}],
                    response_model=TaskRead,
                    role=ROLE,
                )
        except Exception as exc:
            logger.warning("task read failed: %s", exc)
            return {"task": None, "title": None, "why": f"model error: {type(exc).__name__}"}
        if not out.for_him or not (out.title or "").strip():
            return {"task": False, "title": None, "why": out.meaning[:120]}
        title = " ".join(str(out.title).split()).rstrip(".")
        why = vouch(title, body)
        if why is None:
            return {"task": True, "title": title[:80], "why": out.meaning[:120]}
        logger.info("task name refused (%s)", why)
        strict = f"Your last title was refused: {why}. Use only names and numbers from the message."
    return {"task": False, "title": None, "why": "no name it could stand behind"}


@router.post("/task-read")
async def task_read(
    body: TaskIn,
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
    settings: Annotated[Settings, Depends(get_settings)],
) -> dict[str, Any]:
    return await read(session, settings, user_id, body)
