"""What Skye knows about Brian, in one place (2026-11-04). "what has Skye learnt about me ... use
that to improve Skye to make him more intelligent like Jarvis".

His answers, his stated week, his days and his spending were each in their own store, and the
talking model saw almost none of them. A claim here is plain fact counted by Python from those
stores, with what it rests on, recomputed each time so it cannot outlive them. No model writes one,
with one exception that is marked as such: dates the P4 found in the class group, which Python keeps
only when the line itself names that day and month, and which stay "not confirmed".

The chat reads these as facts, and the window shows them with a "That's wrong": a claim he rejects
is never said again unless its words change.
"""

from __future__ import annotations

import hashlib
import json
import logging
import re
from collections import Counter
from datetime import date, datetime, timedelta
from statistics import mean
from typing import Any
from zoneinfo import ZoneInfo

from pydantic import BaseModel, Field
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.model_config import build_brain
from app.config import Settings
from app.learning.live import live_request
from app.messages.understand import _pref, _put
from app.models import DayDigest, PhoneReading

logger = logging.getLogger(__name__)

TZ = ZoneInfo("Africa/Nairobi")
WRONG_KEY = "learning.portrait.wrong"
DATES_KEY = "learning.group_dates"
DAYS_BACK = 14
MIN_VISITS = 3
MAX_FACT_CHARS = 1800
WORRY = {
    "study.worries": "The unit he worries about most: {}",
    "study.exams_start": "He said his finals start on {}",
    "study.session": "How long he studies at a sitting: {}",
    "study.project": "His final-year project: {}",
    "life.gaming": "When he games: {}",
}
BANDS = {
    "MORNING": "mornings",
    "AFTERNOON": "afternoons",
    "EVENING": "evenings",
    "LATE": "late nights",
}
DAY_KINDS = {"classday": "class-day", "free": "free-day", "weekend": "weekend"}
MONTHS = "jan feb mar apr may jun jul aug sep oct nov dec".split()
LOGIN = re.compile(
    r"pass ?word|passcode|nenosiri|credentials?|\b(?:pin|otp|login|log ?in)\b", re.IGNORECASE
)
HAS_DATE = re.compile(
    r"\b\d{1,2}(?:st|nd|rd|th)?\s+[a-z]{3,}|\b[a-z]{3,}\s+\d{1,2}\b", re.IGNORECASE
)


def _claim(key: str, text: str, basis: str, rests_on: str) -> dict[str, str]:
    return {
        "key": key,
        "id": hashlib.sha256(f"{key}|{text}".encode()).hexdigest()[:16],
        "text": text,
        "basis": basis,
        "rests_on": rests_on,
    }


def _unwrapped(value: Any) -> Any:
    """A backed-up preference ({"t": "s", "v": ...}), its JSON read when it is JSON."""
    v = value.get("v") if isinstance(value, dict) and "v" in value else value
    if isinstance(v, str):
        try:
            return json.loads(v)
        except ValueError:
            return v
    return v


def his_answers(answers_part: Any) -> list[dict[str, str]]:
    """What he told Skye when she asked."""
    store = ((answers_part or {}).get("data") or {}).get("skye_questions") or {}
    answers = _unwrapped(store.get("answers")) if isinstance(store, dict) else None
    out: list[dict[str, str]] = []
    for key, row in (answers if isinstance(answers, dict) else {}).items():
        said = ", ".join(str(v) for v in (row.get("values") or [])) if isinstance(row, dict) else ""
        if not said or said == "None":
            continue
        if key in WORRY:
            out.append(_claim(key, WORRY[key].format(said), "he said", "his answer"))
        elif key.startswith("learn.band."):
            day, _, band = key.removeprefix("learn.band.").partition("|")
            if band in BANDS:
                text = f"{DAY_KINDS.get(day, day)} {BANDS[band]}: {said}"
                out.append(_claim(key, text.capitalize(), "he said", "his answer"))
    return out


def his_week(sensors_part: Any) -> list[dict[str, str]]:
    routine = _unwrapped(((sensors_part or {}).get("data") or {}).get("routine"))
    out: list[dict[str, str]] = []
    for b in (routine or {}).get("weekly") or [] if isinstance(routine, dict) else []:
        if isinstance(b, dict) and b.get("name"):
            text = f"{b['name']}: every {b.get('day')} {b.get('start')}-{b.get('end')}"
            out.append(_claim(f"week:{b['name']}", text, "he said", "his routine"))
    return out


def his_days(digests: list[dict[str, Any]], sensors_part: Any) -> list[dict[str, str]]:
    """What his days show, counted: never fewer than ``MIN_VISITS`` of anything."""
    out: list[dict[str, str]] = []
    stays: dict[str, list[dict[str, Any]]] = {}
    sleeps: list[int] = []
    chats: Counter[str] = Counter()
    for d in digests:
        for s in d.get("stays") or []:
            if isinstance(s, dict) and s.get("place"):
                stays.setdefault(str(s["place"]), []).append(s)
        if isinstance(d.get("sleep_minutes"), int | float) and d["sleep_minutes"] > 0:
            sleeps.append(int(d["sleep_minutes"]))
        for who, n in (d.get("chats") or {}).items():
            chats[str(who)] += int(n or 0)
    span = f"the last {len(digests)} days he sent"
    for place, seen in sorted(stays.items()):
        if len(seen) < MIN_VISITS:
            continue
        starts = sorted(str(s.get("start")) for s in seen if s.get("start"))
        hours = mean(int(s.get("minutes") or 0) for s in seen) / 60
        out.append(
            _claim(
                f"place:{place}",
                f"{place.capitalize()}: {len(seen)} visits, arriving {starts[0]} to {starts[-1]}, "
                f"about {hours:.1f} h a visit",
                "seen",
                span,
            )
        )
    routine = _unwrapped(((sensors_part or {}).get("data") or {}).get("routine"))
    planned = (
        str(((routine or {}).get("gym") or {}).get("start") or "")
        if isinstance(routine, dict)
        else ""
    )
    gym = sorted(str(s.get("start")) for s in stays.get("GYM", []) if s.get("start"))
    if len(gym) >= MIN_VISITS and planned and all(abs(_hour(g) - _hour(planned)) >= 3 for g in gym):
        out.append(
            _claim(
                "gym:plan",
                f"His routine says gym at {planned}, but he has gone at {gym[0]} to {gym[-1]}",
                "seen",
                span,
            )
        )
    if len(sleeps) >= MIN_VISITS:
        hours = mean(sleeps) / 60
        out.append(
            _claim(
                "sleep",
                f"Sleep: about {hours:.1f} h a night over {len(sleeps)} nights; lowest "
                f"{min(sleeps) / 60:.1f} h, last {sleeps[-1] / 60:.1f} h",
                "seen",
                "the phone's estimate of his nights",
            )
        )
    top = [who for who, _ in chats.most_common(5)]
    if len(top) >= 3:
        out.append(_claim("chats", "He chats most with: " + ", ".join(top), "seen", span))
    return out


def _hour(hhmm: str) -> int:
    try:
        return int(hhmm.split(":")[0])
    except ValueError:
        return 0


def his_events(events_part: Any, now: datetime) -> list[dict[str, str]]:
    rows = (events_part or {}).get("data")
    since = (now - timedelta(days=DAYS_BACK)).timestamp() * 1000
    skipped: set[str] = set()
    spent, came = 0.0, 0.0
    week = (now - timedelta(days=7)).timestamp() * 1000
    for e in rows if isinstance(rows, list) else []:
        if not isinstance(e, dict) or float(e.get("at") or 0) < since:
            continue
        ctx = _unwrapped(e.get("ctx"))
        ctx = ctx if isinstance(ctx, dict) else {}
        kind = e.get("type")
        if kind == "UserInterventionResponse" and ctx.get("response") == "skipped":
            bits = str(e.get("ref") or "").split(":")
            if len(bits) == 3 and bits[0] == "class" and re.match(r"[A-Z]{3,5} \d{3}$", bits[1]):
                skipped.add(f"{bits[1]} on {bits[2]}")
        elif kind == "MoneyTransaction" and float(e.get("at") or 0) >= week:
            if ctx.get("direction") == "out":
                spent += float(ctx.get("amount") or 0)
            elif ctx.get("direction") == "in":
                came += float(ctx.get("amount") or 0)
    out: list[dict[str, str]] = []
    if skipped:
        out.append(
            _claim(
                "skipped",
                "Classes he skipped: " + ", ".join(sorted(skipped)),
                "he said",
                "his taps",
            )
        )
    if spent or came:
        out.append(
            _claim(
                "money",
                f"M-Pesa in the last 7 days: {spent:,.0f} out, {came:,.0f} in",
                "seen",
                "his M-Pesa messages",
            )
        )
    return out


class GroupDate(BaseModel):
    what: str = Field(
        max_length=80, description="What happens, in his words, e.g. '1st CATs start'."
    )
    date: str = Field(description="YYYY-MM-DD it happens.")


class GroupDates(BaseModel):
    dates: list[GroupDate] = Field(default_factory=list, max_length=8)


def said_in_line(when: str, line: str) -> bool:
    """The line itself names this day and month, in either order: a model may not date a thing."""
    try:
        d = date.fromisoformat(when)
    except ValueError:
        return False
    month = MONTHS[d.month - 1]
    low = line.lower()
    return bool(
        re.search(rf"\b{d.day}(?:st|nd|rd|th)?\s+(?:of\s+)?{month}", low)
        or re.search(rf"\b{month}[a-z]*\s+{d.day}\b", low)
    )


async def read_group_dates(session: AsyncSession, settings: Settings, user_id: str) -> int:
    """Dates in the class group's lines that have not been read, one line at a time."""
    row = await _pref(session, user_id, DATES_KEY)
    kept: dict[str, Any] = (
        dict(row.value) if row is not None and isinstance(row.value, dict) else {}
    )
    done = set(kept.get("read") or [])
    dates = list(kept.get("dates") or [])
    lines = (
        (
            await session.execute(
                select(PhoneReading)
                .where(
                    PhoneReading.user_id == user_id,
                    func.lower(PhoneReading.conversation).like("%eb1%cs%23%"),
                )
                .order_by(PhoneReading.said_at.desc())
                .limit(40)
            )
        )
        .scalars()
        .all()
    )
    brain = None
    found = 0
    for r in lines:
        if r.line_id in done or LOGIN.search(r.text) or not HAS_DATE.search(r.text):
            done.add(r.line_id)
            continue
        brain = brain or await build_brain(session, settings)
        ask = (
            f"This was posted in a university class group on {r.said_at[:10]}. List only things "
            f"with a date written in the message itself, each with that date. None: an empty list."
            f"\n\n"
            f"{r.text}"
        )
        try:
            async with live_request():
                out, _usage, _cost = await brain.reason_structured(
                    [{"role": "user", "content": ask}], response_model=GroupDates, role="default"
                )
        except Exception as exc:  # read again on the next tick
            logger.warning("group dates failed: %s", exc)
            break
        done.add(r.line_id)
        for d in out.dates:
            if said_in_line(d.date, r.text):
                dates.append(
                    {"what": " ".join(d.what.split())[:80], "date": d.date, "line": r.line_id}
                )
                found += 1
    await _put(session, user_id, DATES_KEY, {"read": sorted(done)[-200:], "dates": dates[-40:]})
    await session.commit()
    return found


def group_dates(stored: Any, today: date) -> list[dict[str, str]]:
    out: list[dict[str, str]] = []
    rows = stored.get("dates") if isinstance(stored, dict) else None
    for d in sorted(rows or [], key=lambda r: str(r.get("date"))):
        if str(d.get("date")) >= today.isoformat():
            when = date.fromisoformat(str(d["date"]))
            text = f"{d['what']}: {when:%a %d %b}, from the class group, not confirmed"
            out.append(
                _claim(
                    f"date:{d['date']}:{d['what']}", text, "read by the P4", "a class group line"
                )
            )
    return out


async def claims(session: AsyncSession, user_id: str) -> list[dict[str, str]]:
    """Everything she can stand behind today, less what he has said is wrong."""
    now = datetime.now(TZ)

    async def part(name: str) -> Any:
        row = await _pref(session, user_id, f"phone_memory:{name}")
        return row.value if row is not None else None

    since = now.date() - timedelta(days=DAYS_BACK)
    digests = (
        (
            await session.execute(
                select(DayDigest)
                .where(DayDigest.user_id == user_id, DayDigest.day >= since)
                .order_by(DayDigest.day)
            )
        )
        .scalars()
        .all()
    )
    sensors = await part("sensors")
    dates_row = await _pref(session, user_id, DATES_KEY)
    found = [
        *his_answers(await part("answers")),
        *his_week(sensors),
        *group_dates(dates_row.value if dates_row is not None else None, now.date()),
        *his_days([d.payload for d in digests if isinstance(d.payload, dict)], sensors),
        *his_events(await part("events"), now),
    ]
    wrong_row = await _pref(session, user_id, WRONG_KEY)
    wrong = set((wrong_row.value or {}).get("ids") or []) if wrong_row is not None else set()
    return [c for c in found if c["id"] not in wrong]


async def mark_wrong(session: AsyncSession, user_id: str, claim_id: str) -> None:
    row = await _pref(session, user_id, WRONG_KEY)
    ids = list((row.value or {}).get("ids") or []) if row is not None else []
    if claim_id not in ids:
        ids.append(claim_id)
    await _put(session, user_id, WRONG_KEY, {"ids": ids[-200:]})
    await session.commit()


async def facts(session: AsyncSession, user_id: str) -> str:
    """The claims as lines for the talking model, marked as background it need not recite."""
    known = await claims(session, user_id)
    if not known:
        return ""
    head = "WHAT YOU KNOW ABOUT HIM (background: use it only where it helps him, never recite it):"
    text = head + "\n" + "\n".join(f"- {c['text']}" for c in known)
    return text[:MAX_FACT_CHARS]
