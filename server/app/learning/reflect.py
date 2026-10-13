"""Skye's night: the P4 reads his day and proposes what Skye should learn (2026-10-13).

Brian: "i hope skye is using the p4, cause its currently idle, does it even process my stuff …
train it to use my data to know what i want, even ask questions if there's gaps in the data". It
was not: three message reads since 9 Oct. Now the phone sends yesterday once a morning as a digest
it built from its own sensors (the stays and the apps used at each, the stretches at home, steps,
pulse, sleep, how many messages each chat sent, what Skye knows and what it cannot explain), and
the P4 says the day back and proposes up to two things to learn.

Python keeps only what the digest backs: a sentence with a time or number the digest does not hold
is dropped, and a proposal is kept only for a place or a stretch the phone listed as unexplained,
with a value from Skye's closed lists. A proposal is never a fact: the phone asks him, with the
P4's guess first, and only his answer makes it one.
"""

from __future__ import annotations

import logging
import re
from typing import Annotated, Any

from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.brain.model_config import build_brain, load_models, resolve, unavailable_reason
from app.config import Settings, get_settings
from app.db import get_session
from app.messages.understand import BUDGET_KEY, _put, budget, over_budget
from app.talk import backed

logger = logging.getLogger(__name__)
router = APIRouter(prefix="/learning", tags=["learning"])

ROLE = "default"

# The phone's closed lists (android brain/Learner.kt): what a place is for, what a home stretch is.
PURPOSES = ["Studying", "Training", "Hanging out", "Work or a club", "Errands", "Something else"]
DOINGS = ["Gaming", "Studying", "Resting", "Cooking and chores", "It varies"]


class Stay(BaseModel):
    place: str = Field(max_length=60)
    start: str = Field(max_length=5)
    end: str = Field(max_length=5)
    minutes: int = Field(ge=0, le=24 * 60)
    apps: dict[str, int] = Field(default_factory=dict)


class HomeStretch(BaseModel):
    key: str = Field(max_length=40)
    minutes: int = Field(ge=0, le=24 * 60)
    apps: dict[str, int] = Field(default_factory=dict)


class Digest(BaseModel):
    day: str = Field(max_length=40)
    stays: list[Stay] = Field(default_factory=list, max_length=40)
    home: list[HomeStretch] = Field(default_factory=list, max_length=8)
    steps: int | None = None
    resting_pulse: int | None = None
    usual_resting: int | None = None
    peak_pulse: int | None = None
    sleep_minutes: int | None = None
    chats: dict[str, int] = Field(default_factory=dict)
    known: dict[str, str] = Field(default_factory=dict)
    # "place:KINGS", "band:classday|EVENING": what Skye cannot explain yet; the only keys a
    # proposal may name.
    open: list[str] = Field(default_factory=list, max_length=12)


class Proposal(BaseModel):
    key: str = Field(description="One of the unexplained keys, exactly as listed.")
    value: str = Field(description="One value from that key's list, exactly as written.")
    because: str = Field(default="", description="One short reason from the day's facts.")


class Reflection(BaseModel):
    summary: str = Field(
        description="His day in two or three short sentences, to him, only from the facts."
    )
    proposals: list[Proposal] = Field(default_factory=list, description="At most two.")


def hm(minutes: int) -> str:
    """90 → "1 h 30 min": the digest says durations as the summary will."""
    h, m = divmod(minutes, 60)
    return f"{h} h {m} min" if h and m else f"{h} h" if h else f"{m} min"


_APP_WORDS = {
    "study": "study apps",
    "game": "games",
    "social": "social apps",
    "other": "other apps",
}


def _apps(apps: dict[str, int]) -> str:
    used = [
        f"{_APP_WORDS.get(k, k)} {v} min"
        for k, v in sorted(apps.items(), key=lambda kv: -kv[1])
        if v > 0
    ]
    return "; on the phone: " + ", ".join(used) if used else ""


_DAY_WORDS = {"classday": "class-day", "weekend": "weekend", "free": "free-day"}
_BANDS = {
    "MORNING": ("morning", "08:00–12:00"),
    "AFTERNOON": ("afternoon", "12:00–17:00"),
    "EVENING": ("evening", "17:00–21:00"),
    "LATE": ("late night", "21:00–24:00"),
}


def stretch(key: str) -> str:
    """ "classday|EVENING" → "class-day evening (17:00–21:00)": how the model and he read it."""
    day, _, band = key.partition("|")
    part, hours = _BANDS.get(band, (band.lower(), ""))
    return f"{_DAY_WORDS.get(day, day)} {part}" + (f" ({hours})" if hours else "")


def _place(key: str) -> str:
    return key.replace("_", " ").title()


def facts(d: Digest) -> str:
    """The digest as lines of facts: what the model reads and what Python checks it against."""
    lines = [f"Day: {d.day}"]
    if d.stays:
        lines.append("Where he was:")
        lines += [
            f"- {_place(s.place)} {s.start}–{s.end} ({hm(s.minutes)}){_apps(s.apps)}"
            for s in d.stays
        ]
    if d.home:
        lines.append("Long stretches at home:")
        lines += [f"- {stretch(h.key)}: {hm(h.minutes)}{_apps(h.apps)}" for h in d.home]
    body = []
    if d.steps is not None:
        body.append(f"steps {d.steps:,}")
    if d.resting_pulse is not None:
        usual = f" (usual {d.usual_resting})" if d.usual_resting else ""
        body.append(f"resting pulse {d.resting_pulse}{usual}")
    if d.peak_pulse is not None:
        body.append(f"highest pulse {d.peak_pulse}")
    if d.sleep_minutes is not None:
        body.append(f"slept {hm(d.sleep_minutes)}")
    if body:
        lines.append("Body: " + "; ".join(body))
    if d.chats:
        top = sorted(d.chats.items(), key=lambda kv: -kv[1])[:8]
        lines.append("Chats: " + "; ".join(f"{c} {n} messages" for c, n in top))
    if d.known:
        lines.append("Skye already knows: " + "; ".join(f"{k} = {v}" for k, v in d.known.items()))
    return "\n".join(lines)


def choices(key: str) -> list[str]:
    return PURPOSES if key.startswith("place:") else DOINGS if key.startswith("band:") else []


SYSTEM = (
    "You are Skye, Brian's personal assistant, reading back his day from the phone's sensors. "
    "Write 'summary': three short sentences to him ('you'), only from the facts given; "
    "copy times, places and numbers exactly; no advice, no guesses about feelings. Then "
    "'proposals': for at most two of the UNEXPLAINED keys, what you think it is, as {key, "
    "value, because}, with value copied exactly from that key's list and 'because' naming a "
    "fact (the apps used there, the time, how long). Propose nothing the facts do not suggest; "
    "an empty list is fine."
)


def render(d: Digest) -> list[dict[str, str]]:
    def named(k: str) -> str:
        return _place(k[6:]) if k.startswith("place:") else f"{stretch(k[5:])} at home"

    opened = "\n".join(
        f"- {k} ({named(k)}): one of {', '.join(choices(k))}" for k in d.open if choices(k)
    )
    user = facts(d) + ("\n\nUNEXPLAINED (propose only for these):\n" + opened if opened else "")
    return [{"role": "system", "content": SYSTEM}, {"role": "user", "content": user}]


_SENTENCE = re.compile(r"[^.!?]+[.!?]?")


def vouch(r: Reflection, d: Digest) -> tuple[str, list[dict[str, str]]]:
    """What Python keeps: the sentences the facts back, and proposals for open keys with listed
    values."""
    source = facts(d)
    kept = [s.strip() for s in _SENTENCE.findall(r.summary) if s.strip() and backed(s, source)]
    summary = " ".join(kept[:4])
    proposals: list[dict[str, str]] = []
    for p in r.proposals:
        key = p.key.strip()
        value = next((c for c in choices(key) if c.lower() == p.value.strip().lower()), None)
        if key in d.open and value and all(q["key"] != key for q in proposals):
            because = p.because.strip()[:160]
            proposals.append(
                {"key": key, "value": value, "because": because if backed(because, source) else ""}
            )
    return summary, proposals[:2]


@router.post("/reflect")
async def reflect(
    body: Digest,
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
    settings: Annotated[Settings, Depends(get_settings)],
) -> dict[str, Any]:
    """His day said back and what to learn, vouched for by Python; nothing when the model is off."""
    models = await load_models(session, settings)
    if (why := unavailable_reason(models, settings, ROLE)) is not None:
        return {"summary": "", "proposals": [], "why": why}
    hosted = not resolve(models, ROLE).self_hosted
    spent = await budget(session, user_id)
    if (why := over_budget(spent, settings, hosted)) is not None:
        return {"summary": "", "proposals": [], "why": why}
    brain = await build_brain(session, settings)
    try:
        out, usage, _cost = await brain.reason_structured(
            render(body), response_model=Reflection, role=ROLE
        )
    except Exception as exc:  # the phone tries again later; a failure costs nothing
        logger.warning("reflect failed: %s", exc)
        return {"summary": "", "proposals": [], "why": f"model error: {type(exc).__name__}"}
    spent["calls"] = int(spent.get("calls", 0)) + 1
    spent["calls_total"] = int(spent.get("calls_total", 0)) + 1
    spent["tokens_in"] = int(spent.get("tokens_in", 0)) + usage.prompt_tokens
    spent["tokens_out"] = int(spent.get("tokens_out", 0)) + usage.completion_tokens
    await _put(session, user_id, BUDGET_KEY, spent)
    await session.commit()
    summary, proposals = vouch(out, body)
    logger.info(
        "reflect day=%s kept=%d/%d proposals=%d",
        body.day,
        len(summary),
        len(out.summary),
        len(proposals),
    )
    return {"summary": summary, "proposals": proposals, "why": None}
