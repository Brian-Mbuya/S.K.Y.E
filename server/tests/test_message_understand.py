"""Messages the phone could not place, read by the model — within budget (2026-09-23).

The model never runs here: a fake brain stands in, so these pin what Python
does around it — the checks on every answer, the spend caps that come before
any call, and the cache that means a message is paid for once.
"""

from __future__ import annotations

from typing import Any

import pytest
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.provider import Usage
from app.config import get_settings
from app.messages import understand as mod
from app.messages.triage import triage
from app.messages.understand import MessageReading, Slot, UnderstandIn, checked, over_budget

UNITS = {"COSC 435", "COSC 464", "COSC 472", "COSC 451"}


def _body(text: str, **kw: Any) -> UnderstandIn:
    return UnderstandIn(
        conversation=kw.get("conversation", "EB1/CS/23"),
        group=kw.get("group", True),
        sender=kw.get("sender", "Silvia"),
        text=text,
        at="2026-09-23T15:22:00+03:00",
        now="2026-09-23T15:22:05+03:00",
        units=sorted(UNITS),
    )


class FakeBrain:
    def __init__(self, reading: MessageReading, cost: float = 0.0) -> None:
        self.reading = reading
        self.cost = cost
        self.calls = 0

    async def reason_structured(self, messages: list[dict[str, Any]], **_: Any) -> Any:
        self.calls += 1
        assert "THE MESSAGE" in messages[0]["content"]
        return (
            self.reading,
            Usage(prompt_tokens=600, completion_tokens=60, total_tokens=660),
            self.cost,
        )


def _use(monkeypatch: pytest.MonkeyPatch, brain: FakeBrain) -> None:
    async def build(*_: Any, **__: Any) -> FakeBrain:
        return brain

    monkeypatch.setattr(mod, "build_brain", build)


# --- the triage that said "Reply to EB1/CS/23" --------------------------------------------


def test_a_group_confirmation_is_not_a_reply_to_write() -> None:
    result = triage("com.whatsapp", "EB1/CS/23: Silvia", "4pm class iko", known_units=UNITS)
    assert result.group == "EB1/CS/23"
    assert result.sender == "Silvia"
    assert result.suggested_capture is None


def test_a_direct_question_still_is() -> None:
    result = triage("com.whatsapp", "Mum", "Urgent, when are you paying the fees today?")
    assert result.important
    assert result.suggested_capture is not None
    assert result.suggested_capture.startswith("Reply to Mum:")


# --- the checks on every answer -----------------------------------------------------------


def test_a_class_kind_for_a_unit_he_does_not_take_is_nothing() -> None:
    out = checked(MessageReading(kind="cancel", summary="COSC 428 is off", unit="COSC 428"), UNITS)
    assert out["kind"] == "fyi"
    ok = checked(
        MessageReading(
            kind="confirm", summary="4pm is on", unit="cosc464", date="2026-09-23", time="16:00"
        ),
        UNITS,
    )
    assert (ok["kind"], ok["unit"], ok["time"]) == ("confirm", "COSC 464", "16:00")


def test_an_event_or_move_without_a_time_is_not_actionable() -> None:
    assert checked(MessageReading(kind="event", summary="Rotaract tonight"), UNITS)["kind"] == "fyi"
    bad = checked(MessageReading(kind="event", summary="x", time="7pm-ish", date="tomorrow"), UNITS)
    assert bad["kind"] == "fyi" and bad["date"] is None
    good = checked(
        MessageReading(
            kind="event", summary="Rotaract", time="19:00", date="2026-09-23", venue="BSR 302"
        ),
        UNITS,
    )
    assert (good["kind"], good["time"], good["venue"]) == ("event", "19:00", "BSR 302")


def test_needs_reply_only_rides_on_a_question() -> None:
    out = checked(MessageReading(kind="fyi", summary="x", needs_reply=True), UNITS)
    assert out["needs_reply"] is False


# --- the budget, before any call ----------------------------------------------------------


def test_caps_stop_hosted_spend_but_a_local_model_only_counts_calls() -> None:
    s = get_settings()
    assert over_budget({"calls": s.llm_daily_calls}, s, hosted=True) is not None
    # The card on the desk reads ten times as many before its runaway guard.
    assert over_budget({"calls": s.llm_daily_calls}, s, hosted=False) is None
    assert over_budget({"calls": s.llm_daily_calls_local}, s, hosted=False) is not None
    assert over_budget({"calls": 0, "usd_day": s.llm_daily_usd}, s, hosted=True) is not None
    assert (
        over_budget({"calls": 0, "usd_day": 0.0, "usd_total": s.llm_total_usd}, s, hosted=True)
        is not None
    )
    assert over_budget({"calls": 0, "usd_day": 5.0, "usd_total": 5.0}, s, hosted=False) is None
    assert over_budget({"calls": 0, "usd_day": 0.0, "usd_total": 0.0}, s, hosted=True) is None


@pytest.mark.asyncio
async def test_one_message_is_paid_for_once_and_spend_is_counted(
    db_session: AsyncSession, monkeypatch: pytest.MonkeyPatch
) -> None:
    brain = FakeBrain(
        MessageReading(
            kind="move",
            summary="COSC 464 moved to 5pm",
            unit="COSC 464",
            date="2026-09-23",
            time="17:00",
            confidence=0.8,
        )
    )
    _use(monkeypatch, brain)
    settings = get_settings()
    first = await mod.understand(
        db_session, settings, "brian", _body("the 4pm one has been pushed to 5")
    )
    assert first["kind"] == "move" and first["time"] == "17:00"
    again = await mod.understand(
        db_session, settings, "brian", _body("the 4pm one has been pushed to 5")
    )
    assert again.get("cached") is True
    assert brain.calls == 1
    spent = await mod.budget(db_session, "brian")
    assert spent["calls"] == 1
    # LiteLLM could not price it (cost 0.0): the tokens at the configured rate.
    expected = (600 * settings.llm_usd_per_mtok_in + 60 * settings.llm_usd_per_mtok_out) / 1_000_000
    assert spent["usd_total"] == pytest.approx(expected, rel=1e-3)


@pytest.mark.asyncio
async def test_over_the_cap_nothing_is_called(
    db_session: AsyncSession, monkeypatch: pytest.MonkeyPatch
) -> None:
    brain = FakeBrain(MessageReading(kind="fyi", summary="x"))
    _use(monkeypatch, brain)
    settings = get_settings()
    await mod._put(
        db_session,
        "brian",
        mod.BUDGET_KEY,
        {"day": mod._today(), "calls": 0, "usd_day": 0.0, "usd_total": 99.0},
    )
    await db_session.commit()
    out = await mod.understand(db_session, settings, "brian", _body("anything at 2pm"))
    assert out["skipped"] and "total spend cap" in out["skipped"]
    assert brain.calls == 0


@pytest.mark.asyncio
async def test_a_model_error_is_just_not_read(
    db_session: AsyncSession, monkeypatch: pytest.MonkeyPatch
) -> None:
    class Broken(FakeBrain):
        async def reason_structured(self, messages: list[dict[str, Any]], **_: Any) -> Any:
            raise RuntimeError("429 prepayment credits are depleted")

    _use(monkeypatch, Broken(MessageReading(kind="fyi", summary="")))
    out = await mod.understand(db_session, get_settings(), "brian", _body("class at 2pm moved"))
    assert out["skipped"].startswith("model error")


def test_a_change_on_a_day_the_class_does_not_meet_is_nothing() -> None:
    # COSC 451 meets on Fridays; "moved tomorrow" read on a Wednesday is a Thursday.
    table = [Slot(code="COSC 451", weekday=4, start="07:00", end="10:00", venue="SRP B01A")]
    thursday = MessageReading(
        kind="move", summary="x", unit="COSC 451", date="2026-09-24", time="10:00"
    )
    assert checked(thursday, UNITS, table)["kind"] == "fyi"
    friday = MessageReading(
        kind="move", summary="x", unit="COSC 451", date="2026-09-25", time="10:00"
    )
    assert checked(friday, UNITS, table)["kind"] == "move"


def test_the_words_a_small_model_gives_for_a_day_or_clock_are_resolved_against_now() -> None:
    # The P4's 4B answers "tomorrow" and "2pm" where the schema asks for a date and HH:MM
    # (measured 2026-10-09); with the message's own clock Python resolves them.
    from datetime import datetime

    now = datetime.fromisoformat("2026-10-08T21:05:00+03:00")  # a Thursday
    out = checked(
        MessageReading(
            meaning="the 434 lecturer moved it to 2pm",
            kind="move",
            summary="COSC 434 at 14:00 tomorrow",
            unit="COSC 464",
            date="tomorrow",
            time="2pm",
        ),
        UNITS,
        now=now,
    )
    assert (out["kind"], out["date"], out["time"]) == ("move", "2026-10-09", "14:00")
    event = checked(
        MessageReading(kind="event", summary="x", date="Wednesday", time="7pm"), UNITS, now=now
    )
    assert (event["date"], event["time"]) == ("2026-10-14", "19:00")
    assert (
        checked(
            MessageReading(kind="event", summary="x", date="next week", time="08:00-10:00"),
            UNITS,
            now=now,
        )["time"]
        == "08:00"
    )


def test_what_the_message_says_beats_what_the_model_wrote_back() -> None:
    from datetime import datetime

    now = datetime.fromisoformat("2026-10-08T21:05:00+03:00")  # a Thursday
    event = checked(
        MessageReading(kind="event", summary="x", date="2026-10-12", time="21:00", venue="none"),
        UNITS,
        now=now,
        text="Fellowship this Wednesday 8pm at the Hall",
    )
    assert (event["date"], event["time"], event["venue"]) == ("2026-10-14", "20:00", None)
    confirm = checked(
        MessageReading(kind="confirm", summary="x", unit="434"),
        {"COSC 434", "COSC 472"},
        now=now,
        text="Guys 434 iko kesho usual time",
    )
    said = (confirm["kind"], confirm["unit"], confirm["date"])
    assert said == ("confirm", "COSC 434", "2026-10-09")


def test_a_class_nobody_named_is_not_his_business() -> None:
    reading = MessageReading(kind="confirm", summary="COSC 464 is on", unit="COSC 464")
    table = [Slot(code="COSC 464", weekday=2, start="16:00", end="18:00")]
    mum = checked(reading, UNITS, table, text="Brian umekula? Nipigie ukipata time")
    assert mum["kind"] == "fyi"
    named = checked(reading, UNITS, table, text="iko leo", earlier="who has the 464 notes")
    assert named["kind"] == "confirm"
    # "the 4pm one" is the class at 16:00 on his timetable.
    assert checked(reading, UNITS, table, text="the 4pm one iko")["kind"] == "confirm"
    # In a direct chat a time is a plan, not a class (2026-10-10: "Its from 4:00pm" was 464).
    friend = MessageReading(kind="fyi", summary="COSC 464 at 4pm today", unit="COSC 464")
    plan = checked(friend, UNITS, table, text="Its from 4:00pm", group=False)
    assert plan["unit"] is None
    assert checked(reading, UNITS, table, text="the 4pm one iko", group=False)["kind"] == "fyi"


def test_a_reading_its_line_does_not_back_is_marked_unsure() -> None:
    # The model leaves confidence at 0.5 whatever it says; Python asks the line, as the phone does.
    group_q = checked(
        MessageReading(kind="task", summary="x", confidence=0.85),
        UNITS,
        text="Who has the 451 notes from Friday?",
        group=True,
    )
    assert group_q["confidence"] == 0.3
    to_him = checked(
        MessageReading(kind="task", summary="x", confidence=0.85),
        UNITS,
        text="Brian push the ERD before Friday",
        group=True,
    )
    assert to_him["confidence"] == 0.85
    promo = checked(
        MessageReading(kind="ask", summary="x"), UNITS, text="Get 50% off pizza today!", group=True
    )
    assert promo["confidence"] == 0.3


def test_a_room_change_the_line_states_is_a_venue_even_when_the_model_says_noise() -> None:
    # Live on the P4, 2026-10-27: "Venue for COSC 451 tomorrow is LAB 4" came back as noise.
    from datetime import datetime

    now = datetime.fromisoformat("2026-10-29T21:00:00+03:00")  # a Thursday; tomorrow Friday
    table = [Slot(code="COSC 451", weekday=4, start="07:00", end="10:00", venue="SRP B01A")]
    text = "Venue for COSC 451 tomorrow is LAB 4"
    out = checked(
        MessageReading(kind="noise", summary="x", unit="COSC 451"),
        UNITS,
        table,
        now,
        text=text,
        group=True,
    )
    assert out["kind"] == "venue"
    assert out["venue"] == "LAB 4"
    assert out["confidence"] >= 0.5
    # A line with no room in it stays what the model said.
    plain = checked(
        MessageReading(kind="noise", summary="x"), UNITS, table, now, text="venue?", group=True
    )
    assert plain["kind"] == "noise"
