"""Full Context Mode (ADR 0012, accepted 2026-09-20): the owner's device is trusted.

One user, his own phone, his own server. With the mode on, a source needs no
consent row, raw keys — a coordinate, a network name, a notification body —
are accepted, and the package allowlist is advisory. What still means no: a
source he turned off. What still holds: the shape (flat scalars, bounded),
the retention, the revocation. The strict boundary is the same code with
the flag off, and the rest of the suite runs against that.
"""

from __future__ import annotations

from datetime import UTC, datetime

from sqlalchemy.ext.asyncio import AsyncSession

from app.context.policy import ConsentError, check_features, evaluate
from app.context.service import ingest, revoke, set_consent

NOW = datetime(2026, 9, 20, 9, 0, tzinfo=UTC)


async def test_no_consent_row_is_permission_when_the_owner_trusts_his_own_device(
    db_session: AsyncSession,
) -> None:
    strict = await evaluate(
        db_session,
        "brian",
        source="location",
        privacy_class="behavioural",
        features={"lat": -0.33, "lon": 37.65},
        full_context=False,
    )
    assert strict.accepted is False

    trusted = await evaluate(
        db_session,
        "brian",
        source="location",
        privacy_class="behavioural",
        features={"lat": -0.33, "lon": 37.65, "ssid": "CU-Student"},
        full_context=True,
    )
    assert trusted.accepted is True
    assert trusted.expires_at is not None, "retention still applies"


def test_raw_keys_and_text_are_accepted_but_the_shape_is_still_a_row() -> None:
    check_features({"notification_body": "M-PESA confirmed. Ksh2,340 sent"}, full_context=True)
    check_features({"lat": -0.3, "lon": 37.6, "address_text": "Chuka"}, full_context=True)
    try:
        check_features({"nested": {"a": 1}}, full_context=True)
    except ConsentError:
        pass
    else:
        raise AssertionError("a nested blob is not a feature in any mode")
    try:
        check_features({"body": "x" * 5000}, full_context=True)
    except ConsentError:
        pass
    else:
        raise AssertionError("bounded, even when trusted")


async def test_a_source_he_turned_off_stays_off(db_session: AsyncSession) -> None:
    await set_consent(db_session, "brian", source="device", enabled=True, purpose="battery")
    await revoke(db_session, "brian", source="device")
    await db_session.commit()
    decision = await evaluate(
        db_session,
        "brian",
        source="device",
        privacy_class="behavioural",
        features={"battery_pct": 12},
        full_context=True,
    )
    assert decision.accepted is False
    assert "not active" in decision.reason


async def test_notifications_need_no_allowlist_when_trusted(db_session: AsyncSession) -> None:
    result = await ingest(
        db_session,
        "brian",
        device_id="phone",
        events=[
            {
                "event_id": "n1",
                "source": "notifications",
                "occurred_at": NOW.isoformat(),
                "features": {"package": "com.safaricom.mpesa", "amount": 2340},
                "package": "com.safaricom.mpesa",
            }
        ],
        now=NOW,
        full_context=True,
    )
    assert result.accepted == ["n1"], result.rejected
