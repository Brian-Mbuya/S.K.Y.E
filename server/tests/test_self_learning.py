"""Skye marks her own work and knows him in one place (2026-11-04): his verdicts reach the P4, the
exam rules on what she may teach, and every claim about him is counted by Python."""

from __future__ import annotations

import json
from collections.abc import AsyncIterator
from datetime import UTC, date, datetime, timedelta
from typing import Any

import pytest_asyncio
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app.db import Base
from app.learning import portrait, selfexam, taskmind, teacher
from app.messages import learned
from app.models import PhoneReading, Preference

USER = "brian"


@pytest_asyncio.fixture
async def session() -> AsyncIterator[AsyncSession]:
    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )
    async with engine.begin() as c:
        await c.run_sync(Base.metadata.create_all)
    async with async_sessionmaker(engine, expire_on_commit=False)() as s:
        yield s


def _label(i: str, text: str, kind: str, outcome: str, **more: Any) -> dict[str, Any]:
    return {
        "messageId": i,
        "text": text,
        "chat": "Eric",
        "kind": kind,
        "outcome": outcome,
        "at": 1793454598638,
        **more,
    }


def _backup(*labels: dict[str, Any]) -> dict[str, Any]:
    return {"data": {"labels.json": json.dumps({"pending": [], "labels": list(labels)})}}


def test_a_verdict_says_what_the_line_really_was() -> None:
    assert selfexam.truth_of(_label("a", "t", "noise", "right")) == "noise"
    assert selfexam.truth_of(_label("a", "t", "ask", "wrong", correct="noise")) == "noise"
    assert (
        selfexam.truth_of(_label("a", "t", "task", "wrong", correct=None, notKind="task")) == "fyi"
    )
    assert selfexam.truth_of(_label("a", "t", "ask", "not_useful")) == "fyi"
    assert selfexam.truth_of(_label("a", "t", "ask", "wrong", correct=None)) is None


def test_a_garbled_backup_gives_no_verdicts() -> None:
    assert selfexam.verdicts(None) == []
    assert selfexam.verdicts({"data": {"labels.json": "not json"}}) == []


async def test_his_verdicts_reach_the_p4_and_undo_a_lesson_once(session: AsyncSession) -> None:
    session.add(
        Preference(
            user_id=USER,
            key=selfexam.LABELS_PART,
            value=_backup(
                _label("m1", "Piga 120 times 6", "task", "wrong", correct=None, notKind="task")
            ),
        )
    )
    old = datetime(2026, 10, 30, tzinfo=UTC)
    session.add(
        PhoneReading(
            user_id=USER,
            line_id="m1",
            conversation="Angie",
            text="Piga 120 times 6",
            said_at="2026-10-30T11:00:00+03:00",
            phone_kind="task",
            checked_at=old,
            teacher_kind="task",
            teacher_confidence=0.5,
            lesson=False,
        )
    )
    await session.commit()
    assert await selfexam.harvest(session, USER) == 1
    answers = await learned.load(session, USER)
    assert [(a["message_id"], learned.truth(a)) for a in answers] == [("m1", "fyi")]
    row = (await session.execute(PhoneReading.__table__.select())).first()
    assert row is not None and row.teacher_kind == "fyi" and row.lesson
    assert row.checked_at.replace(tzinfo=UTC) > old  # so the phone fetches it again
    assert await selfexam.harvest(session, USER) == 0


def test_the_exam_rules_only_on_what_it_has_seen_enough_of() -> None:
    exam = selfexam.scored(
        [("task", "fyi")] * 4 + [("task", "task")] + [("ask", "ask")] * 5 + [("event", "fyi")]
    )
    assert exam["lines"] == 11 and exam["right"] == 6
    assert selfexam.ruling(exam, "task") == 0.2
    assert not selfexam.may_teach(exam, "task")
    assert selfexam.ruling(exam, "ask") == 1.0 and selfexam.may_teach(exam, "ask")
    assert selfexam.ruling(exam, "event") is None and selfexam.may_teach(exam, "event")
    assert selfexam.may_teach(None, "task")


def test_noise_and_fyi_count_as_one_but_the_strict_number_is_kept() -> None:
    exam = selfexam.scored([("noise", "fyi"), ("fyi", "fyi"), ("fyi", "ask")])
    assert (exam["right"], exam["exact"]) == (2, 1)
    assert exam["kinds"]["fyi"] == {"said": 2, "right": 1}


def test_moving_a_line_between_noise_and_fyi_is_no_lesson() -> None:
    assert not teacher.lesson("noise", "fyi", 0.5)
    assert not teacher.lesson("fyi", "noise", 0.5)
    assert teacher.lesson("noise", "ask", 0.5)


def test_his_answers_become_claims_and_a_none_does_not() -> None:
    answers = {
        "study.worries": {"values": ["COSC 435"], "at": 1},
        "study.project": {"values": ["None"], "at": 1},
        "learn.band.free|EVENING": {"values": ["Gaming"], "at": 1},
    }
    part = {"data": {"skye_questions": {"answers": {"t": "s", "v": json.dumps(answers)}}}}
    got = {c["key"]: c["text"] for c in portrait.his_answers(part)}
    assert got == {
        "study.worries": "The unit he worries about most: COSC 435",
        "learn.band.free|EVENING": "Free-day evenings: gaming",
    }


def _day(*gym: str, sleep: int | None = 360) -> dict[str, Any]:
    return {
        "stays": [{"place": "GYM", "start": s, "minutes": 60} for s in gym],
        "sleep_minutes": sleep,
        "chats": {"Eric": 3, "Angie": 5, "Peggy": 1},
    }


def test_his_days_are_counted_and_two_visits_are_no_habit() -> None:
    routine = {"data": {"routine": json.dumps({"gym": {"start": "06:00"}})}}
    two = portrait.his_days([_day("13:00"), _day("14:00")], routine)
    assert not [c for c in two if c["key"].startswith(("place:", "gym:", "sleep"))]
    three = {
        c["key"]: c["text"]
        for c in portrait.his_days([_day("13:00"), _day("14:55"), _day("17:39")], routine)
    }
    assert three["place:GYM"] == "Gym: 3 visits, arriving 13:00 to 17:39, about 1.0 h a visit"
    assert three["gym:plan"] == "His routine says gym at 06:00, but he has gone at 13:00 to 17:39"
    assert three["sleep"].startswith("Sleep: about 6.0 h a night over 3 nights")
    assert three["chats"] == "He chats most with: Angie, Eric, Peggy"


def test_money_and_skipped_classes_come_from_his_events() -> None:
    now = datetime(2026, 11, 4, 9, 0, tzinfo=UTC)
    at = (now - timedelta(days=1)).timestamp() * 1000
    old = (now - timedelta(days=10)).timestamp() * 1000
    events = {
        "data": [
            {
                "at": at,
                "type": "MoneyTransaction",
                "ctx": json.dumps({"direction": "out", "amount": 150}),
            },
            {
                "at": old,
                "type": "MoneyTransaction",
                "ctx": json.dumps({"direction": "out", "amount": 999}),
            },
            {
                "at": at,
                "type": "UserInterventionResponse",
                "ref": "class:COSC 434:2026-11-02",
                "ctx": json.dumps({"response": "skipped"}),
            },
            {
                "at": at,
                "type": "UserInterventionResponse",
                "ref": "class:Game Time:2026-11-02",
                "ctx": json.dumps({"response": "skipped"}),
            },
        ]
    }
    got = {c["key"]: c["text"] for c in portrait.his_events(events, now)}
    assert got["money"] == "M-Pesa in the last 7 days: 150 out, 0 in"
    assert got["skipped"] == "Classes he skipped: COSC 434 on 2026-11-02"


def test_a_date_stands_only_if_the_line_names_it() -> None:
    line = "1st CATs: Commence on 9th November 2026."
    assert portrait.said_in_line("2026-11-09", line)
    assert not portrait.said_in_line("2026-11-19", line)
    assert not portrait.said_in_line("2026-12-09", line)
    assert not portrait.said_in_line("soon", line)
    assert portrait.said_in_line("2026-11-09", "CATs start November 9")


def test_group_dates_past_their_day_are_gone() -> None:
    stored = {
        "dates": [
            {"what": "1st CATs start", "date": "2026-11-09"},
            {"what": "Registration", "date": "2026-10-01"},
        ]
    }
    got = portrait.group_dates(stored, date(2026, 11, 4))
    assert [c["text"] for c in got] == [
        "1st CATs start: Mon 09 Nov, from the class group, not confirmed"
    ]


async def test_a_claim_he_rejects_is_not_said_again(session: AsyncSession) -> None:
    answers = {"study.worries": {"values": ["COSC 435"]}}
    session.add(
        Preference(
            user_id=USER,
            key="phone_memory:answers",
            value={"data": {"skye_questions": {"answers": {"t": "s", "v": json.dumps(answers)}}}},
        )
    )
    await session.commit()
    known = await portrait.claims(session, USER)
    assert len(known) == 1 and "COSC 435" in await portrait.facts(session, USER)
    await portrait.mark_wrong(session, USER, known[0]["id"])
    assert await portrait.claims(session, USER) == []
    assert await portrait.facts(session, USER) == ""


def _task(text: str, **more: Any) -> taskmind.TaskIn:
    return taskmind.TaskIn(text=text, chat="Eric", sender="Eric", **more)


def test_a_task_name_must_come_from_the_message() -> None:
    body = _task("Bro nitumie notes za 435 leo")
    assert taskmind.vouch("Send Eric the 435 notes", body) is None
    assert taskmind.vouch("Send Eric the 464 notes", body) is not None  # a number it made up
    assert taskmind.vouch("Send Peggy the notes", body) is not None  # a name it made up
    assert taskmind.vouch("Call +254 743 125012 today", body) is not None
    assert taskmind.vouch("Open https://example.com now", body) is not None
    assert taskmind.vouch("Send Eric something", body) is not None  # says nothing
    assert taskmind.vouch("Send", body) is not None


def test_an_earlier_line_can_back_a_name() -> None:
    body = _task("Tuma", history=[taskmind.Earlier(sender="Eric", text="The Budget draft is done")])
    assert taskmind.vouch("Send Eric the Budget draft", body) is None


async def test_a_post_to_the_group_that_does_not_name_him_is_no_task(session: AsyncSession) -> None:
    got = await taskmind.read(
        session,
        None,
        USER,
        taskmind.TaskIn(text="Register guys", chat="GDG", group=True),  # type: ignore[arg-type]
    )
    assert got["task"] is False


async def test_a_line_he_answered_is_not_asked_again(session: AsyncSession) -> None:
    at = datetime(2026, 10, 30, tzinfo=UTC)
    await learned.store(
        session,
        USER,
        [
            learned.LabelIn(
                message_id="m", text="Piga 120", chat="A", kind="fyi", accepted=True, at=at
            )
        ],
    )
    got = await taskmind.read(session, None, USER, _task("Piga 120"))  # type: ignore[arg-type]
    assert got["task"] is False
    assert "he said" in got["why"]


async def test_his_renames_are_read_from_the_backup(session: AsyncSession) -> None:
    ctx = json.dumps({"from": "Paste number", "to": "Send Wilis the number"})
    session.add(
        Preference(
            user_id=USER,
            key="phone_memory:events",
            value={
                "data": [{"type": "TaskRenamed", "at": 1, "ctx": ctx}, {"type": "Other", "at": 2}]
            },
        )
    )
    await session.commit()
    assert await taskmind.renames(session, USER) == [("Paste number", "Send Wilis the number")]
