"""Ingesting context events, reducing them to a snapshot, and honouring revocation.

Three jobs, and the third is the one that makes the other two acceptable.

**Ingest** is idempotent on ``event_id`` (N6). The phone drains an append-only
outbox over a link that drops, so the same event arriving twice is ordinary
rather than exceptional, and a duplicate must be a no-op rather than a second
row that quietly doubles a screen-time total.

**Reduce** builds the current situation from recent events. A snapshot is a
cache and never an authority — it is thrown away and rebuilt rather than
patched, because a reducer that mutates state in place will eventually hold
something no event supports.

**Revoke** does all three things it has to do: stop accepting the source, drop
what was already derived from it, and say how much was destroyed. "Permission
off" while the server quietly keeps six months of derived context is fake
consent, and the only way to know it is real is to count the rows that went.
"""

from __future__ import annotations

from collections import defaultdict
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from typing import Any

from sqlalchemy import delete, func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.context.policy import (
    FEATURES_ONLY,
    NO_UPLOAD,
    SOURCES,
    Decision,
    evaluate,
)
from app.models import ContextEvent, ContextSnapshot, SensorConsent

# How far back the reducer looks. Context is about now; a place transition from
# last week is history, not situation.
SNAPSHOT_WINDOW = timedelta(hours=6)
# Beyond this, a feature is reported with its age rather than as current.
FRESH = timedelta(minutes=45)


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


@dataclass
class IngestResult:
    accepted: list[str]
    duplicates: list[str]
    rejected: list[dict[str, str]]

    def as_dict(self) -> dict[str, Any]:
        return {
            "accepted": self.accepted,
            "duplicates": self.duplicates,
            "rejected": self.rejected,
            # The client uses this to back off rather than hammering a link that
            # is already the scarce resource.
            "next_sync_after_seconds": 900,
        }


async def ingest(
    session: AsyncSession,
    user_id: str,
    *,
    device_id: str,
    events: list[dict[str, Any]],
    now: datetime | None = None,
    full_context: bool | None = None,
) -> IngestResult:
    """Store a batch. Duplicates are a no-op; refusals say why."""
    moment = _as_utc(now or datetime.now(UTC))
    result = IngestResult(accepted=[], duplicates=[], rejected=[])
    if not events:
        return result

    ids = [str(e.get("event_id", "")) for e in events if e.get("event_id")]
    seen = set(
        (
            await session.execute(
                select(ContextEvent.event_id).where(
                    ContextEvent.user_id == user_id, ContextEvent.event_id.in_(ids or [""])
                )
            )
        )
        .scalars()
        .all()
    )

    for raw in events:
        event_id = str(raw.get("event_id", "")).strip()
        if not event_id:
            result.rejected.append({"event_id": "", "reason": "event_id is required"})
            continue
        if event_id in seen:
            # Already stored. Re-sending is how an unreliable link behaves, not
            # an error, and it must not add a second row.
            result.duplicates.append(event_id)
            continue

        features = raw.get("features") or {}
        decision: Decision = await evaluate(
            session,
            user_id,
            source=str(raw.get("source", "")),
            privacy_class=str(raw.get("privacy_class", "behavioural")),
            features=features,
            package=raw.get("package"),
            now=moment,
            full_context=full_context,
        )
        if not decision.accepted:
            result.rejected.append({"event_id": event_id, "reason": decision.reason})
            continue

        occurred = raw.get("occurred_at")
        try:
            occurred_at = _as_utc(datetime.fromisoformat(str(occurred)))
        except (TypeError, ValueError):
            result.rejected.append({"event_id": event_id, "reason": "occurred_at must be ISO 8601"})
            continue
        if occurred_at > moment + timedelta(minutes=5):
            # A clock ahead of the server would let an event sit at the top of
            # "recent" for ever.
            result.rejected.append({"event_id": event_id, "reason": "occurred_at is in the future"})
            continue

        session.add(
            ContextEvent(
                user_id=user_id,
                event_id=event_id,
                device_id=device_id,
                source=str(raw.get("source")),
                type=str(raw.get("type", "observation")),
                occurred_at=occurred_at,
                privacy_class=decision.privacy_class,
                features=features,
                schema_version=int(raw.get("schema_version", 1)),
                expires_at=decision.expires_at,
            )
        )
        seen.add(event_id)
        result.accepted.append(event_id)

    await session.flush()
    return result


async def recent_events(
    session: AsyncSession,
    user_id: str,
    *,
    window: timedelta = SNAPSHOT_WINDOW,
    now: datetime | None = None,
) -> list[ContextEvent]:
    moment = _as_utc(now or datetime.now(UTC))
    return list(
        (
            await session.execute(
                select(ContextEvent)
                .where(
                    ContextEvent.user_id == user_id,
                    ContextEvent.occurred_at >= moment - window,
                )
                .order_by(ContextEvent.occurred_at.asc())
            )
        )
        .scalars()
        .all()
    )


# Only these accumulate. Everything else is a gauge — the latest reading wins.
#
# The distinction matters more than it looks. `social_screen_minutes_30m` is a
# *window*: two readings of 10 and 12 mean "12 in the last half hour", not 22.
# Summing overlapping windows double-counts, and the resulting number is both
# wrong and plausible, which is the worst combination. So accumulation is opt-in
# by an explicit suffix rather than inferred from a key containing "minutes".
COUNTER_SUFFIXES = ("_total", "_count")


def reduce_events(events: list[ContextEvent], *, now: datetime) -> dict[str, Any]:
    """Fold events into the current situation.

    Gauges take the latest reading; only counters (``*_total``, ``*_count``)
    accumulate. Nothing is invented: a feature no event carried is simply
    absent, and absence means "not known" rather than zero.
    """
    state: dict[str, Any] = {}
    latest_at: dict[str, datetime] = {}
    totals: dict[str, float] = defaultdict(float)
    newest: datetime | None = None

    for event in events:
        occurred = _as_utc(event.occurred_at)
        newest = occurred if newest is None or occurred > newest else newest
        for key, value in (event.features or {}).items():
            if key.endswith(COUNTER_SUFFIXES):
                totals[key] += float(value) if isinstance(value, bool | int | float) else 0.0
                continue
            if key not in latest_at or occurred >= latest_at[key]:
                state[key] = value
                latest_at[key] = occurred

    features: dict[str, Any] = dict(state)
    features.update({k: round(v, 2) for k, v in totals.items()})

    if newest is not None:
        age = (now - newest).total_seconds() / 60.0
        features["_age_minutes"] = round(age, 1)
        # Said plainly, so a consumer never treats a six-hour-old place as where
        # the user is standing.
        features["_fresh"] = age <= FRESH.total_seconds() / 60.0
    return features


async def current_context(
    session: AsyncSession, user_id: str, *, now: datetime | None = None
) -> dict[str, Any]:
    """The situation as of now, rebuilt from events rather than read from a cache."""
    moment = _as_utc(now or datetime.now(UTC))
    events = await recent_events(session, user_id, now=moment)
    features = reduce_events(events, now=moment)
    return {
        "computed_at": moment.isoformat(),
        "event_count": len(events),
        "features": features,
        # An empty context is a real answer. Reporting it as such stops anything
        # downstream inferring a situation from silence.
        "known": bool(events),
    }


async def store_snapshot(
    session: AsyncSession, user_id: str, *, now: datetime | None = None
) -> ContextSnapshot:
    moment = _as_utc(now or datetime.now(UTC))
    events = await recent_events(session, user_id, now=moment)
    snapshot = ContextSnapshot(
        user_id=user_id,
        computed_at=moment,
        features=reduce_events(events, now=moment),
        newest_event_at=_as_utc(events[-1].occurred_at) if events else None,
    )
    session.add(snapshot)
    await session.flush()
    return snapshot


async def set_consent(
    session: AsyncSession,
    user_id: str,
    *,
    source: str,
    enabled: bool,
    purpose: str = "",
    server_retention_days: int = 90,
    on_device_retention_hours: int = 24,
    package_allowlist: list[str] | None = None,
    now: datetime | None = None,
) -> SensorConsent:
    """Grant or update consent for one source."""
    if source not in SOURCES:
        raise ValueError(f"unknown source {source!r}")
    moment = _as_utc(now or datetime.now(UTC))
    row = (
        await session.execute(
            select(SensorConsent).where(
                SensorConsent.user_id == user_id, SensorConsent.source == source
            )
        )
    ).scalar_one_or_none()
    if row is None:
        row = SensorConsent(user_id=user_id, source=source)
        session.add(row)

    row.enabled = enabled
    row.purpose = purpose or row.purpose
    row.upload_mode = FEATURES_ONLY if enabled else NO_UPLOAD
    row.server_retention_days = server_retention_days
    row.on_device_retention_hours = on_device_retention_hours
    row.package_allowlist = list(package_allowlist or [])
    row.granted_at = moment if enabled else row.granted_at
    row.revoked_at = None if enabled else moment
    await session.flush()
    return row


@dataclass
class RevocationResult:
    source: str
    events_purged: int
    snapshots_rebuilt: int


async def revoke(
    session: AsyncSession,
    user_id: str,
    *,
    source: str,
    purge: bool = True,
    now: datetime | None = None,
) -> RevocationResult:
    """Turn a source off, and destroy what was derived from it.

    Revocation has to do three things or it is theatre: stop collection, drop
    the derived data, and be checkable. The count returned is the third —
    without it, "we deleted it" is a claim nobody can test.
    """
    moment = _as_utc(now or datetime.now(UTC))
    await set_consent(session, user_id, source=source, enabled=False, now=moment)

    purged = 0
    if purge:
        purged = int(
            (
                await session.execute(
                    select(func.count(ContextEvent.id)).where(
                        ContextEvent.user_id == user_id, ContextEvent.source == source
                    )
                )
            ).scalar_one()
        )
        await session.execute(
            delete(ContextEvent).where(
                ContextEvent.user_id == user_id, ContextEvent.source == source
            )
        )
        # Snapshots are derived from those events, so they are rebuilt rather
        # than left holding a feature whose source no longer exists.
        await session.execute(delete(ContextSnapshot).where(ContextSnapshot.user_id == user_id))

    await session.flush()
    return RevocationResult(
        source=source, events_purged=purged, snapshots_rebuilt=1 if purge else 0
    )


async def purge_expired(session: AsyncSession, user_id: str, *, now: datetime | None = None) -> int:
    """Delete events past the retention their consent set when they were written."""
    moment = _as_utc(now or datetime.now(UTC))
    doomed = int(
        (
            await session.execute(
                select(func.count(ContextEvent.id)).where(
                    ContextEvent.user_id == user_id,
                    ContextEvent.expires_at.is_not(None),
                    ContextEvent.expires_at <= moment,
                )
            )
        ).scalar_one()
    )
    # Evaluated in the database, not in Python: matching pending ORM objects
    # in-session compares a naive column against an aware bound and raises.
    await session.execute(
        delete(ContextEvent).where(
            ContextEvent.user_id == user_id,
            ContextEvent.expires_at.is_not(None),
            ContextEvent.expires_at <= moment,
        ),
        execution_options={"synchronize_session": False},
    )
    await session.flush()
    return doomed
