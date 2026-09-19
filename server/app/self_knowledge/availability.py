"""Whether a capability can be used right now.

``capabilities`` answers "is this wired up". This answers "would it work if I
tried". They are different questions and conflating them produces the most
plausible kind of wrong answer: *"I have notification capability"* — true — read
by the user as *"I can notify you"* — false, because the phone has not checked in
for a week.

Two sources, and neither of them is the model:

- **server probes**, which observe what the Dell can see: is FCM configured, is a
  device registered, can the default model run, is there any material to search.
- **device reports**, posted by the phone, which is the only thing that can see a
  revoked Android permission.

Anything never observed is ``unknown``, and ``unknown`` is never reported as
working. An assistant that treats absence of evidence as availability will
promise to wake you up and then not.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import UTC, datetime, timedelta

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.model_config import brain_unavailable
from app.config import Settings
from app.models import Capability, CapabilityState, Device, Document
from app.notifications.fcm import NoopFCMSender, get_fcm_sender

AVAILABLE = "available"
DEGRADED = "degraded"
UNAVAILABLE = "unavailable"
UNKNOWN = "unknown"

STATUSES = (AVAILABLE, DEGRADED, UNAVAILABLE, UNKNOWN)

# A phone that has not checked in for this long is not something to promise on.
_DEVICE_STALE = timedelta(days=7)

# Capabilities whose usefulness depends on something outside the database.
_NEEDS_PUSH = ("create_reminder", "list_reminders", "cancel_reminder")
_NEEDS_BRAIN = ("build_study_plan",)
_NEEDS_CORPUS = ("search_my_material",)


@dataclass(frozen=True)
class Observation:
    name: str
    status: str
    reason: str


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


async def probe(
    session: AsyncSession, settings: Settings, *, now: datetime | None = None
) -> list[Observation]:
    """What the server can honestly observe about its own capabilities.

    Deliberately narrow. A probe that guesses is worse than no probe, so
    anything not covered here is left alone rather than being marked available
    on the strength of its row existing.
    """
    moment = _as_utc(now or datetime.now(UTC))

    devices = (await session.execute(select(Device).where(Device.active.is_(True)))).scalars().all()
    fresh = [
        d
        for d in devices
        if d.last_seen_at is not None and moment - _as_utc(d.last_seen_at) <= _DEVICE_STALE
    ]
    documents = (
        await session.execute(select(func.count(Document.id)).where(Document.deleted_at.is_(None)))
    ).scalar_one()

    observations: list[Observation] = []

    # Reminders fire server-side regardless (N1, N9) — what push adds is the
    # user being told. So a missing device is degraded, not unavailable: the
    # reminder still exists, it just will not arrive.
    # The sender falls back to a no-op when credentials are absent, so asking it
    # what it is beats re-deriving the same rule from three config fields.
    push_configured = not isinstance(get_fcm_sender(settings), NoopFCMSender)
    if not push_configured:
        push = Observation("", UNAVAILABLE, "no FCM credentials configured")
    elif not devices:
        push = Observation("", DEGRADED, "no device registered; reminders fire but do not notify")
    elif not fresh:
        push = Observation(
            "", DEGRADED, "no device has checked in for over a week; a push may not arrive"
        )
    else:
        push = Observation("", AVAILABLE, f"{len(fresh)} device(s) checked in recently")
    observations += [Observation(name, push.status, push.reason) for name in _NEEDS_PUSH]

    # A key is evidence about hosted models only; a self-hosted default role
    # (ADR 0011) works without one, and the rule deciding that lives in one place.
    try:
        blocked = await brain_unavailable(session, settings)
    except RuntimeError as exc:  # no 'default' row: the table itself is the problem
        blocked = str(exc)
    brain = (
        Observation("", AVAILABLE, "default model configured")
        if blocked is None
        else Observation("", UNAVAILABLE, blocked)
    )
    observations += [Observation(name, brain.status, brain.reason) for name in _NEEDS_BRAIN]

    corpus = (
        Observation("", AVAILABLE, f"{documents} document(s) ingested")
        if documents
        else Observation("", UNAVAILABLE, "no documents have been ingested")
    )
    observations += [Observation(name, corpus.status, corpus.reason) for name in _NEEDS_CORPUS]

    return observations


async def record(
    session: AsyncSession,
    observations: list[Observation],
    *,
    observed_by: str = "server",
    now: datetime | None = None,
) -> int:
    """Append observations. Nothing is overwritten — the previous state is the why."""
    moment = _as_utc(now or datetime.now(UTC))
    names = [o.name for o in observations]
    rows = {
        row.name: row
        for row in (
            (await session.execute(select(Capability).where(Capability.name.in_(names or [""]))))
            .scalars()
            .all()
        )
    }
    written = 0
    for observation in observations:
        capability = rows.get(observation.name)
        if capability is None:
            # Reporting a state for something that does not exist would create a
            # capability by the back door. Ignore it.
            continue
        if observation.status not in STATUSES:
            continue
        session.add(
            CapabilityState(
                capability_id=capability.id,
                status=observation.status,
                reason=observation.reason,
                observed_by=observed_by,
                observed_at=moment,
            )
        )
        written += 1
    await session.flush()
    return written


async def current(session: AsyncSession) -> dict[str, CapabilityState]:
    """The latest observation per capability. Absent means never observed."""
    latest = (
        select(
            CapabilityState.capability_id,
            func.max(CapabilityState.observed_at).label("seen"),
        )
        .group_by(CapabilityState.capability_id)
        .subquery()
    )
    rows = (
        await session.execute(
            select(Capability.name, CapabilityState)
            .join(CapabilityState, CapabilityState.capability_id == Capability.id)
            .join(
                latest,
                (latest.c.capability_id == CapabilityState.capability_id)
                & (latest.c.seen == CapabilityState.observed_at),
            )
        )
    ).all()
    return {name: state for name, state in rows}
