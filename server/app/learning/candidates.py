"""Turning commitments and signals into things Jarvis could say.

v5 (docs/JARVIS_V5.md) has two sources of truth and nothing else. **Commitments**
are what Brian told Jarvis once: the timetable, deadlines, reminders, tasks.
**Signals** are what the phone observes on its own: time, battery, place,
screen, and — behind a toggle — M-Pesa totals. Every candidate below is a
deterministic rule over those two. Nothing here asks the user anything, and
nothing here calls a model.

Three rules shape it.

**Every statement traces to a rule over a row.** A candidate points at a
timetable slot, a battery reading, a screen session or a finance total that is
already in the database. If nothing is there, there is nothing to say, and that
is the correct output rather than a gap to fill.

**Stale context is not context.** The reducer marks a situation ``_fresh``; when
it is not, every signal-derived candidate is dropped rather than discounted. A
six-hour-old "at home" is not weak evidence about where Brian is standing, it is
no evidence, and treating it as weak evidence is how an assistant ends up
confidently wrong about the physical world.

**Confidence is arithmetic, not vibes.** Each candidate's number is a stated
formula over rows anyone can query, so "why did you think that was worth
saying?" has an answer that does not involve a model. The gates then decide
whether it is worth *saying*, which is a different question.
"""

from __future__ import annotations

from datetime import UTC, datetime, timedelta
from statistics import median
from typing import Any
from zoneinfo import ZoneInfo

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.finance.service import position_from, weekly_totals
from app.learning.policy import Candidate, PolicyConfig, decide
from app.memory.recall import user_timezone
from app.models import ContextEvent
from app.planner.service import classes_on

# A class is worth a departure nudge only inside this window before it starts,
# and only while the user is demonstrably not there yet.
CLASS_LEAD = timedelta(minutes=45)

# Where being away from campus shortly before a class is worth mentioning.
# CAMPUS, LECTURE_HALL and LIBRARY mean he has already made the trip; UNKNOWN
# means the phone does not know, which is not the same as "elsewhere".
AWAY_PLACES = frozenset({"HOME", "HOSTEL", "TOWN", "GYM"})

# Device care (v5 3a). The phone publishes, on the `device` source:
# `battery_pct` (0-100), `charging` (bool), `drain_pct_per_hour` (how fast it
# is going down, 0 while charging) and `plugged_full_minutes` (how long it has
# sat at 100 %). Every rule below is arithmetic over those gauges.
CHARGE_BELOW_PCT = 20
# Below this the phone is about to die and the cooldowns no longer apply.
URGENT_BELOW_PCT = 10
# Today's drain against the week's median: twice the usual is worth a word.
DRAIN_RATIO = 2.0
# Fewer readings than this and there is no "usual" to compare against.
DRAIN_BASELINE_READINGS = 5
DRAIN_BASELINE_DAYS = 7
UNPLUG_AFTER_MINUTES = 60
# A place counts as having a socket once the phone has been seen charging
# there — the only way to know a socket exists without asking.
SOCKET_MEMORY_DAYS = 30

# Screen (v5 3c). The phone publishes `screen_on_minutes` on the `screen`
# source: how long the screen has been on continuously. Two hours is worth one
# word; the per-action cooldown in the gates is what makes it *one*.
SCREEN_BREAK_MINUTES = 120

# Money (v5 3d). The phone publishes one `finance` event per M-Pesa message —
# amount, direction, kind, balance, Fuliza outstanding — see
# `app/finance/service.py`. This week's spend is judged against the median of
# the weeks before it, and what he actually has (balance minus Fuliza) against
# a floor.
SPEND_RATIO = 1.5
SPEND_BASELINE_MIN_WEEKS = 3
BALANCE_FLOOR_KES = 200.0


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


def _number(value: Any) -> float | None:
    return float(value) if isinstance(value, int | float) and not isinstance(value, bool) else None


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
    candidates.extend(_screen_care(features))
    candidates.extend(await _money(session, user_id, features, now=moment))
    return candidates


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


async def known_sockets(session: AsyncSession, user_id: str, *, now: datetime) -> list[str]:
    """Places the phone has been seen charging at, most often first.

    A charging reading is paired with the latest place reported in the half
    hour before it. No coordinates are involved: this is "you have charged at
    the library before", which is all a nudge needs.
    """
    since = now - timedelta(days=SOCKET_MEMORY_DAYS)
    rows = (
        (
            await session.execute(
                select(ContextEvent)
                .where(
                    ContextEvent.user_id == user_id,
                    ContextEvent.source.in_(("device", "place")),
                    ContextEvent.occurred_at >= since,
                )
                .order_by(ContextEvent.occurred_at.asc())
            )
        )
        .scalars()
        .all()
    )
    counts: dict[str, int] = {}
    current_place: str | None = None
    place_at: datetime | None = None
    for row in rows:
        features = row.features or {}
        at = _as_utc(row.occurred_at)
        if row.source == "place":
            value = features.get("place")
            current_place = str(value).upper() if isinstance(value, str) else None
            place_at = at
            continue
        if features.get("charging") is not True or current_place is None or place_at is None:
            continue
        if at - place_at > timedelta(minutes=30) or current_place == "UNKNOWN":
            continue
        counts[current_place] = counts.get(current_place, 0) + 1
    return [place for place, _ in sorted(counts.items(), key=lambda pair: -pair[1])]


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
        urgent = pct <= URGENT_BELOW_PCT
        reasons = [f"{int(pct)}% and not charging"]
        if urgent and drain and drain > 0:
            reasons[0] = f"{int(pct)}% and not charging — about {int(pct / drain * 60)} min left"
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
            # Away from the hostel: name the nearest socket he is known to
            # have used — the place he is at if he has charged there, else
            # the one he charges at most.
            sockets = await known_sockets(session, user_id, now=now)
            if place in sockets:
                reasons.append(f"you have charged at {place.lower()} before")
            elif sockets:
                reasons.append(f"nearest socket you have used: {sockets[0].lower()}")
            else:
                reasons.append(f"at {place.lower()}, not the hostel")
        out.append(
            Candidate(
                action="CHARGE_NOW",
                confidence=min(0.98, max(confidence, 0.85 if urgent else 0.0)),
                reasons=reasons,
                urgent=urgent,
            )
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


def _screen_care(features: dict[str, Any]) -> list[Candidate]:
    """Two hours of continuous screen is worth suggesting a break, once."""
    on_for = _number(features.get("screen_on_minutes"))
    if on_for is None or features.get("screen_on") is False:
        return []
    if on_for < SCREEN_BREAK_MINUTES:
        return []
    hours = on_for / 60.0
    return [
        Candidate(
            action="TAKE_A_BREAK",
            confidence=min(0.9, 0.6 + (hours - 2.0) * 0.1),
            reasons=[f"screen on for {hours:.1f} h without a break"],
        )
    ]


async def _money(
    session: AsyncSession, user_id: str, features: dict[str, Any], *, now: datetime
) -> list[Candidate]:
    """What he has against a floor; this week's spend against his own weeks.

    The position is read from the ledger, not from the reduced context: a
    Fuliza message carries no balance line, so the freshest gauge would be an
    older balance that the overdraft has since exhausted.
    """
    out: list[Candidate] = []
    rows = (
        (
            await session.execute(
                select(ContextEvent)
                .where(
                    ContextEvent.user_id == user_id,
                    ContextEvent.source == "finance",
                    ContextEvent.occurred_at >= now - timedelta(days=60),
                    ContextEvent.occurred_at <= now,
                )
                .order_by(ContextEvent.occurred_at.asc())
            )
        )
        .scalars()
        .all()
    )
    position = position_from(rows)
    have = position.effective_kes
    if have is None:
        balance = _number(features.get("balance_kes"))
        have = balance
    if have is not None and have < BALANCE_FLOOR_KES:
        if position.fuliza_outstanding_kes > 0:
            due = f", due {position.fuliza_due}" if position.fuliza_due else ""
            reason = (
                f"M-Pesa KSh {max(position.balance_kes or 0.0, 0.0):,.0f} with Fuliza "
                f"KSh {position.fuliza_outstanding_kes:,.0f} outstanding{due}"
            )
        else:
            reason = f"M-Pesa balance is KSh {have:,.0f}, under KSh {BALANCE_FLOOR_KES:,.0f}"
        out.append(Candidate(action="FINANCIAL_WARNING", confidence=0.85, reasons=[reason]))

    this_week, earlier = await weekly_totals(session, user_id, now=now)
    if len(earlier) >= SPEND_BASELINE_MIN_WEEKS and this_week > 0:
        usual = float(median(earlier))
        if usual > 0 and this_week >= SPEND_RATIO * usual:
            ratio = this_week / usual
            out.append(
                Candidate(
                    action="FINANCIAL_WARNING",
                    confidence=min(0.95, 0.8 + (ratio - SPEND_RATIO) * 0.1),
                    reasons=[
                        f"KSh {this_week:,.0f} out this week against your usual KSh {usual:,.0f}"
                    ],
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
