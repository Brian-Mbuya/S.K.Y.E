"""The deterministic gates that run before any model is consulted.

An ambient assistant should be frequently aware and rarely interrupting, and the
way to guarantee that is not to ask a model to be tasteful. It is to make
silence the default and require an intervention to survive a fixed set of
checks first.

So the order is: gates, then prediction, then policy. A model that never runs
cannot talk you into being interrupted, and every one of these is a plain
Python rule with a name — which means when Jarvis stays quiet, the reason it
stayed quiet is a value in a column rather than a mood.

``DO_NOTHING`` is a real action, not the absence of one. It is scored, logged
and learned from like any other, because a system that only records the times it
spoke has no evidence that silence was ever right and will drift toward speaking.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import UTC, datetime, time, timedelta
from typing import Any

DO_NOTHING = "DO_NOTHING"

# The full action set. DO_NOTHING is first deliberately: it is the default, and
# everything else has to earn its place ahead of it.
ACTIONS = (
    DO_NOTHING,
    # Commitments: the timetable is a fact, and being elsewhere before it is
    # the one thing Jarvis says about it.
    "LEAVE_FOR_CLASS",
    "SURFACE_COMMITMENT",
    # Signals (v5 phase 3): battery, screen, money. Rules over the phone's own
    # readings; none needs a plan and none asks the user anything.
    "CHARGE_NOW",
    "UNUSUAL_DRAIN",
    "UNPLUG",
    "TAKE_A_BREAK",
    "FINANCIAL_WARNING",
    # The routine's nags (2026-09-20): decided on the phone, recorded here.
    "SLEEP_NOW",
    "WAKE_UP",
    "WIND_DOWN",
    "CHARGE_OVERNIGHT",
    # Anticipation (2026-09-24): leaving soon, and at the usual drain the phone
    # would be low before the day's last class ends. Decided on the phone.
    "CHARGE_BEFORE_LEAVING",
    # A CAT or exam within three days and no revision seen on the recent days it
    # was planned (2026-09-25). Decided on the phone, from what it observed.
    "CAT_AT_RISK",
)

# Topics where being wrong costs more than being silent, so the bar is higher.
SENSITIVE_ACTIONS = frozenset({"SURFACE_COMMITMENT", "FINANCIAL_WARNING"})


@dataclass(frozen=True)
class GateConfig:
    """Every threshold in one place, so they can be tuned from behaviour."""

    # Below this the policy has no business speaking at all.
    min_confidence: float = 0.55
    # And this much for anything touching money or a relationship, where a
    # wrong interruption is not merely noise.
    min_confidence_sensitive: float = 0.80

    quiet_from: time = time(23, 0)
    quiet_until: time = time(7, 0)
    # Asleep is inferred, never asked (v5 3c): charging, screen off, and past
    # this hour. Everything is suppressed until the morning edge of quiet.
    asleep_from: time = time(23, 0)

    # Nothing at all within this of the last delivered nudge.
    global_cooldown_minutes: int = 90
    # And nothing of the *same kind* within this.
    per_action_cooldown_minutes: int = 360
    # Hard ceiling, whatever the policy thinks.
    max_per_day: int = 4

    # Three dismissals of the same rule disables it (v5): the phone sends the
    # third as `stop_this`, and this is the fallback should it not.
    dismissals_before_backoff: int = 3
    backoff_hours: int = 24 * 30
    # "Stop doing this" is not a dismissal. It is an instruction, and it lasts.
    stop_this_days: int = 30

    # Interrupting someone in a vehicle is a safety question, not a UX one.
    allow_while_driving: frozenset[str] = frozenset({"LEAVE_FOR_CLASS"})

    # An urgent candidate (a phone at 3 %) skips quiet hours, the cooldowns and
    # the daily cap, but not this: saying it every ten minutes is a siren.
    urgent_repeat_minutes: int = 45


DEFAULT = GateConfig()


@dataclass
class GateInput:
    """Everything a gate may look at. No database, no clock of its own."""

    action: str
    confidence: float
    now: datetime
    local_now: datetime
    context: dict[str, Any] = field(default_factory=dict)
    # Delivered recommendations, newest first: (action, when, response).
    history: list[tuple[str, datetime, str | None]] = field(default_factory=list)
    do_not_disturb: bool = False
    # Set by the rule that raised the candidate, never inferred here.
    urgent: bool = False


@dataclass(frozen=True)
class GateResult:
    allowed: bool
    # The name of the gate that stopped it. This is what gets logged, and what
    # answers "why didn't you say anything?".
    blocked_by: str | None = None
    detail: str = ""


def _within_quiet_hours(local: datetime, config: GateConfig) -> bool:
    at = local.time()
    if config.quiet_from <= config.quiet_until:
        return config.quiet_from <= at < config.quiet_until
    # The window crosses midnight, which is the normal case for sleep.
    return at >= config.quiet_from or at < config.quiet_until


def _asleep(context: dict[str, Any], local: datetime, config: GateConfig) -> bool:
    """Plugged in, screen dark, late: he is asleep, whatever the clock says.

    Inferred from two gauges the phone already sends rather than asked. The
    window runs from ``asleep_from`` to the morning end of quiet hours, so
    an evening that starts before quiet hours is still covered once the
    phone is on the charger with the screen off.
    """
    if context.get("_fresh") is not True:
        return False
    if context.get("charging") is not True or context.get("screen_on") is not False:
        return False
    at = local.time()
    if config.asleep_from <= config.quiet_until:
        return config.asleep_from <= at < config.quiet_until
    return at >= config.asleep_from or at < config.quiet_until


def check(payload: GateInput, *, config: GateConfig = DEFAULT) -> GateResult:
    """Whether this intervention may be delivered. Ordered cheapest-first.

    ``DO_NOTHING`` is always allowed — it is the fallback every other action
    falls back *to*, and gating it would leave nothing to do.
    """
    if payload.action == DO_NOTHING:
        return GateResult(True)
    if payload.action not in ACTIONS:
        return GateResult(False, "unknown_action", f"{payload.action!r} is not an action")

    floor = (
        config.min_confidence_sensitive
        if payload.action in SENSITIVE_ACTIONS
        else config.min_confidence
    )
    if payload.confidence < floor:
        return GateResult(False, "low_confidence", f"{payload.confidence:.2f} is below {floor:.2f}")

    if payload.context.get("activity") == "in_vehicle" and (
        payload.action not in config.allow_while_driving
    ):
        # Safety, not politeness.
        return GateResult(False, "driving", "the user is in a vehicle")

    if payload.do_not_disturb:
        return GateResult(False, "do_not_disturb", "the device is silenced")

    delivered = [(a, w, r) for a, w, r in payload.history]
    same = [entry for entry in delivered if entry[0] == payload.action]

    # "Stop doing this" is an instruction with a long memory, and outranks any
    # amount of confidence — urgency included.
    stopped = [e for e in same if e[2] == "stop_this"]
    if stopped and payload.now - max(e[1] for e in stopped) < timedelta(days=config.stop_this_days):
        return GateResult(False, "user_said_stop", "the user asked for this to stop")

    recent_dismissals = [
        e
        for e in same
        if e[2] == "dismissed" and payload.now - e[1] < timedelta(hours=config.backoff_hours)
    ]
    if len(recent_dismissals) >= config.dismissals_before_backoff:
        return GateResult(
            False, "dismissed_repeatedly", f"dismissed {len(recent_dismissals)} times recently"
        )

    if payload.urgent:
        # A phone at 3 % does not wait for the cooldown a money warning set
        # half an hour ago — that is how a 2 % battery went unmentioned. It
        # still is not said twice in quick succession.
        if same:
            since_same = payload.now - max(e[1] for e in same)
            if since_same < timedelta(minutes=config.urgent_repeat_minutes):
                return GateResult(False, "repeat_cooldown", "the same urgent thing was just said")
        return GateResult(True)

    if _within_quiet_hours(payload.local_now, config):
        return GateResult(False, "quiet_hours", "it is the middle of the night")

    if _asleep(payload.context, payload.local_now, config):
        return GateResult(False, "asleep", "charging with the screen off, late")

    today = [entry for entry in delivered if entry[1].astimezone(UTC).date() == payload.now.date()]
    if len(today) >= config.max_per_day:
        return GateResult(False, "daily_cap", f"{len(today)} already today")

    if delivered:
        last = max(delivered, key=lambda e: e[1])
        since = payload.now - last[1]
        if since < timedelta(minutes=config.global_cooldown_minutes):
            return GateResult(
                False, "cooldown", f"only {int(since.total_seconds() // 60)} minutes since the last"
            )

    if same:
        since_same = payload.now - max(e[1] for e in same)
        if since_same < timedelta(minutes=config.per_action_cooldown_minutes):
            return GateResult(False, "repeat_cooldown", "the same suggestion was made recently")

    return GateResult(True)


def first_allowed(
    candidates: list[tuple[str, float]] | list[tuple[str, float, bool]],
    payload: GateInput,
    *,
    config: GateConfig = DEFAULT,
) -> tuple[str, GateResult]:
    """The best-scoring action that survives the gates, else ``DO_NOTHING``.

    Falling through to silence is the expected outcome, not a failure — most
    moments do not want an assistant in them.
    """
    # The reason the *strongest* candidate was refused, because that is the one
    # the user would have seen. Reporting the last one checked would explain a
    # suggestion nobody was close to making.
    reason: GateResult | None = None
    # Urgent first, then by confidence: a dying phone outranks a strong hunch.
    ordered = sorted(
        candidates, key=lambda entry: (len(entry) > 2 and bool(entry[2]), entry[1]), reverse=True
    )
    for entry in ordered:
        action, confidence = str(entry[0]), float(entry[1])
        urgent = bool(entry[2]) if len(entry) > 2 else False
        if action == DO_NOTHING:
            continue
        result = check(
            GateInput(
                action=action,
                confidence=confidence,
                now=payload.now,
                local_now=payload.local_now,
                context=payload.context,
                history=payload.history,
                do_not_disturb=payload.do_not_disturb,
                urgent=urgent,
            ),
            config=config,
        )
        if result.allowed:
            return action, result
        if reason is None:
            reason = result

    # Only genuinely empty input is "no candidates". Anything else was refused
    # by a named gate, and losing that name would leave "why did you say
    # nothing?" unanswerable — which is most of what this log is for.
    return DO_NOTHING, reason or GateResult(False, "no_candidates", "nothing was proposed")
