"""His week, read together on Sunday evening (Brief v2, milestone 3, 2026-10-14).

A daily reading sees one day, so it cannot find anything across days; that is the main thing the P4
adds over the phone's counting. Code finds the candidates first, from the week's digests: a home
block where one thing (games, study apps) filled most of the time on three or more days, a place he
was at on three or more days. The model then says which are real, in one sentence each naming the
days, and proposes at most two; it may say there is not enough. Python keeps only what the week's
lines back, for keys the phone still has open, with values from the closed lists. The proposals
become records (kind ``routine``, reviewed after four weeks) and so the P4's guess on Skye's
questions.

His answers (14 Oct): Monday to Sunday, generated Sunday evening. Sunday's own day is still going at
19:00, so a Sunday-evening run reads Monday to Saturday; a run that happens later (the Dell off on
Sunday) also has Sunday. One row per week in ``week_reflections`` marks it done, so a Dell switched
on after a missed Sunday catches that week up once.
"""

from __future__ import annotations

import asyncio
import logging
from collections import defaultdict
from collections.abc import Awaitable, Callable
from dataclasses import dataclass, field
from datetime import UTC, date, datetime, time, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.model_config import build_brain, load_models, resolve, unavailable_reason
from app.config import Settings
from app.learning import records
from app.learning.live import busy
from app.learning.reflect import (
    ROLE,
    RUN_MAX_C,
    Digest,
    _apps,
    choices,
    heat_ok,
    hm,
)
from app.memory.recall import user_timezone
from app.models import DayDigest, WeekReflection
from app.talk import backed

logger = logging.getLogger(__name__)

READY_AT = time(19, 0)  # Sunday evening, his time
MIN_DAYS = 3  # a pattern is three days of seven, and a week needs three days to say anything
MAX_CANDIDATES = 6
_LEAD = {"game": "Gaming", "study": "Studying"}


@dataclass
class Candidate:
    key: str
    lead: str | None  # what the code sees: a closed-list value, or None
    days: list[str] = field(default_factory=list)  # one line per day it showed

    def describe(self) -> str:
        what = records.named(self.key)
        return f"{self.key} ({what}), on {len(self.days)} days:\n" + "\n".join(
            f"  - {line}" for line in self.days
        )


def _weekday(d: Digest) -> str:
    return d.day.split(" ")[0][:3] if d.day else "?"


def candidates(week: list[Digest]) -> list[Candidate]:
    """The patterns a week shows, found by counting (Brief v2: "code finds the candidate patterns").

    Only keys some day of the week still leaves open, so nothing he has answered is asked again.
    """
    open_keys = {k for d in week for k in d.open}
    # A home block that came back on 3+ days is a candidate whatever filled it (14 Oct: his first
    # real week had social apps leading every evening and nothing was counted): its days' lines go
    # to the model, and when one thing led most of it on 3+ days the counting says so.
    blocks: dict[str, list[str]] = defaultdict(list)
    leads: dict[str, dict[str, int]] = defaultdict(lambda: defaultdict(int))
    places: dict[str, list[tuple[str, dict[str, int], int, int | None]]] = defaultdict(list)
    for d in week:
        day = _weekday(d)
        for h in d.home:
            key = f"band:{h.key}"
            if key not in open_keys or h.minutes <= 0:
                continue
            blocks[key].append(f"{day}: {hm(h.minutes)} at home{_apps(h.apps)}")
            if h.apps:
                kind, used = max(h.apps.items(), key=lambda kv: kv[1])
                if kind in _LEAD and used * 2 >= h.minutes:
                    leads[key][kind] += 1
        for s in d.stays:
            key = f"place:{s.place}"
            if key in open_keys:
                places[key].append((day, s.apps, s.minutes, s.peak_pulse))
    out: list[Candidate] = []
    for key, days in blocks.items():
        if len(days) < MIN_DAYS:
            continue
        led = max(leads[key].items(), key=lambda kv: kv[1], default=None)
        out.append(Candidate(key, _LEAD[led[0]] if led and led[1] >= MIN_DAYS else None, days))
    for key, seen in places.items():
        if len({day for day, *_ in seen}) < MIN_DAYS:
            continue
        lines = [
            f"{day}: {hm(minutes)}{_apps(apps)}" + (f"; pulse up to {peak}" if peak else "")
            for day, apps, minutes, peak in seen
        ]
        hard = sum(1 for *_, peak in seen if peak and peak >= 130)
        studied = sum(1 for _, apps, minutes, _p in seen if apps.get("study", 0) * 3 >= minutes)
        played = sum(1 for _, apps, minutes, _p in seen if apps.get("game", 0) * 3 >= minutes)
        lead = (
            "Training"
            if hard * 2 >= len(seen)
            else "Studying"
            if studied * 2 >= len(seen)
            else "Hanging out"
            if played * 2 >= len(seen)
            else None
        )
        out.append(Candidate(key, lead, lines))
    out.sort(key=lambda c: -len(c.days))
    return out[:MAX_CANDIDATES]


class WeekQuestion(BaseModel):
    key: str = Field(description="One of the patterns' keys, exactly as listed.")
    value: str = Field(description="One value from that key's list, exactly as written.")
    claim: str = Field(default="", description="One sentence to him naming the days it showed.")


class WeekReading(BaseModel):
    summary: str = Field(default="", description="His week in two short sentences, from the lines.")
    questions: list[WeekQuestion] = Field(default_factory=list, description="At most two.")


SYSTEM = (
    "You are Skye, Brian's personal assistant, looking back over his week from the phone's "
    "sensors. The PATTERNS were found by counting; for each, decide whether it is a real habit. "
    "Write 'summary': two short sentences to him ('you'), only from the lines. Then 'questions': "
    "at most two patterns you believe, as {key, value, claim}: value copied exactly from that "
    "key's list, claim one sentence naming the days it showed. If the lines do not clearly "
    "support a pattern, leave it out; an empty list is fine."
)


def render(week: list[Digest], cands: list[Candidate]) -> list[dict[str, str]]:
    days = ", ".join(d.day for d in week)
    body = "\n\n".join(
        c.describe()
        + f"\n  one of: {', '.join(choices(c.key))}"
        + (f"\n  the counting suggests: {c.lead}" if c.lead else "")
        for c in cands
    )
    user = f"Days: {days}\n\nPATTERNS:\n{body}"
    return [{"role": "system", "content": SYSTEM}, {"role": "user", "content": user}]


def vouch(r: WeekReading, cands: list[Candidate]) -> list[dict[str, str]]:
    """Proposals for a counted pattern, with a listed value and a claim the lines back."""
    by_key = {c.key: c for c in cands}
    kept: list[dict[str, str]] = []
    for q in r.questions:
        c = by_key.get(q.key.strip())
        if c is None:
            continue
        value = next((v for v in choices(c.key) if v.lower() == q.value.strip().lower()), None)
        if value is None or any(k["key"] == c.key for k in kept):
            continue
        claim = q.claim.strip()[:200]
        kept.append(
            {
                "key": c.key,
                "value": value,
                "because": claim if backed(claim, "\n".join(c.days)) else "",
            }
        )
    return kept[:2]


def week_of(now: datetime, zone: ZoneInfo) -> date | None:
    """The Monday of the last week that is ready: from Sunday 19:00 his time, this week's;
    before that, last week's."""
    local = now.astimezone(zone)
    monday = local.date() - timedelta(days=local.weekday())
    ready = datetime.combine(monday + timedelta(days=6), READY_AT, zone)
    return monday if local >= ready else monday - timedelta(days=7)


WeekReader = Callable[
    [AsyncSession, Settings, list[Digest], list[Candidate]], Awaitable[tuple[WeekReading, str]]
]


async def read_week(
    session: AsyncSession, settings: Settings, week: list[Digest], cands: list[Candidate]
) -> tuple[WeekReading, str]:
    models = await load_models(session, settings)
    if (why := unavailable_reason(models, settings, ROLE)) is not None:
        raise RuntimeError(why)
    spec = resolve(models, ROLE)
    brain = await build_brain(session, settings)
    out, _usage, _cost = await brain.reason_structured(
        render(week, cands), response_model=WeekReading, role=ROLE
    )
    return out, spec.model_string


async def run_week(
    sessions: Callable[[], Any],
    settings: Settings,
    user_id: str,
    *,
    status: Callable[[], dict[str, Any] | None],
    reader: WeekReader = read_week,
    now: Callable[[], datetime] = lambda: datetime.now(UTC),
    live_wait_s: float = 2.0,
) -> str | None:
    """Read the last ready week once; return ``week:YYYY-MM-DD`` when it was read (or found to
    have nothing to ask), None when it was already done or must wait."""
    async with sessions() as session:
        zone = ZoneInfo(await user_timezone(session, user_id))
        monday = week_of(now(), zone)
        if monday is None:
            return None
        row = (
            await session.execute(
                select(WeekReflection).where(
                    WeekReflection.user_id == user_id, WeekReflection.week_start == monday
                )
            )
        ).scalar_one_or_none()
        if row is not None and (row.processed_at is not None or row.attempts >= 3):
            return None
        days = (
            (
                await session.execute(
                    select(DayDigest)
                    .where(
                        DayDigest.user_id == user_id,
                        DayDigest.day >= monday,
                        DayDigest.day <= monday + timedelta(days=6),
                    )
                    .order_by(DayDigest.day)
                )
            )
            .scalars()
            .all()
        )
        week = [Digest.model_validate(d.payload) for d in days]
        ids = [d.digest_id for d in days]
        # No days at all is a Dell that has not heard yet (a reset one, 2026-10-27: the week of 10-19
        # was marked read with 0 days and never looked at again): wait for the phone to send them.
        if not week:
            return None
        if row is None:
            row = WeekReflection(user_id=user_id, week_start=monday, attempts=0)
            session.add(row)
        source = f"week:{monday.isoformat()}"
        cands = candidates(week) if len(week) >= MIN_DAYS else []
        if not cands:
            row.processed_at = now()
            row.result = {"summary": "", "proposals": [], "days": len(week), "candidates": 0}
            await session.commit()
            return source
        ok, why = heat_ok(status(), now(), limit=RUN_MAX_C)
        if not ok:
            await session.commit()
            logger.info("week reading of %s waits: %s", source, why)
            return None
        for _ in range(150):  # talk and message reads first
            if not busy():
                break
            await asyncio.sleep(live_wait_s)
        row.attempts += 1
        await session.commit()
        try:
            reading, model = await reader(session, settings, week, cands)
        except Exception as exc:  # the model off or failing: the week waits for the next tick
            row.error = f"{type(exc).__name__}: {exc}"[:500]
            await session.commit()
            logger.warning("week reading of %s failed: %s", source, exc)
            return None
        proposals = vouch(reading, cands)
        row.result = {
            "summary": reading.summary.strip()[:600],
            "proposals": proposals,
            "days": len(week),
            "candidates": len(cands),
        }
        row.model = model[:255]
        row.error = None
        row.processed_at = now()
        await records.keep(
            session,
            user_id,
            source,
            proposals,
            model,
            now(),
            digests=week,
            digest_ids=ids,
            kind="routine",
            review=records.REVIEW_WEEK,
            lines={c.key: c.days for c in cands},
        )
        await session.commit()
        logger.info("week %s read: %d candidate(s), %d kept", source, len(cands), len(proposals))
        return source
