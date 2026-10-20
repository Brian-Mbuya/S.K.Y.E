"""Skye's night: the P4 reads his day and proposes what Skye should learn (2026-10-13).

Brian: "i hope skye is using the p4, cause its currently idle, does it even process my stuff …
train it to use my data to know what i want, even ask questions if there's gaps in the data". It
was not: three message reads since 9 Oct. The phone builds each day's digest from its own sensors
(the stays and the apps used at each, the stretches at home, steps, pulse, sleep, how many
messages each chat sent, what Skye knows and what it cannot explain), and the P4 says the day back
and proposes up to two things to learn.

Durable since 14 Oct (Brief v2, milestone 1): nothing waits on a live reply. The phone queues each
finished day through the outbox (``digests.py`` stores it, no model call); ``run_backlog`` reads
the backlog oldest first on start and every six hours, behind the guardian's heat check and after
any live request; the phone fetches the results and keeps its own copy.

Python keeps only what the digest backs: a sentence with a time or number the digest does not hold
is dropped, and a proposal is kept only for a place or a stretch the phone listed as unexplained,
with a value from Skye's closed lists. A proposal is never a fact: the phone asks him, with the
P4's guess first, and only his answer makes it one.
"""

from __future__ import annotations

import asyncio
import json
import logging
import re
from collections.abc import Awaitable, Callable
from datetime import UTC, datetime, timedelta
from typing import Any

from pydantic import BaseModel, Field
from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.model_config import build_brain, load_models, resolve, unavailable_reason
from app.config import Settings
from app.learning.live import busy
from app.messages.understand import BUDGET_KEY, _put, budget, over_budget
from app.models import DayDigest
from app.talk import backed

logger = logging.getLogger(__name__)

# Its own role (Brief v2): a copy of default today, so a heavier reflection model never slows talk.
ROLE = "reflect"

# The phone's closed lists (android brain/Learner.kt): what a place is for, what a home stretch is.
PURPOSES = ["Studying", "Training", "Hanging out", "Work or a club", "Errands", "Something else"]
DOINGS = ["Gaming", "Studying", "Resting", "Cooking and chores", "It varies"]


class Stay(BaseModel):
    place: str = Field(max_length=60)
    start: str = Field(max_length=5)
    end: str = Field(max_length=5)
    minutes: int = Field(ge=0, le=24 * 60)
    apps: dict[str, int] = Field(default_factory=dict)
    # His pulse at its highest there (14 Oct: a field at 168 is training, not hanging out).
    peak_pulse: int | None = Field(default=None, ge=30, le=230)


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
    # "02:10–06:40": when the phone took no readings (HiOS holds background work back), so the
    # day says nothing about those hours (Brief v2, tick gaps).
    quiet: list[str] = Field(default_factory=list, max_length=24)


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


# His age, in his own words (19 Oct: "am 21"), and the published guidance for it the P4 judges his
# body by (19 Oct, Brian: "use healthy stuff to optimize my body and day ... is 6 hours enough"):
# US National Sleep Foundation, ages 18-25: 7-9 hours. Given as a fact, so a sentence comparing his
# night with it is backed (no other numbers: they would vouch for made-up ones).
HIS_AGE = 21
GUIDANCE = (
    f"Guidance for his age ({HIS_AGE}): 7–9 h of sleep a night (National Sleep Foundation, "
    "ages 18–25)."
)


def facts(d: Digest) -> str:
    """The digest as lines of facts: what the model reads and what Python checks it against."""
    lines = [f"Day: {d.day}"]
    if d.stays:
        lines.append("Where he was:")
        lines += [
            f"- {_place(s.place)} {s.start}–{s.end} ({hm(s.minutes)}){_apps(s.apps)}"
            + (f"; pulse up to {s.peak_pulse}" if s.peak_pulse else "")
            for s in d.stays
        ]
    if d.home:
        # A block is hours on the clock, not a stay (14 Oct: "you were at home from 08:00 to
        # 12:00, then 12:00 to 17:00" while he was at Hillside from 16:53): said as how much of
        # it he was home for.
        lines.append(
            "Time at home, by block of the day (a block is a span of the clock, not a stay):"
        )
        for h in d.home:
            block = stretch(h.key).replace(" (", " block (", 1)
            lines.append(f"- {block}: {hm(h.minutes)} of it at home{_apps(h.apps)}")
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
        lines.append(GUIDANCE)
    if d.chats:
        top = sorted(d.chats.items(), key=lambda kv: -kv[1])[:8]
        lines.append("Chats: " + "; ".join(f"{c} {n} messages" for c, n in top))
    if d.known:
        lines.append("Skye already knows: " + "; ".join(f"{k} = {v}" for k, v in d.known.items()))
    if d.quiet:
        lines.append(
            "No readings (the phone was not checking; say nothing about these hours): "
            + ", ".join(d.quiet)
        )
    return "\n".join(lines)


def choices(key: str) -> list[str]:
    return PURPOSES if key.startswith("place:") else DOINGS if key.startswith("band:") else []


SYSTEM = (
    "You are Skye, Brian's personal assistant, reading back his day from the phone's sensors. "
    "Write 'summary': three short sentences to him ('you'), only from the facts given; "
    "copy times, places and numbers exactly; no advice, no guesses about feelings. A block of "
    "the day is a span of the clock: say how long of it he was home, never 'at home from' its "
    "start 'to' its end. Then "
    "'proposals': for at most two of the UNEXPLAINED keys, what you think it is, as {key, "
    "value, because}, with value copied exactly from that key's list and 'because' naming a "
    "fact (the apps used there, the time, how long). Guess only where one thing fills most of "
    "the time (games for most of a block, study apps for most of a stay); a little phone use "
    "says nothing about what he did, so then propose nothing for that key. An empty list is "
    "fine."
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
_STAY_SPAN = re.compile(
    r"\b(?:from|between)\s+(\d{1,2}:\d{2})\s*(?:to|–|-|until|and)\s*(\d{1,2}:\d{2})"
)
_DURATION = re.compile(r"\b\d+\s*(?:h|hours?|min|minutes?)\b")
_CLAUSE = re.compile(r"[,;]|\bthen\b")
_BLOCK_EDGES = {(hours.split("–")[0], hours.split("–")[1]) for _, hours in _BANDS.values()}


def block_as_stay(sentence: str, d: Digest) -> bool:
    """ "At home from 08:00 to 12:00": a block's edges said as a stay — no stay ran edge to edge
    and the clause gives no time spent. "Home for 3 h 59 min in the morning block (08:00–12:00)"
    and "3 h 59 min from 08:00 to 12:00" say the block as a block."""
    stays = {(s.start, s.end) for s in d.stays}
    for m in _STAY_SPAN.finditer(sentence):
        pair = (m.group(1).zfill(5), m.group(2).zfill(5))
        if pair not in _BLOCK_EDGES or pair in stays:
            continue
        if not _DURATION.search(_CLAUSE.split(sentence[: m.start()])[-1]):
            return True
    return False


# A model's word on his sleep against the guidance is not kept (20 Oct eval: the 4B called 7 h 10
# min "below the recommended 7-9 hours"); Python says it, from the numbers.
_GUIDANCE_WORDS = re.compile(r"\b(recommend\w*|guidance|advised|healthy range)\b", re.IGNORECASE)


def sleep_line(minutes: int | None) -> str | None:
    """His night against the guidance for his age, said by Python: 7-9 h (NSF, ages 18-25)."""
    if minutes is None or minutes <= 0:
        return None
    if minutes < 7 * 60:
        where = "under"
    elif minutes > 9 * 60:
        where = "over"
    else:
        where = "within"
    return f"You slept {hm(minutes)}, {where} the 7–9 h advised for your age."


def evidenced(d: Digest) -> set[str]:
    """The keys this day speaks to: the places he stayed at, the home blocks it has (14 Oct: a
    Saturday's home mornings filed under class-day mornings)."""
    return {f"place:{s.place}" for s in d.stays} | {f"band:{h.key}" for h in d.home}


def vouch(r: Reflection, d: Digest) -> tuple[str, list[dict[str, str]]]:
    """What Python keeps: the sentences the facts back, and proposals for open keys with listed
    values."""
    source = facts(d)
    kept = [
        s.strip()
        for s in _SENTENCE.findall(r.summary)
        if s.strip()
        and backed(s, source)
        and not block_as_stay(s, d)
        and not _GUIDANCE_WORDS.search(s)
    ]
    summary = " ".join(kept[:4])
    proposals: list[dict[str, str]] = []
    here = evidenced(d)
    for p in r.proposals:
        key = p.key.strip()
        value = next((c for c in choices(key) if c.lower() == p.value.strip().lower()), None)
        if key in d.open and key in here and value and all(q["key"] != key for q in proposals):
            because = p.because.strip()[:160]
            proposals.append(
                {"key": key, "value": value, "because": because if backed(because, source) else ""}
            )
    return summary, proposals[:2]


# --- the backlog: his days, read when the Dell is on (Brief v2, milestone 1) -------------------

# Guardian limits. Above START_MAX_C, or climbing RISING_C between two idle readings, a run does
# not begin; once going, a day starts only under RUN_MAX_C (reading heats the card, and the guardian
# unloads the model at 85). A status older than STATUS_FRESH_S: the guardian is not watching.
START_MAX_C = 70
RUN_MAX_C = 80
RISING_C = 6
STATUS_FRESH_S = 180


def read_status(path: str) -> dict[str, Any] | None:
    """The P4 guardian's ``status.json`` (written every 30 s), or None when it is not there."""
    try:
        with open(path, encoding="utf-8-sig") as f:
            value = json.load(f)
        return value if isinstance(value, dict) else None
    except (OSError, ValueError):
        return None


def heat_ok(
    status: dict[str, Any] | None,
    now: datetime,
    previous_c: float | None = None,
    limit: float = START_MAX_C,
) -> tuple[bool, str]:
    """Whether a day may start: the guardian is watching, Ollama is up, the card is cool and not
    climbing fast. Brief v2: a passive P4 heats fast and the fan is switched by hand."""
    if status is None:
        return False, "no guardian status"
    try:
        at = datetime.fromisoformat(str(status.get("at")))
    except ValueError:
        return False, "guardian status has no time"
    if at.tzinfo is None:
        at = at.replace(tzinfo=UTC)
    if (now - at).total_seconds() > STATUS_FRESH_S:
        return False, "guardian status is stale"
    if not status.get("ollama_up"):
        return False, "ollama is down"
    temp = status.get("temperature_c")
    if not isinstance(temp, int | float):
        return False, "no temperature"
    if temp >= limit:
        return False, f"card at {temp} C"
    if previous_c is not None and temp - previous_c >= RISING_C:
        return False, f"card climbing ({previous_c} to {temp} C)"
    return True, f"card at {temp} C"


async def reflect_one(
    session: AsyncSession, settings: Settings, user_id: str, digest: Digest
) -> tuple[str, list[dict[str, str]], str]:
    """One day through the reflect role: the vouched summary, the guesses, and the model used."""
    models = await load_models(session, settings)
    if (why := unavailable_reason(models, settings, ROLE)) is not None:
        raise RuntimeError(why)
    spec = resolve(models, ROLE)
    spent = await budget(session, user_id)
    if (why := over_budget(spent, settings, not spec.self_hosted)) is not None:
        raise RuntimeError(why)
    brain = await build_brain(session, settings)
    out, usage, _cost = await brain.reason_structured(
        render(digest), response_model=Reflection, role=ROLE
    )
    spent["calls"] = int(spent.get("calls", 0)) + 1
    spent["calls_total"] = int(spent.get("calls_total", 0)) + 1
    spent["tokens_in"] = int(spent.get("tokens_in", 0)) + usage.prompt_tokens
    spent["tokens_out"] = int(spent.get("tokens_out", 0)) + usage.completion_tokens
    await _put(session, user_id, BUDGET_KEY, spent)
    summary, proposals = vouch(out, digest)
    summary = " ".join(x for x in [summary, sleep_line(digest.sleep_minutes)] if x)
    return summary, proposals, spec.model_string


Reflector = Callable[
    [AsyncSession, Settings, str, Digest], Awaitable[tuple[str, list[dict[str, str]], str]]
]
KEEP_DAYS = 12 * 7
MAX_ATTEMPTS = 3


async def run_backlog(
    sessions: Callable[[], Any],
    settings: Settings,
    user_id: str,
    *,
    status: Callable[[], dict[str, Any] | None],
    reflector: Reflector = reflect_one,
    now: Callable[[], datetime] = lambda: datetime.now(UTC),
    max_days: int = 62,
    live_wait_s: float = 2.0,
    settle_s: float = 35.0,
) -> list[str]:
    """Read the unprocessed days, oldest first, one at a time; return the digest ids read.

    Resumable: a day is marked read only in the same commit that stores its result, so a run
    stopped by heat, a model error or the Dell switching off leaves it for the next run. Before
    each day the guardian's status must be fine; between days live requests go first.
    """
    done: list[str] = []
    async with sessions() as session:
        cutoff = now() - timedelta(days=KEEP_DAYS)
        await session.execute(delete(DayDigest).where(DayDigest.received_at < cutoff))
        await session.commit()
    # Before starting: cool, and not climbing between two of the guardian's readings while idle.
    first = status()
    ok, why = heat_ok(first, now())
    if ok and settle_s > 0:
        await asyncio.sleep(settle_s)
        t = (first or {}).get("temperature_c")
        ok, why = heat_ok(status(), now(), float(t) if isinstance(t, int | float) else None)
    if not ok:
        logger.info("reflection backlog not started: %s", why)
        return done
    while len(done) < max_days:
        if done:
            ok, why = heat_ok(status(), now(), limit=RUN_MAX_C)
            if not ok:
                logger.info("reflection backlog paused: %s", why)
                break
        for _ in range(150):  # up to five minutes for talk and message reads to finish
            if not busy():
                break
            await asyncio.sleep(live_wait_s)
        async with sessions() as session:
            row = (
                await session.execute(
                    select(DayDigest)
                    .where(
                        DayDigest.user_id == user_id,
                        DayDigest.processed_at.is_(None),
                        DayDigest.attempts < MAX_ATTEMPTS,
                    )
                    .order_by(DayDigest.day, DayDigest.received_at)
                    .limit(1)
                )
            ).scalar_one_or_none()
            if row is None:
                break
            row.attempts += 1
            await session.commit()
            try:
                digest = Digest.model_validate(row.payload)
                summary, proposals, model = await reflector(session, settings, user_id, digest)
            except Exception as exc:  # the model off or over a cap: the day waits for next run
                row.error = f"{type(exc).__name__}: {exc}"[:500]
                await session.commit()
                logger.warning("reflection of %s failed: %s", row.digest_id, exc)
                break
            row.result = {"summary": summary, "proposals": proposals}
            row.model = model[:255]
            row.error = None
            row.processed_at = now()
            # The guesses as records, in the same commit (milestone 3): a hypothesis each, until
            # his answer; reading the day again replaces them.
            from app.learning import records

            await records.keep(
                session,
                user_id,
                row.digest_id,
                proposals,
                model,
                now(),
                digests=[digest],
                digest_ids=[row.digest_id],
            )
            await session.commit()
            done.append(row.digest_id)
            logger.info("reflected %s (%d guesses)", row.digest_id, len(proposals))
    return done
