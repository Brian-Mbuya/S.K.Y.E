"""The context bus, and the boundary it exists to hold.

Jarvis becomes ambient by receiving normalised observations, not by being handed
the phone. Every test here is about the difference: what the device may send,
what happens when it sends more, and what "permission off" has to actually do.
"""

from __future__ import annotations

from datetime import UTC, datetime, timedelta

import pytest
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.context.policy import PLACES, SOURCES, ConsentError, check_features, evaluate
from app.context.service import (
    current_context,
    ingest,
    purge_expired,
    reduce_events,
    revoke,
    set_consent,
)
from app.models import ContextEvent, ContextSnapshot, SensorConsent
from app.permissions.policy import TrustContext
from app.tools.executor import execute_tool
from app.tools.registry import ToolContext

NOW = datetime(2026, 9, 8, 14, 0, tzinfo=UTC)


def _event(event_id: str, *, source: str = "app_usage", minutes: float = 22, **features):
    payload = {"social_screen_minutes_30m": minutes}
    payload.update(features)
    return {
        "event_id": event_id,
        "source": source,
        "type": "app_usage_window",
        "occurred_at": (NOW - timedelta(minutes=5)).isoformat(),
        "privacy_class": "behavioural",
        "features": payload,
    }


async def _allow(session: AsyncSession, *sources: str) -> None:
    for source in sources:
        await set_consent(session, "brian", source=source, enabled=True, now=NOW)
    await session.commit()


# --- the boundary ---------------------------------------------------------------


def test_raw_looking_features_are_refused_whole_rather_than_stripped() -> None:
    """Stripping teaches the client that sending raw data is fine, and hides the bug."""
    for bad in (
        {"latitude": -0.42},
        {"lng": 36.95},
        {"notification_text": "hi"},
        {"sms_body": "Confirmed KES 400"},
        {"contact_name": "Someone"},
        {"screenshot_uri": "file://x"},
        {"wifi_ssid": "Home"},
        {"raw_payload": 1},
    ):
        with pytest.raises(ConsentError):
            check_features(bad)


def test_free_text_is_refused_however_it_is_named() -> None:
    """A long string is raw content wearing a different key."""
    with pytest.raises(ConsentError, match="free text"):
        check_features({"note": "x" * 200})
    # A short token from a vocabulary is fine.
    check_features({"place": "CAMPUS", "activity": "walking", "battery_bucket": "medium"})


def test_a_place_is_a_category_and_never_a_name() -> None:
    from app.context.policy import check_place

    check_place({"place": "CAMPUS"})
    with pytest.raises(ConsentError):
        check_place({"place": "Chuka University, Gate B"})
    assert "UNKNOWN" in PLACES


def test_a_dump_of_features_is_refused() -> None:
    with pytest.raises(ConsentError, match="raw dump"):
        check_features({f"k{i}": i for i in range(60)})


async def test_a_source_with_no_consent_row_is_denied(db_session: AsyncSession) -> None:
    """Deny by default. A new sensor does not get permission for free."""
    decision = await evaluate(
        db_session, "brian", source="app_usage", privacy_class="behavioural", features={}
    )
    assert decision.accepted is False
    assert "no consent" in decision.reason


async def test_an_unknown_source_is_denied(db_session: AsyncSession) -> None:
    decision = await evaluate(
        db_session, "brian", source="microphone", privacy_class="behavioural", features={}
    )
    assert decision.accepted is False
    assert "unknown source" in decision.reason
    assert "microphone" not in SOURCES


async def test_consent_only_ever_permits_derived_values(db_session: AsyncSession) -> None:
    row = await set_consent(db_session, "brian", source="place", enabled=True, now=NOW)
    await db_session.commit()
    assert row.upload_mode == "features_only"
    # There is no third mode. Turning consent off does not select a weaker one,
    # it selects none.
    off = await set_consent(db_session, "brian", source="place", enabled=False, now=NOW)
    assert off.upload_mode == "none"


async def test_a_package_outside_the_allowlist_is_refused(db_session: AsyncSession) -> None:
    await set_consent(
        db_session,
        "brian",
        source="notifications",
        enabled=True,
        package_allowlist=["com.mpesa", "moodle"],
        now=NOW,
    )
    await db_session.commit()

    allowed = await evaluate(
        db_session,
        "brian",
        source="notifications",
        privacy_class="sensitive",
        features={"category": "transaction"},
        package="com.mpesa",
    )
    refused = await evaluate(
        db_session,
        "brian",
        source="notifications",
        privacy_class="sensitive",
        features={"category": "message"},
        package="com.instagram.android",
    )
    assert allowed.accepted is True
    assert refused.accepted is False


async def test_notification_consent_with_no_allowlist_permits_nothing(
    db_session: AsyncSession,
) -> None:
    """An empty allowlist means nothing was decided, not that everything is allowed."""
    await set_consent(db_session, "brian", source="notifications", enabled=True, now=NOW)
    await db_session.commit()

    decision = await evaluate(
        db_session,
        "brian",
        source="notifications",
        privacy_class="sensitive",
        features={"category": "transaction"},
        package="com.mpesa",
    )

    assert decision.accepted is False
    assert "names no packages" in decision.reason


async def test_an_event_that_omits_its_package_cannot_skip_the_allowlist(
    db_session: AsyncSession,
) -> None:
    """Sending *less* information must never widen what is accepted."""
    await set_consent(
        db_session,
        "brian",
        source="notifications",
        enabled=True,
        package_allowlist=["com.mpesa"],
        now=NOW,
    )
    await db_session.commit()

    decision = await evaluate(
        db_session,
        "brian",
        source="notifications",
        privacy_class="sensitive",
        features={"category": "transaction"},
    )

    assert decision.accepted is False, "no package meant the allowlist was never consulted"


# --- ingestion is idempotent (N6) ------------------------------------------------


async def test_the_same_event_twice_is_stored_once(db_session: AsyncSession) -> None:
    """The phone drains an outbox over a link that drops. Duplicates are ordinary."""
    await _allow(db_session, "app_usage")

    first = await ingest(db_session, "brian", device_id="phone", events=[_event("e1")], now=NOW)
    second = await ingest(db_session, "brian", device_id="phone", events=[_event("e1")], now=NOW)
    await db_session.commit()

    assert first.accepted == ["e1"]
    assert second.accepted == []
    assert second.duplicates == ["e1"]
    rows = (await db_session.execute(select(ContextEvent))).scalars().all()
    assert len(rows) == 1, "a retry must not double a screen-time total"


async def test_duplicates_within_one_batch_are_also_collapsed(db_session: AsyncSession) -> None:
    await _allow(db_session, "app_usage")
    result = await ingest(
        db_session, "brian", device_id="phone", events=[_event("e1"), _event("e1")], now=NOW
    )
    await db_session.commit()
    assert result.accepted == ["e1"]
    assert result.duplicates == ["e1"]


async def test_a_rejected_event_says_why_and_does_not_block_the_rest(
    db_session: AsyncSession,
) -> None:
    await _allow(db_session, "app_usage")
    batch = [
        _event("good"),
        _event("leaky", latitude=-0.42),
        {"event_id": "nodate", "source": "app_usage", "occurred_at": "whenever", "features": {}},
        {"source": "app_usage", "occurred_at": NOW.isoformat(), "features": {}},
    ]
    result = await ingest(db_session, "brian", device_id="phone", events=batch, now=NOW)
    await db_session.commit()

    assert result.accepted == ["good"]
    reasons = {r["event_id"]: r["reason"] for r in result.rejected}
    assert "raw data" in reasons["leaky"]
    assert "ISO 8601" in reasons["nodate"]
    assert "event_id is required" in reasons[""]


async def test_an_event_from_the_future_is_refused(db_session: AsyncSession) -> None:
    await _allow(db_session, "app_usage")
    ahead = _event("ahead")
    ahead["occurred_at"] = (NOW + timedelta(hours=2)).isoformat()
    result = await ingest(db_session, "brian", device_id="phone", events=[ahead], now=NOW)
    assert [r["reason"] for r in result.rejected] == ["occurred_at is in the future"]


# --- the reducer -----------------------------------------------------------------


def test_a_windowed_gauge_takes_the_latest_reading_rather_than_a_sum() -> None:
    """Two readings of a 30-minute window are not 30 minutes of anything.

    Summing them double-counts, and produces a number that is both wrong and
    entirely plausible.
    """
    events = [
        ContextEvent(
            user_id="brian",
            event_id="a",
            source="place",
            type="place_transition",
            occurred_at=NOW - timedelta(minutes=40),
            features={"place": "HOSTEL", "social_screen_minutes_30m": 10},
        ),
        ContextEvent(
            user_id="brian",
            event_id="b",
            source="place",
            type="place_transition",
            occurred_at=NOW - timedelta(minutes=5),
            features={"place": "CAMPUS", "social_screen_minutes_30m": 12},
        ),
    ]
    features = reduce_events(events, now=NOW)
    assert features["place"] == "CAMPUS"
    assert features["social_screen_minutes_30m"] == 12, "the window, not the sum"
    assert features["_fresh"] is True


def test_a_stale_reading_is_reported_with_its_age_rather_than_as_now() -> None:
    old = ContextEvent(
        user_id="brian",
        event_id="a",
        source="place",
        type="place_transition",
        occurred_at=NOW - timedelta(hours=3),
        features={"place": "CAMPUS"},
    )
    features = reduce_events([old], now=NOW)
    assert features["_fresh"] is False
    assert features["_age_minutes"] == pytest.approx(180, abs=1)


def test_nothing_is_invented_for_a_feature_no_event_carried() -> None:
    features = reduce_events([], now=NOW)
    assert "place" not in features
    assert "_fresh" not in features


async def test_an_empty_context_says_it_is_unknown(db_session: AsyncSession) -> None:
    """Silence must not be read as a situation."""
    context = await current_context(db_session, "brian", now=NOW)
    assert context["known"] is False
    assert context["features"] == {}


# --- revocation actually revokes -------------------------------------------------


async def test_revoking_stops_collection_and_destroys_what_was_derived(
    db_session: AsyncSession,
) -> None:
    """ "Permission off" while the server keeps six months of derived context is fake."""
    await _allow(db_session, "app_usage", "place")
    await ingest(
        db_session,
        "brian",
        device_id="phone",
        events=[_event("e1"), _event("e2", source="place", place="CAMPUS")],
        now=NOW,
    )
    db_session.add(ContextSnapshot(user_id="brian", features={"place": "CAMPUS"}))
    await db_session.commit()

    result = await revoke(db_session, "brian", source="app_usage", now=NOW)
    await db_session.commit()

    # Counted, so "we deleted it" is testable rather than a claim.
    assert result.events_purged == 1
    remaining = (await db_session.execute(select(ContextEvent))).scalars().all()
    assert [e.source for e in remaining] == ["place"]
    assert (await db_session.execute(select(ContextSnapshot))).scalars().all() == []

    consent = (
        await db_session.execute(select(SensorConsent).where(SensorConsent.source == "app_usage"))
    ).scalar_one()
    assert consent.enabled is False
    assert consent.revoked_at is not None

    # And nothing further is accepted from it.
    after = await ingest(db_session, "brian", device_id="phone", events=[_event("e3")], now=NOW)
    assert after.accepted == []
    assert "not active" in after.rejected[0]["reason"]


async def test_retention_is_fixed_when_the_event_is_written(db_session: AsyncSession) -> None:
    """Changing consent later must not retroactively extend what is kept."""
    await set_consent(
        db_session, "brian", source="app_usage", enabled=True, server_retention_days=7, now=NOW
    )
    await db_session.commit()
    await ingest(db_session, "brian", device_id="phone", events=[_event("e1")], now=NOW)
    await db_session.commit()

    stored = (await db_session.execute(select(ContextEvent))).scalars().one()
    assert stored.expires_at is not None

    # Widening retention now leaves the already-written row on its old clock.
    await set_consent(
        db_session, "brian", source="app_usage", enabled=True, server_retention_days=365, now=NOW
    )
    await db_session.commit()

    purged = await purge_expired(db_session, "brian", now=NOW + timedelta(days=8))
    await db_session.commit()
    assert purged == 1
    assert (await db_session.execute(select(ContextEvent))).scalars().all() == []


async def test_the_retention_tick_enforces_expiry_without_being_asked(
    db_session: AsyncSession, monkeypatch: pytest.MonkeyPatch
) -> None:
    """A retention nobody enforces is a promise nobody kept.

    Until the scheduler ran this, `purge_expired` only happened when a client
    called the endpoint — so the most personal rows in the database expired on
    paper and stayed on disk.
    """
    from app.config import Settings
    from app.scheduling import scheduler

    await set_consent(
        db_session, "brian", source="app_usage", enabled=True, server_retention_days=1, now=NOW
    )
    await db_session.commit()
    await ingest(db_session, "brian", device_id="phone", events=[_event("old")], now=NOW)
    await db_session.commit()
    assert (await db_session.execute(select(ContextEvent))).scalars().one()

    class _Factory:
        """Stands in for SessionLocal: hands the tick this test's session."""

        def __call__(self) -> _Factory:
            return self

        async def __aenter__(self) -> AsyncSession:
            return db_session

        async def __aexit__(self, *exc: object) -> bool:
            return False

    monkeypatch.setattr(scheduler, "SessionLocal", _Factory())
    settings = Settings(jarvis_jwt_secret="s", database_url="sqlite+aiosqlite:///:memory:")
    # NOW is a week in the past and the event had one day, so it is overdue by
    # any real clock — the tick uses the real one, as it must in production.
    await scheduler._retention_tick(settings)

    assert (await db_session.execute(select(ContextEvent))).scalars().all() == []


def test_the_retention_tick_is_its_own_job_and_runs_at_startup() -> None:
    """Separate failure domain from reminders, and not gated behind a flag."""
    import inspect

    from app.scheduling import scheduler

    source = inspect.getsource(scheduler)
    assert 'id="retention_tick"' in source
    assert "retention tick failed" in source
    # Once at startup, before the interval job exists: a host that is rarely up
    # for six hours straight must still keep the promise.
    before_start = inspect.getsource(scheduler.start_scheduler).split("scheduler.start()")[0]
    assert "_retention_tick(settings)" in before_start


# --- what Jarvis can see ----------------------------------------------------------


async def test_the_context_tool_is_read_only_and_reports_freshness(
    db_session: AsyncSession,
) -> None:
    # The tool reads the real clock, so the event has to be genuinely recent.
    live = datetime.now(UTC)
    await _allow(db_session, "place")
    event = _event("e1", source="place", place="CAMPUS")
    event["occurred_at"] = (live - timedelta(minutes=2)).isoformat()
    await ingest(db_session, "brian", device_id="phone", events=[event], now=live)
    await db_session.commit()

    from app.tools.registry import REGISTRY

    assert REGISTRY["get_current_context"].policy.risk == "READ"

    result = await execute_tool(
        "get_current_context",
        {},
        trust_context=TrustContext(),
        ctx=ToolContext(session=db_session, user_id="brian"),
    )
    assert isinstance(result.content, dict)
    assert result.content["known"] is True
    assert result.content["features"]["place"] == "CAMPUS"
    # Nothing resembling raw data can reach here, because nothing resembling it
    # was ever stored.
    assert not any(
        part in key.lower()
        for key in result.content["features"]
        for part in ("lat", "lon", "text", "body")
    )


async def test_context_is_scoped_to_the_user(db_session: AsyncSession) -> None:
    await set_consent(db_session, "someone-else", source="app_usage", enabled=True, now=NOW)
    await db_session.commit()
    await ingest(db_session, "someone-else", device_id="phone", events=[_event("e1")], now=NOW)
    await db_session.commit()

    mine = await current_context(db_session, "brian", now=NOW)
    assert mine["known"] is False


def test_counters_accumulate_where_gauges_do_not() -> None:
    """The opt-in half of the same rule."""
    events = [
        ContextEvent(
            user_id="brian",
            event_id="a",
            source="screen",
            type="unlock",
            occurred_at=NOW - timedelta(minutes=30),
            features={"unlock_count": 3, "battery_bucket": "high"},
        ),
        ContextEvent(
            user_id="brian",
            event_id="b",
            source="screen",
            type="unlock",
            occurred_at=NOW - timedelta(minutes=2),
            features={"unlock_count": 4, "battery_bucket": "medium"},
        ),
    ]
    features = reduce_events(events, now=NOW)
    assert features["unlock_count"] == 7, "counters add up"
    assert features["battery_bucket"] == "medium", "gauges take the latest"
