"""Where next, and when he leaves — from the place sequence alone, in shadow.

Two questions with two different shapes, and the shapes are the point.

**Next place** is a counting problem. A student's week is a small Markov chain
over a closed vocabulary — HOME, CAMPUS, LIBRARY, HOSTEL, GYM, TOWN — and the
literature on N=1 mobility is unambiguous that a first-order chain conditioned
on time of day approaches the predictable ceiling, while anything deeper
overfits on weeks of data. So the model is a table of counts. It is evaluated
*prequentially*: every transition is predicted from the transitions before it,
then learned. That is the only honest score for a stream, and it is compared
against the baseline that is hard to beat — the most frequent place for this
time slot — because a table that cannot beat that is not a model, it is a
slower way of writing the baseline down.

**Departure** is a hazard, not a class. "Will he leave in the next fifteen
minutes?" asked every fifteen minutes is discrete-time survival: one row per
period, censored when the answer is not yet known. It runs through the same
``Predictor`` and ``calibration()`` as everything else, so it earns its way
out of the shadows by the same three gates.

Neither result reaches the user. Both are written down. Nothing here needs a
producer to exist yet: the tests run on synthetic place sequences, and the
first real geofence event will land in the same tables.

What is deliberately not here: the timetable as a prior on next place (the
timetable enters the *departure* features as minutes-to-next-class, which is
where it matters most; adding it to the transition table is deferred until
the baseline comparison shows a need), stay-point detection over coordinates
(ADR 0012), and any model with parameters that cannot be printed.
"""

from __future__ import annotations

import logging
from collections import Counter, defaultdict
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.context.policy import PLACES
from app.learning.predictor import calibration, predict_and_log, record_outcome
from app.memory.recall import user_timezone
from app.models import ContextEvent, Prediction
from app.planner.service import classes_on

logger = logging.getLogger(__name__)

PLACE_SOURCE = "place"
UNKNOWN = "UNKNOWN"

# How much history the transition table learns from. Beyond this a term has
# ended and the routine it describes has too.
HISTORY = timedelta(days=60)

# A prediction "from the current place" is only made while the phone has said
# so recently. A geofence that has not reported for an hour is not evidence of
# where he is; it is evidence of where he was.
PLACE_FRESH = timedelta(minutes=60)
# How far back to look when reconstructing the current stay.
STAY_WINDOW = timedelta(hours=24)

# The departure question, and the period it is asked over.
DEPARTURE_TARGET = "leave_within_15m"
DEPARTURE_HORIZON = timedelta(minutes=15)

# Time-of-day conditioning. Three-hour buckets by weekday-or-weekend: coarse
# enough to have counts in each cell after a fortnight, fine enough to tell a
# morning from an evening.
HOUR_BUCKET = 3
# Below this many observations in a conditioned cell, back off to the
# unconditioned one rather than trust a count of one.
MIN_SUPPORT = 3
# Before this many transitions, "beats the baseline" is noise.
MIN_TRANSITIONS = 30
# And it has to beat it by this much, for the same reason.
MIN_EDGE = 0.05


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


# --- the place sequence -----------------------------------------------------------


@dataclass(frozen=True)
class Stay:
    place: str
    entered_at: datetime
    # None while he is still there as of the last event.
    left_at: datetime | None

    def minutes(self, now: datetime) -> float:
        end = self.left_at or now
        return max(0.0, (end - self.entered_at).total_seconds() / 60.0)


def place_of(event: ContextEvent) -> str | None:
    """The place token an event carries, if it is a place event with a known one."""
    if event.source != PLACE_SOURCE:
        return None
    place = (event.features or {}).get("place")
    if not isinstance(place, str):
        return None
    token = place.upper()
    if token not in PLACES or token == UNKNOWN:
        # UNKNOWN is the phone saying "not in any geofence". It is not a place
        # he went to, so it is not a stay; it is a gap in the sequence.
        return None
    return token


def stays(events: list[ContextEvent]) -> list[Stay]:
    """Collapse the place events into stays: runs of the same place, in order.

    A geofence reports on entry and then, at most, periodically; a hundred
    "still HOME" pings are one stay. The last stay is open.
    """
    ordered = sorted(events, key=lambda e: _as_utc(e.occurred_at))
    out: list[Stay] = []
    for event in ordered:
        place = place_of(event)
        if place is None:
            continue
        at = _as_utc(event.occurred_at)
        if out and out[-1].place == place:
            continue
        if out:
            last = out[-1]
            out[-1] = Stay(last.place, last.entered_at, at)
        out.append(Stay(place, at, None))
    return out


def slot(local: datetime) -> tuple[bool, int]:
    """(weekday?, three-hour bucket). The conditioning key for the table."""
    return (local.weekday() < 5, local.hour // HOUR_BUCKET)


# --- next place -------------------------------------------------------------------


@dataclass(frozen=True)
class Guess:
    place: str
    probability: float
    # How many observations the guess rests on. A caller that ignores this is
    # treating one Tuesday as a rule.
    support: int
    backed_off: bool


class NextPlaceTable:
    """Order-1 transition counts, conditioned on the time slot, with backoff.

    Everything in here can be printed. That is the property that justifies it
    over anything cleverer at this sample size.
    """

    def __init__(self) -> None:
        self._conditioned: dict[tuple[tuple[bool, int], str], Counter[str]] = defaultdict(Counter)
        self._by_place: dict[str, Counter[str]] = defaultdict(Counter)
        self._slot_marginal: dict[tuple[bool, int], Counter[str]] = defaultdict(Counter)
        self._marginal: Counter[str] = Counter()

    def learn(self, from_place: str, to_place: str, local_at: datetime) -> None:
        key = slot(local_at)
        self._conditioned[(key, from_place)][to_place] += 1
        self._by_place[from_place][to_place] += 1
        self._slot_marginal[key][to_place] += 1
        self._marginal[to_place] += 1

    @staticmethod
    def _top(counts: Counter[str], *, backed_off: bool) -> Guess | None:
        total = sum(counts.values())
        if total == 0:
            return None
        place, n = counts.most_common(1)[0]
        return Guess(place, n / total, total, backed_off)

    def predict(self, from_place: str, local_at: datetime) -> Guess | None:
        """The most likely next place from here, at this time of day."""
        conditioned = self._conditioned.get((slot(local_at), from_place))
        if conditioned is not None and sum(conditioned.values()) >= MIN_SUPPORT:
            return self._top(conditioned, backed_off=False)
        return self._top(self._by_place.get(from_place, Counter()), backed_off=True)

    def baseline(self, local_at: datetime) -> Guess | None:
        """The place he most often goes *to* in this slot, whatever he is leaving.

        This is the baseline the literature says is hard to beat, and the one
        the table has to beat before it is allowed to mean anything.
        """
        marginal = self._slot_marginal.get(slot(local_at))
        if marginal is not None and sum(marginal.values()) >= MIN_SUPPORT:
            return self._top(marginal, backed_off=False)
        return self._top(self._marginal, backed_off=True)

    def as_rows(self) -> list[dict[str, Any]]:
        """The whole model, as something a person can read."""
        rows = []
        for (key, from_place), counts in sorted(self._conditioned.items()):
            weekday, bucket = key
            for to_place, n in counts.most_common():
                rows.append(
                    {
                        "weekday": weekday,
                        "hours": f"{bucket * HOUR_BUCKET:02d}-{(bucket + 1) * HOUR_BUCKET:02d}",
                        "from": from_place,
                        "to": to_place,
                        "n": n,
                    }
                )
        return rows


@dataclass
class Replay:
    transitions: int
    model_correct: int
    baseline_correct: int
    table: NextPlaceTable

    @property
    def model_accuracy(self) -> float | None:
        return self.model_correct / self.transitions if self.transitions else None

    @property
    def baseline_accuracy(self) -> float | None:
        return self.baseline_correct / self.transitions if self.transitions else None

    @property
    def ready(self) -> bool:
        """Whether the table may inform anything. Enough transitions, real edge."""
        if self.transitions < MIN_TRANSITIONS:
            return False
        model, base = self.model_accuracy, self.baseline_accuracy
        return model is not None and base is not None and model >= base + MIN_EDGE

    def as_dict(self) -> dict[str, Any]:
        model, base = self.model_accuracy, self.baseline_accuracy
        return {
            "transitions": self.transitions,
            "model_accuracy": round(model, 4) if model is not None else None,
            "baseline_accuracy": round(base, 4) if base is not None else None,
            "min_transitions": MIN_TRANSITIONS,
            "min_edge": MIN_EDGE,
            "ready": self.ready,
        }


def replay(sequence: list[Stay], zone: ZoneInfo) -> Replay:
    """Prequential evaluation: predict each transition from what came before it.

    The table is scored on transitions it had not seen when it guessed. A
    table scored on its own training set would be right about every Tuesday it
    had already been told about, which is not prediction.
    """
    table = NextPlaceTable()
    result = Replay(0, 0, 0, table)
    for previous, current in zip(sequence, sequence[1:], strict=False):
        if previous.left_at is None:
            continue
        local_at = previous.left_at.astimezone(zone)
        guess = table.predict(previous.place, local_at)
        base = table.baseline(local_at)
        # Scored whenever the baseline could guess. If the table had never seen
        # him leave this place it has no guess, and that is a miss — the first
        # departure from the gym is exactly the kind of moment the table is
        # being asked to earn, not one it gets excused from.
        if base is not None:
            result.transitions += 1
            result.model_correct += int(guess is not None and guess.place == current.place)
            result.baseline_correct += int(base.place == current.place)
        table.learn(previous.place, current.place, local_at)
    return result


async def place_events(
    session: AsyncSession, user_id: str, *, since: datetime, until: datetime | None = None
) -> list[ContextEvent]:
    query = select(ContextEvent).where(
        ContextEvent.user_id == user_id,
        ContextEvent.source == PLACE_SOURCE,
        ContextEvent.occurred_at >= since,
    )
    if until is not None:
        query = query.where(ContextEvent.occurred_at <= until)
    return list((await session.execute(query.order_by(ContextEvent.occurred_at.asc()))).scalars())


async def next_place_report(
    session: AsyncSession, user_id: str, *, now: datetime | None = None
) -> dict[str, Any]:
    """Replay the last two months and say whether the table beats the baseline."""
    moment = _as_utc(now or datetime.now(UTC))
    zone = ZoneInfo(await user_timezone(session, user_id))
    events = await place_events(session, user_id, since=moment - HISTORY, until=moment)
    sequence = stays(events)
    result = replay(sequence, zone)
    return {**result.as_dict(), "stays": len(sequence), "table": result.table.as_rows()}


# --- departure --------------------------------------------------------------------


async def minutes_to_next_class(
    session: AsyncSession, user_id: str, *, now: datetime, zone: ZoneInfo
) -> float | None:
    """Minutes until the next timetabled class today, or None if there is none left."""
    local = now.astimezone(zone)
    upcoming = [b.start for b in await classes_on(session, user_id, local.date(), zone)]
    future = sorted(_as_utc(start) for start in upcoming if _as_utc(start) > now)
    if not future:
        return None
    return (future[0] - now).total_seconds() / 60.0


def departure_context(
    stay: Stay, *, now: datetime, local_now: datetime, minutes_to_class: float | None
) -> dict[str, Any]:
    """The features the hazard is predicted from. Tokens and numbers only."""
    # Capped rather than missing: a model cannot learn from a key that is
    # sometimes absent, and "no class today" is itself informative.
    to_class = 600.0 if minutes_to_class is None else min(minutes_to_class, 600.0)
    return {
        "place": stay.place,
        "minutes_here": round(stay.minutes(now), 1),
        "hour": local_now.hour,
        "weekday": local_now.weekday() < 5,
        "minutes_to_class": round(to_class, 1),
        "class_within_hour": to_class <= 60,
    }


async def current_stay(
    session: AsyncSession, user_id: str, *, now: datetime
) -> tuple[Stay | None, bool]:
    """Where he is according to the phone, and whether the phone said so recently."""
    events = await place_events(session, user_id, since=now - STAY_WINDOW, until=now)
    sequence = stays(events)
    if not sequence:
        return None, False
    latest = max(_as_utc(e.occurred_at) for e in events if place_of(e) is not None)
    return sequence[-1], now - latest <= PLACE_FRESH


async def shadow_departure(
    session: AsyncSession, user_id: str, *, now: datetime
) -> Prediction | None:
    """One row of the person-period dataset, if the phone knows where he is."""
    stay, fresh = await current_stay(session, user_id, now=now)
    if stay is None or not fresh:
        return None
    zone = ZoneInfo(await user_timezone(session, user_id))
    to_class = await minutes_to_next_class(session, user_id, now=now, zone=zone)
    context = departure_context(
        stay, now=now, local_now=now.astimezone(zone), minutes_to_class=to_class
    )
    _, row = await predict_and_log(
        session, user_id, target=DEPARTURE_TARGET, context=context, now=now
    )
    return row


async def resolve_departures(session: AsyncSession, user_id: str, *, now: datetime) -> int:
    """Record what happened to every departure prediction whose period has passed.

    The answer is read from the place events, never assumed. Left within the
    horizon: True. A later event of any kind proves the phone was alive past
    the horizon and reported no departure: False. Nothing yet: still open —
    the phone batches uploads, and an outcome guessed before the batch arrives
    is a label that was made up.
    """
    open_rows = list(
        (
            await session.execute(
                select(Prediction).where(
                    Prediction.user_id == user_id,
                    Prediction.target == DEPARTURE_TARGET,
                    Prediction.outcome.is_(None),
                    Prediction.predicted_at <= now - DEPARTURE_HORIZON,
                )
            )
        ).scalars()
    )
    if not open_rows:
        return 0

    earliest = min(_as_utc(r.predicted_at) for r in open_rows)
    later = list(
        (
            await session.execute(
                select(ContextEvent)
                .where(ContextEvent.user_id == user_id, ContextEvent.occurred_at > earliest)
                .order_by(ContextEvent.occurred_at.asc())
            )
        ).scalars()
    )

    resolved = 0
    for row in open_rows:
        asked_at = _as_utc(row.predicted_at)
        deadline = asked_at + DEPARTURE_HORIZON
        here = str((row.features or {}).get("place", "")).upper()
        outcome: bool | None = None
        for event in later:
            at = _as_utc(event.occurred_at)
            if at <= asked_at:
                continue
            if at > deadline:
                outcome = False
                break
            if event.source == PLACE_SOURCE:
                place = str((event.features or {}).get("place", "")).upper()
                # UNKNOWN counts as gone: the geofence he was in stopped
                # reporting him inside it.
                if place and place != here:
                    outcome = True
                    break
        if outcome is not None:
            await record_outcome(session, user_id, prediction_id=row.id, outcome=outcome, now=now)
            resolved += 1
    return resolved


# --- the tick ---------------------------------------------------------------------


async def tick(
    session: AsyncSession, user_id: str, *, now: datetime | None = None
) -> dict[str, Any]:
    """Resolve what can be resolved, then ask the departure question once more.

    Every fifteen minutes this is one more row in the person-period dataset,
    and nothing else: no notification, no candidate, no influence on the
    proactive tick. The shadow is where a model lives until it is calibrated.
    """
    moment = _as_utc(now or datetime.now(UTC))
    resolved = await resolve_departures(session, user_id, now=moment)
    row = await shadow_departure(session, user_id, now=moment)
    return {
        "resolved": resolved,
        "predicted": row is not None,
        "prediction_id": row.id if row is not None else None,
    }


async def report(
    session: AsyncSession, user_id: str, *, now: datetime | None = None
) -> dict[str, Any]:
    """Both questions, with the numbers that decide whether either is trusted."""
    moment = _as_utc(now or datetime.now(UTC))
    return {
        "next_place": await next_place_report(session, user_id, now=moment),
        "departure": await calibration(session, user_id, DEPARTURE_TARGET),
    }
