"""Turning the deterministic layers into things Jarvis could say.

This is the seam that makes Phase 7 one system rather than four modules. The
planner knows what should be studied and when; the context bus knows where the
user is and what the phone has been doing; the review queue knows what is due.
None of them proposes anything on its own, and the policy has nothing to choose
between until something does.

Three rules shape it.

**The planner owns the clock** (N6). Nothing here invents a time, a task or a
deadline — every candidate points at a row the deterministic layer already
produced. If the planner scheduled nothing, there is nothing to suggest, and
that is the correct output rather than a gap to fill.

**Stale context is not context.** The reducer marks a situation ``_fresh``; when
it is not, every feature-derived candidate is dropped rather than discounted. A
six-hour-old "at home" is not weak evidence about where Brian is standing, it is
no evidence, and treating it as weak evidence is how an assistant ends up
confidently wrong about the physical world.

**Confidence is arithmetic, not vibes.** Each candidate's number is a stated
formula over rows that are already in the database, so "why did you think that
was worth saying?" has an answer that does not involve a model. The gates then
decide whether it is worth *saying*, which is a different question.

No LLM is called anywhere in this path.
"""

from __future__ import annotations

from datetime import UTC, datetime, timedelta
from statistics import median
from typing import Any
from zoneinfo import ZoneInfo

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.learning.policy import Candidate, PolicyConfig, decide
from app.memory.recall import user_timezone
from app.models import ContextEvent
from app.planner.service import classes_on, get_plan, reviews_due

# A block is worth mentioning from this long before it starts until this long
# after — before, and it is not yet relevant; after, the moment has passed and
# saying so is nagging.
BLOCK_LEAD = timedelta(minutes=20)
BLOCK_GRACE = timedelta(minutes=25)

# A class is worth a departure nudge only inside this window before it starts,
# and only while the user is demonstrably not there yet.
CLASS_LEAD = timedelta(minutes=45)

# Where being away from campus shortly before a class is worth mentioning.
# CAMPUS, LECTURE_HALL and LIBRARY mean he has already made the trip; UNKNOWN
# means the phone does not know, which is not the same as "elsewhere".
AWAY_PLACES = frozenset({"HOME", "HOSTEL", "TOWN", "GYM"})

# Below this many due reviews, mentioning them is noise.
REVIEW_FLOOR = 8

# Sustained phone use inside a planned block, in minutes, before it is worth
# noticing. Deliberately generous: a glance at a message is not a relapse.
DISTRACTION_MINUTES = 25

# Device care (ambient pivot 3a). The phone publishes, on the `device` source:
# `battery_pct` (0-100), `charging` (bool), `drain_pct_per_hour` (how fast it
# is going down, 0 while charging) and `plugged_full_minutes` (how long it has
# sat at 100 %). Every rule below is arithmetic over those gauges.
CHARGE_BELOW_PCT = 20
# Today's drain against the week's median: twice the usual is worth a word.
DRAIN_RATIO = 2.0
# Fewer readings than this and there is no "usual" to compare against.
DRAIN_BASELINE_READINGS = 5
DRAIN_BASELINE_DAYS = 7
UNPLUG_AFTER_MINUTES = 60


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


def _minutes(delta: timedelta) -> int:
    return int(delta.total_seconds() // 60)


def _fresh_features(context: dict[str, Any]) -> dict[str, Any]:
    """The context, or nothing at all if it is stale.

    ``_fresh`` is absent when no event has ever arrived, which is also "do not
    reason about the physical world from this". Both cases collapse to the same
    empty answer on purpose.
    """
    return dict(context) if context.get("_fresh") is True else {}


async def propose(
    session: AsyncSession,
    user_id: str,
    *,
    context: dict[str, Any],
    now: datetime | None = None,
) -> list[Candidate]:
    """What Jarvis could usefully say right now, if anything.

    Returns an empty list most of the time, which is the expected result: the
    interesting property of an ambient assistant is how rarely it has something
    worth saying, not how much it can think of.
    """
    moment = _as_utc(now or datetime.now(UTC))
    tz = await user_timezone(session, user_id)
    zone = ZoneInfo(tz)
    local_today = moment.astimezone(zone).date()
    features = _fresh_features(context)
    place = str(features.get("place", "")).upper()

    candidates: list[Candidate] = []
    plan = await get_plan(session, user_id, day=local_today)
    planned = [i for i in plan.items if i.status == "planned"]

    for item in planned:
        start = _as_utc(item.start_at)
        until = start - moment
        if not -BLOCK_GRACE <= until <= BLOCK_LEAD:
            continue
        # The planner already ranked this block; its priority is the confidence,
        # raised a little when the block is imminent rather than twenty minutes
        # off.
        imminence = 1.0 - (abs(_minutes(until)) / 30.0)
        confidence = min(0.98, max(0.0, item.priority_score) * 0.6 + imminence * 0.4)
        reasons = list(item.reasons)
        if until.total_seconds() > 0:
            reasons.insert(0, f"starts in {_minutes(until)} min")
        else:
            reasons.insert(0, f"was due {abs(_minutes(until))} min ago")
        if place:
            reasons.append(f"currently at {place.lower()}")
        candidates.append(
            Candidate(action="START_PLANNED_BLOCK", confidence=confidence, reasons=reasons)
        )

    # Sustained phone use during a block the planner scheduled. Not a judgement:
    # the planner said this was the hour, and the phone says the hour is going
    # elsewhere.
    social = features.get("social_screen_minutes_30m")
    in_block = any(_as_utc(i.start_at) <= moment <= _as_utc(i.end_at) for i in planned)
    if in_block and isinstance(social, int | float) and social >= DISTRACTION_MINUTES:
        candidates.append(
            Candidate(
                action="TAKE_A_BREAK",
                confidence=0.6,
                reasons=[
                    f"{int(social)} min on the phone during a planned block",
                    "a deliberate break beats a drifting one",
                ],
            )
        )

    # A class is starting and the phone says he is somewhere else. This is the
    # one candidate that needs the place to be known — without it there is
    # nothing to say, because "your class starts soon" is a calendar, not an
    # assistant.
    if place in AWAY_PLACES:
        for busy in await classes_on(session, user_id, local_today, zone):
            until = _as_utc(busy.start) - moment
            if timedelta(0) < until <= CLASS_LEAD:
                candidates.append(
                    Candidate(
                        action="LEAVE_FOR_CLASS",
                        confidence=min(0.95, 0.55 + (CLASS_LEAD - until) / CLASS_LEAD * 0.4),
                        reasons=[
                            f"{busy.label or 'class'} starts in {_minutes(until)} min",
                            f"currently at {place.lower()}, not on campus",
                        ],
                    )
                )
                break

    candidates.extend(
        await _device_care(session, user_id, features, zone=zone, now=moment, place=place)
    )

    due = await reviews_due(session, user_id, now=moment)
    if due >= REVIEW_FLOOR and plan.free_minutes > 0:
        candidates.append(
            Candidate(
                action="REVIEW_BEFORE_CLASS",
                confidence=min(0.9, 0.4 + due / 40.0),
                reasons=[f"{due} reviews are due", f"{plan.free_minutes} free minutes today"],
            )
        )

    return candidates


def _number(value: Any) -> float | None:
    return float(value) if isinstance(value, int | float) and not isinstance(value, bool) else None


async def _drain_baseline(session: AsyncSession, user_id: str, *, now: datetime) -> float | None:
    """The week's median drain rate, or None when there is not enough of a week.

    Read from the events themselves rather than from a running average, so the
    number is reproducible from rows anyone can query. Today's readings are
    left out: a baseline that includes the day being judged judges nothing.
    """
    since = now - timedelta(days=DRAIN_BASELINE_DAYS)
    rows = (
        (
            await session.execute(
                select(ContextEvent).where(
                    ContextEvent.user_id == user_id,
                    ContextEvent.source == "device",
                    ContextEvent.occurred_at >= since,
                    ContextEvent.occurred_at < now - timedelta(hours=24),
                )
            )
        )
        .scalars()
        .all()
    )
    rates = [
        rate
        for row in rows
        if (rate := _number((row.features or {}).get("drain_pct_per_hour"))) is not None
        and rate > 0
    ]
    if len(rates) < DRAIN_BASELINE_READINGS:
        return None
    return float(median(rates))


async def _device_care(
    session: AsyncSession,
    user_id: str,
    features: dict[str, Any],
    *,
    zone: ZoneInfo,
    now: datetime,
    place: str,
) -> list[Candidate]:
    """Charge, unusual drain, unplug — from the battery gauges, nothing else."""
    pct = _number(features.get("battery_pct"))
    if pct is None:
        return []
    charging = features.get("charging") is True
    drain = _number(features.get("drain_pct_per_hour"))
    out: list[Candidate] = []

    if pct <= CHARGE_BELOW_PCT and not charging:
        confidence = 0.6 + (CHARGE_BELOW_PCT - pct) / CHARGE_BELOW_PCT * 0.3
        reasons = [f"{int(pct)}% and not charging"]
        # Escalate when a class runs past the projected empty: the phone dying
        # in a lecture hall is the case the rule exists for.
        if drain and drain > 0:
            empty_at = now + timedelta(hours=pct / drain)
            local_today = now.astimezone(zone).date()
            for busy in await classes_on(session, user_id, local_today, zone):
                if _as_utc(busy.start) <= empty_at < _as_utc(busy.end):
                    confidence += 0.1
                    reasons.append(
                        f"{busy.label or 'class'} runs until "
                        f"{_as_utc(busy.end).astimezone(zone):%H:%M}, past the projected empty "
                        f"at {empty_at.astimezone(zone):%H:%M}"
                    )
                    break
        if place and place != "HOSTEL":
            reasons.append(f"at {place.lower()}, not the hostel")
        out.append(
            Candidate(action="CHARGE_NOW", confidence=min(0.98, confidence), reasons=reasons)
        )

    if drain and drain > 0 and not charging:
        usual = await _drain_baseline(session, user_id, now=now)
        if usual and usual > 0 and drain >= DRAIN_RATIO * usual:
            ratio = drain / usual
            out.append(
                Candidate(
                    action="UNUSUAL_DRAIN",
                    confidence=min(0.9, 0.6 + (ratio - DRAIN_RATIO) * 0.1),
                    reasons=[f"{drain:.0f}%/hr today against your {usual:.0f}%/hr usual"],
                )
            )

    full_for = _number(features.get("plugged_full_minutes"))
    if charging and pct >= 100 and full_for is not None and full_for >= UNPLUG_AFTER_MINUTES:
        out.append(
            Candidate(
                action="UNPLUG",
                confidence=0.6,
                reasons=[f"at 100% and plugged in for {int(full_for)} min"],
            )
        )
    return out


async def evaluate(
    session: AsyncSession,
    user_id: str,
    *,
    context: dict[str, Any],
    now: datetime | None = None,
    policy: PolicyConfig | None = None,
) -> dict[str, Any]:
    """One proactive evaluation: propose, gate, decide, log.

    Called on a schedule and by the phone. The overwhelming majority of calls
    end in ``DO_NOTHING`` with a named gate, and the row saying so is what makes
    the policy improvable — a decision nobody recorded cannot be learned from.
    """
    moment = _as_utc(now or datetime.now(UTC))
    tz = await user_timezone(session, user_id)
    local_now = moment.astimezone(ZoneInfo(tz)).replace(tzinfo=None)

    proposals = await propose(session, user_id, context=context, now=moment)
    decision = await decide(
        session,
        user_id,
        candidates=proposals,
        context=context,
        local_now=local_now,
        now=moment,
        policy=policy,
        do_not_disturb=bool(context.get("do_not_disturb")),
    )
    return {
        "action": decision.action,
        "speaks": decision.speaks,
        "reasons": decision.reasons,
        "suppressed_by": decision.suppressed_by,
        "withheld_action": decision.withheld_action,
        "detail": decision.detail,
        "recommendation_id": decision.recommendation_id,
        "considered": len(proposals),
    }
