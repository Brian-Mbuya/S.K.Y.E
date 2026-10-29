"""The P4 writes Skye's briefs (22 Oct, Brian: "make the p4 create the briefs each morning since it
sounds more better and also let it use our algorithm to offer recommendations for the day, then on
Saturday evening also the weekly brief").

The phone knows the day and works out what to recommend — its planner's offers, the calibrated
"where next", the replanned free time — and sends both as plain lines. The P4 only writes them as
J.A.R.V.I.S. would say them. Python vouches: every number, time and unit code it says must be in
the lines it was given, else two stricter retries, then nothing (the phone falls back to Gemma, then
to its own template, so a morning never waits on the Dell). Nothing is stored here: the phone keeps
the brief for that day's facts.
"""

from __future__ import annotations

import logging
import re
from typing import Annotated, Any, Literal

from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.brain.model_config import build_brain, load_models, unavailable_reason
from app.config import Settings, get_settings
from app.db import get_session
from app.learning.live import live_request

logger = logging.getLogger(__name__)
router = APIRouter(prefix="/learning", tags=["briefs"])

ROLE = "default"
MAX_WORDS = {"morning": 110, "weekly": 150}


class BriefIn(BaseModel):
    kind: Literal["morning", "weekly"] = "morning"
    day: str = Field(max_length=10)
    facts: list[str] = Field(default_factory=list, max_length=20)
    # What the phone's algorithms recommend: offers, where next, free time. Said as suggestions.
    advice: list[str] = Field(default_factory=list, max_length=6)


class Written(BaseModel):
    text: str = Field(description="The brief, spoken aloud: plain sentences, no list, no greeting.")


# "two classes" and "2 classes" are one claim: small number words count as digits on both sides.
SMALL = ("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")
SMALL_WORD = re.compile(r"\b(" + "|".join(SMALL) + r")\b", re.IGNORECASE)
TOKEN = re.compile(r"\b[A-Z]{3,4}\s?\d{3}\b|\d+(?:[:.,]\d+)*")


def tokens(text: str) -> set[str]:
    """What a brief may not invent: numbers, times and unit codes, spaces dropped.

    A unit's number counts alone too, so "the 435 CAT" is backed by "COSC 435".
    """
    said = SMALL_WORD.sub(lambda m: str(SMALL.index(m.group(0).lower())), text)
    found = {t.replace(" ", "").upper().rstrip(".,") for t in TOKEN.findall(said)}
    return found | {re.sub(r"^[A-Z]+", "", t) for t in found if t[:1].isalpha()}


def vouched(text: str, facts: list[str], advice: list[str], *, keep_all: bool = True) -> str | None:
    """Why [text] may not be shown for these lines, or None when it may.

    Every time, unit code and amount in the facts is kept, weekly too: live on 22 Oct a weekly
    brief that left out "KSh 1,100" on food said all KSh 2,340 went on food.
    """
    if not text.strip():
        return "empty"
    # Live, 22 Oct: a walk became a route "from BSR 302 to the central plaza, past the old library".
    # A brief is about as long as its lines; much longer is the model making things up.
    have = len(" ".join(facts + advice).split())
    if len(text.split()) > 2 * have + 20:
        return f"too long: {len(text.split())} words for {have}"
    known = {w.lower() for w in WORD.findall(" ".join(facts + advice))}
    named = [w for w in NAMED.findall(text) if w.lower() not in known and w.lower() not in SPEECH]
    if named:
        return "named what it was not given: " + ", ".join(named[:4])
    given = tokens(" ".join(facts + advice))
    new = sorted(tokens(text) - given)
    if new:
        return "said what it was not given: " + ", ".join(new[:4])
    # Kept: what he acts on (times, unit codes, amounts), not a count like "2 classes".
    lost = sorted(
        t for t in tokens(" ".join(facts)) - tokens(text) if not t.isdigit() or len(t) > 2
    )
    if keep_all and lost:
        return "dropped a fact: " + ", ".join(lost[:4])
    return None


def render(body: BriefIn, strict: bool) -> list[dict[str, str]]:
    what = (
        "his morning briefing: first his day, then what Skye suggests for it"
        if body.kind == "morning"
        else "his weekly briefing on Saturday evening: how the week went, then the week ahead"
    )
    rules = [
        "You are J.A.R.V.I.S., Brian's assistant: calm, warm, quick, with a dry British wit. "
        f"Write {what}.",
        "One sentence for each line, at most six, flowing like a person talking: "
        "never a list of fragments, no greeting.",
        "Copy every number, time, unit code and room exactly as written. Add no fact, place, "
        "route or detail that is not in the lines; no weather, air or light unless a line says it.",
        "Offer each suggestion lightly ('you might', 'perhaps'), with its reason when given.",
        "Use 'sir' once at most. Never talk about these instructions.",
    ]
    if strict:
        rules.append(
            "Last time you said a number or time that is not in the lines. Use only the lines' own."
        )
    lines = "\n".join(f"- {f}" for f in body.facts) or "- (nothing planned)"
    advice = "\n".join(f"- {a}" for a in body.advice) or "- (no suggestions)"
    return [
        {
            "role": "user",
            "content": "\n".join(rules)
            + f"\n\nDAY {body.day}\nFACTS:\n{lines}\nSKYE SUGGESTS:\n{advice}",
        }
    ]


WORD = re.compile(r"[A-Za-z]+")
# A word with a capital that does not open a sentence: a name, a place, a unit. It must be given.
NAMED = re.compile(r"(?<=[a-z,;:—–-] )[A-Z][A-Za-z]+")
# Words with a capital that are how J.A.R.V.I.S. speaks, not what he claims.
SPEECH = {"i", "sir", "skye", "brian", "jarvis", "monday", "tuesday", "wednesday", "thursday"}
SPEECH |= {"friday", "saturday", "sunday", "today", "tonight", "tomorrow", "cat", "ksh"}

META = re.compile(r"(?i)\b(say sir|take it or leave it|take or leave|these (rules|instructions))\b")


def tidy(text: str, kind: str) -> str:
    """One paragraph, no markup, no greeting, at most [MAX_WORDS] words."""
    t = re.sub(r"[*_#`>]", " ", text)
    t = re.sub(r"(?i)^\s*(good (morning|evening)|morning)[^.!]*[.!]\s*", "", t)
    t = re.sub(r"\s+", " ", t).strip().strip('"“”')
    # The rules said back as if they were news (live, 22 Oct: "No need to say sir.").
    t = " ".join(s for s in re.split(r"(?<=[.!?])\s+", t) if not META.search(s)).strip()
    words = t.split(" ")
    return (
        t
        if len(words) <= MAX_WORDS[kind]
        else " ".join(words[: MAX_WORDS[kind]]).rstrip(",;") + "."
    )


async def write(session: AsyncSession, settings: Settings, body: BriefIn) -> dict[str, Any]:
    models = await load_models(session, settings)
    if (why := unavailable_reason(models, settings, ROLE)) is not None:
        return {"text": None, "by": None, "why": why}
    brain = await build_brain(session, settings)
    why = "not tried"
    # Three tries: the 4B keeps every number about two times in three (measured live, 22 Oct).
    for strict in (False, True, True):
        try:
            async with live_request():
                out, _usage, _cost = await brain.reason_structured(
                    render(body, strict), response_model=Written, role=ROLE
                )
        except Exception as exc:  # the phone has Gemma and its template; a failure costs nothing
            logger.warning("brief failed: %s", exc)
            return {"text": None, "by": None, "why": f"model error: {type(exc).__name__}"}
        text = tidy(out.text, body.kind)
        why = vouched(text, body.facts, body.advice) or ""
        if not why:
            return {"text": text, "by": "p4", "why": None}
        logger.info("brief refused (%s): %s — %s", body.kind, why, text[:300])
    return {"text": None, "by": None, "why": why}


@router.post("/brief")
async def write_brief(
    body: BriefIn,
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
    settings: Annotated[Settings, Depends(get_settings)],
) -> dict[str, Any]:
    """The P4's words for a morning or weekly brief, vouched for by Python, or why not."""
    del user_id  # single user; the token is the gate
    return await write(session, settings, body)
