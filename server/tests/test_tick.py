"""The proactive tick: the only path where Jarvis speaks first.

What this defends is the join between the consent boundary and the notification.
The tick reads what the phone already sent through that boundary — it never
takes a situation from a caller — and it delivers nothing that the gates did not
allow. The usual outcome is a logged ``DO_NOTHING`` and a silent phone.
"""

from __future__ import annotations

from datetime import UTC, date, datetime, timedelta

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.context.service import ingest, set_consent
from app.learning.gates import DO_NOTHING
from app.learning.policy import HOLDOUT, PolicyConfig
from app.learning.tick import HEADLINES, compose, run_once
from app.models import Device, PlannerRun, Recommendation, StudyPlanItem
from app.notifications.fcm import SendResult

NAIROBI_NOON = datetime(2026, 9, 9, 9, 0, tzinfo=UTC)  # 12:00 in Nairobi
DAY = date(2026, 9, 9)

# Delivery tests say they are not about the holdout, so that a nudge withheld
# by design cannot make "it reached the device" a coin toss.
NO_HOLDOUT = PolicyConfig(holdout_rate=0.0)
SHADOW = PolicyConfig(holdout_rate=1.0)


class RecordingSender:
    """An FCM sender that remembers rather than sends."""

    def __init__(self, *, unregistered: bool = False) -> None:
        self.sent: list[dict[str, object]] = []
        self._unregistered = unregistered

    async def send(self, token: str, *, title: str, body: str, data: dict[str, str]) -> SendResult:
        self.sent.append({"token": token, "title": title, "body": body, "data": data})
        return SendResult(ok=not self._unregistered, unregistered=self._unregistered)


async def _device(session: AsyncSession, token: str = "tok-1") -> Device:
    device = Device(user_id="brian", fcm_token=token, platform="android", active=True)
    session.add(device)
    await session.flush()
    return device


async def _imminent_block(session: AsyncSession) -> None:
    start = NAIROBI_NOON + timedelta(minutes=5)
    session.add_all(
        [
            PlannerRun(
                user_id="brian",
                plan_date=DAY,
                tz="Africa/Nairobi",
                weights_version="p7-v1",
                generated_at=NAIROBI_NOON - timedelta(hours=4),
                free_minutes=180,
            ),
            StudyPlanItem(
                user_id="brian",
                plan_date=DAY,
                kind="revision",
                title="Revise consensus",
                start_at=start,
                end_at=start + timedelta(minutes=60),
                minutes=60,
                status="planned",
                priority_score=0.95,
                reasons=["Algorithms CAT in 3 days", "the topic is 22% of the paper"],
            ),
        ]
    )
    await session.flush()


async def _report_place(session: AsyncSession, place: str) -> None:
    """The phone reporting through the real consent boundary, not a fixture shortcut."""
    await set_consent(session, "brian", source="place", enabled=True, now=NAIROBI_NOON)
    await ingest(
        session,
        "brian",
        device_id="phone",
        events=[
            {
                "event_id": f"place-{place}",
                "source": "place",
                "type": "place_change",
                "occurred_at": (NAIROBI_NOON - timedelta(minutes=2)).isoformat(),
                "privacy_class": "behavioural",
                "features": {"place": place},
            }
        ],
        now=NAIROBI_NOON,
    )
    await session.flush()


# --- wording ----------------------------------------------------------------------


def test_every_action_has_a_fixed_headline() -> None:
    """No model writes notification copy. A fluent wrong nudge is worse than a dull one."""
    from app.learning.gates import ACTIONS

    for action in ACTIONS:
        if action == DO_NOTHING:
            continue
        assert action in HEADLINES, f"{action} would be delivered as 'Jarvis'"


def test_the_body_is_the_deterministic_reasons() -> None:
    title, body = compose("START_PLANNED_BLOCK", ["starts in 5 min", "CAT in 3 days", "extra"])

    assert title == "Study block"
    assert body == "starts in 5 min; CAT in 3 days", "two reasons, not a paragraph"


def test_a_decision_with_no_reasons_still_composes() -> None:
    _, body = compose("TAKE_A_BREAK", [])

    assert body


# --- the tick ---------------------------------------------------------------------


async def test_a_quiet_situation_notifies_nobody_but_is_still_recorded(
    db_session: AsyncSession,
) -> None:
    await _device(db_session)
    sender = RecordingSender()

    decision = await run_once(db_session, sender, "brian", now=NAIROBI_NOON)
    await db_session.commit()

    assert decision["action"] == DO_NOTHING
    assert decision["delivered_to"] == 0
    assert sender.sent == []
    # The row is the evidence that silence was the right call.
    row = (await db_session.execute(select(Recommendation))).scalars().one()
    assert row.delivered is False
    assert row.suppressed_by


async def test_an_empty_context_is_reported_as_unknown_rather_than_assumed(
    db_session: AsyncSession,
) -> None:
    decision = await run_once(db_session, RecordingSender(), "brian", now=NAIROBI_NOON)

    assert decision["context_known"] is False


async def test_a_gated_decision_reaches_the_device(db_session: AsyncSession) -> None:
    await _device(db_session)
    await _imminent_block(db_session)
    sender = RecordingSender()

    decision = await run_once(db_session, sender, "brian", now=NAIROBI_NOON, policy=NO_HOLDOUT)
    await db_session.commit()

    assert decision["action"] == "START_PLANNED_BLOCK"
    assert decision["delivered_to"] == 1
    assert len(sender.sent) == 1
    payload = sender.sent[0]
    assert payload["title"] == "Study block"
    assert payload["data"]["type"] == "nudge"
    assert payload["data"]["recommendation_id"] == decision["recommendation_id"]


async def test_a_withheld_decision_reaches_nobody_but_is_recorded_in_full(
    db_session: AsyncSession,
) -> None:
    """The holdout is a silent phone plus a row that says what it would have said."""
    await _device(db_session)
    await _imminent_block(db_session)
    sender = RecordingSender()

    decision = await run_once(db_session, sender, "brian", now=NAIROBI_NOON, policy=SHADOW)
    await db_session.commit()

    assert decision["action"] == DO_NOTHING
    assert decision["withheld_action"] == "START_PLANNED_BLOCK"
    assert decision["suppressed_by"] == HOLDOUT
    assert decision["delivered_to"] == 0
    assert sender.sent == []
    row = (await db_session.execute(select(Recommendation))).scalars().one()
    assert row.delivered is False
    assert row.withheld_action == "START_PLANNED_BLOCK"
    assert row.reasons, "the counterfactual keeps the reasons it would have shown"


async def test_the_tick_reads_the_situation_the_phone_reported(
    db_session: AsyncSession,
) -> None:
    """The place comes through the consent boundary, and shows up in the reason."""
    await _device(db_session)
    await _imminent_block(db_session)
    await _report_place(db_session, "HOSTEL")

    decision = await run_once(
        db_session, RecordingSender(), "brian", now=NAIROBI_NOON, policy=NO_HOLDOUT
    )

    assert decision["context_known"] is True
    assert "currently at hostel" in decision["reasons"]


async def test_an_inactive_device_is_not_notified(db_session: AsyncSession) -> None:
    device = await _device(db_session)
    device.active = False
    await _imminent_block(db_session)
    sender = RecordingSender()

    decision = await run_once(db_session, sender, "brian", now=NAIROBI_NOON, policy=NO_HOLDOUT)

    assert decision["speaks"] is True
    assert decision["delivered_to"] == 0
    assert sender.sent == []


async def test_a_dead_token_deactivates_its_device(db_session: AsyncSession) -> None:
    """A reinstalled app must not keep a phantom device on the list forever."""
    device = await _device(db_session)
    await _imminent_block(db_session)

    decision = await run_once(
        db_session,
        RecordingSender(unregistered=True),
        "brian",
        now=NAIROBI_NOON,
        policy=NO_HOLDOUT,
    )
    await db_session.commit()

    assert decision["delivered_to"] == 0
    assert device.active is False


async def test_a_second_tick_moments_later_stays_quiet(db_session: AsyncSession) -> None:
    """The cooldown is what stops an interval job becoming a stream of notifications."""
    await _device(db_session)
    await _imminent_block(db_session)
    sender = RecordingSender()

    first = await run_once(db_session, sender, "brian", now=NAIROBI_NOON, policy=NO_HOLDOUT)
    second = await run_once(
        db_session, sender, "brian", now=NAIROBI_NOON + timedelta(minutes=2), policy=NO_HOLDOUT
    )
    await db_session.commit()

    assert first["speaks"] is True
    assert second["action"] == DO_NOTHING
    assert second["suppressed_by"] == "cooldown"
    assert len(sender.sent) == 1, "one nudge, however often the job runs"


async def test_a_withheld_nudge_keeps_the_next_tick_quiet_too(db_session: AsyncSession) -> None:
    """Otherwise the interval job would re-draw every ten minutes until it spoke."""
    await _device(db_session)
    await _imminent_block(db_session)
    sender = RecordingSender()

    first = await run_once(db_session, sender, "brian", now=NAIROBI_NOON, policy=SHADOW)
    # The second tick has no holdout at all; only the first one's row can keep it quiet.
    second = await run_once(
        db_session, sender, "brian", now=NAIROBI_NOON + timedelta(minutes=2), policy=NO_HOLDOUT
    )
    await db_session.commit()

    assert first["withheld_action"] == "START_PLANNED_BLOCK"
    assert second["action"] == DO_NOTHING
    assert second["suppressed_by"] == "cooldown"
    assert sender.sent == [], "the silent arm stays silent for the whole moment"


async def test_the_evaluate_endpoint_takes_no_situation_from_the_caller() -> None:
    """There must be no request body that can invent a place or an urgency."""
    from app.learning.api import evaluate_now

    params = set(evaluate_now.__annotations__) - {"return"}
    assert params == {"user_id", "session"}
