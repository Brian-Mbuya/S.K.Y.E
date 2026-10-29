"""The P4 as the phone model's teacher (15 Oct): readings kept once, checked, wrong ones taught."""

from __future__ import annotations

from collections.abc import AsyncIterator, Iterator
from datetime import UTC, datetime, time
from typing import Any

import pytest
from fastapi.testclient import TestClient
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app.auth.jwt import mint_token
from app.config import get_settings
from app.db import Base, get_session
from app.learning import teacher
from app.main import app
from app.models import ContextEvent, Course, TimetableEvent

USER = "brian"


@pytest.fixture
def world() -> Iterator[tuple[TestClient, Any, dict[str, str]]]:
    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )
    sessions = async_sessionmaker(engine, expire_on_commit=False)
    made = False

    async def _session() -> AsyncIterator[AsyncSession]:
        nonlocal made
        if not made:
            async with engine.begin() as c:
                await c.run_sync(Base.metadata.create_all)
            made = True
        async with sessions() as s:
            yield s

    previous = app.dependency_overrides.get(get_session)
    app.dependency_overrides[get_session] = _session
    headers = {"Authorization": f"Bearer {mint_token(get_settings(), subject=USER)}"}
    try:
        yield TestClient(app), sessions, headers
    finally:
        if previous is not None:
            app.dependency_overrides[get_session] = previous
        else:
            del app.dependency_overrides[get_session]


def _line(i: str, text: str, kind: str) -> dict[str, Any]:
    return {
        "line_id": i,
        "conversation": "EB1/CS/23",
        "group": True,
        "sender": "Mel",
        "text": text,
        "at": "2026-10-15T09:00:00+03:00",
        "kind": kind,
    }


async def _his_week(client: TestClient, headers: dict[str, str], sessions: Any) -> None:
    """COSC 428 on Thursdays 14:00-16:00: enough for the P4 to check a class reading."""
    client.get("/learning/lessons", headers=headers)  # the in-memory tables are made on first use
    async with sessions() as s:
        s.add(Course(id="c428", user_id=USER, code="COSC 428", title="OS Design", semester="1"))
        s.add(
            TimetableEvent(
                user_id=USER,
                course_id="c428",
                weekday=3,
                start_time=time(14, 0),
                end_time=time(16, 0),
                venue="BSR 302",
            )
        )
        await s.commit()


def test_a_correction_needs_a_backed_reading_of_another_kind() -> None:
    assert teacher.lesson("fyi", "move", 0.85)
    assert not teacher.lesson("move", "move", 0.85)
    assert not teacher.lesson("fyi", "move", 0.3)  # unbacked: checked() left it at 0.3


def test_a_class_reading_the_p4_could_not_check_is_no_lesson() -> None:
    # No units or timetable: checked() turns a class change it can't place into fyi, so the
    # P4 "correcting" the phone's move to fyi is a guess, not a lesson (22 Oct review).
    assert not teacher.lesson("move", "fyi", 0.9, knows_his_week=False)
    assert not teacher.lesson("fyi", "cancel", 0.9, knows_his_week=False)
    assert teacher.lesson("noise", "task", 0.9, knows_his_week=False)
    assert teacher.lesson("move", "fyi", 0.9, knows_his_week=True)


def test_the_p4_is_a_candidate_only_when_its_checks_back_it_firmly() -> None:
    # Teacher v2 (roadmap M5): gold is his own answer, never the P4's.
    assert teacher.tier(0.85) == "candidate"
    assert teacher.tier(0.45) == "silver"
    assert teacher.tier(None) == "silver"


@pytest.mark.asyncio
async def test_readings_are_kept_once_checked_and_wrong_ones_become_lessons(
    world: tuple[TestClient, Any, dict[str, str]], monkeypatch: pytest.MonkeyPatch
) -> None:
    client, sessions, headers = world
    await _his_week(client, headers, sessions)
    body = [
        _line("m1", "COSC 428 moved to 2pm today", "fyi"),
        _line("m2", "Good morning all", "noise"),
    ]
    assert client.post("/learning/phone-readings", headers=headers, json=body).json() == {
        "stored": 2
    }
    assert client.post("/learning/phone-readings", headers=headers, json=body).json() == {
        "stored": 0
    }

    async def fake_understand(_s: Any, _st: Any, _u: str, b: Any) -> dict[str, Any]:
        return (
            {"kind": "move", "confidence": 0.85}
            if "moved" in b.text
            else {"kind": "noise", "confidence": 0.9}
        )

    monkeypatch.setattr(teacher, "understand", fake_understand)
    async with sessions() as s:
        assert await teacher.teach(s, get_settings(), USER) == 2
        assert await teacher.teach(s, get_settings(), USER) == 0  # once each
    got = client.get("/learning/lessons", headers=headers).json()
    assert [(g["line_id"], g["phone_kind"], g["kind"], g["tier"]) for g in got] == [
        ("m1", "fyi", "move", "candidate")
    ]
    later = client.get(
        "/learning/lessons", headers=headers, params={"since": got[0]["checked_at"]}
    ).json()
    assert later == []


@pytest.mark.asyncio
async def test_a_skipped_reading_waits_for_the_next_tick(
    world: tuple[TestClient, Any, dict[str, str]], monkeypatch: pytest.MonkeyPatch
) -> None:
    client, sessions, headers = world
    client.post(
        "/learning/phone-readings",
        headers=headers,
        json=[_line("m1", "COSC 428 moved to 2pm", "fyi")],
    )

    async def off(*_a: Any) -> dict[str, Any]:
        return {"kind": "fyi", "skipped": "no model configured"}

    monkeypatch.setattr(teacher, "understand", off)
    async with sessions() as s:
        assert await teacher.teach(s, get_settings(), USER) == 0
    assert client.get("/learning/lessons", headers=headers).json() == []


@pytest.mark.asyncio
async def test_the_p4_reads_a_line_as_it_was_said(
    world: tuple[TestClient, Any, dict[str, str]], monkeypatch: pytest.MonkeyPatch
) -> None:
    """Checked a day late, "tomorrow" is still the day after it was said; the chat's lines before
    it, his units and his timetable go with it (22 Oct review: the teacher had none of them)."""
    client, sessions, headers = world
    await _his_week(client, headers, sessions)
    async with sessions() as s:
        for i, (text, hour) in enumerate([("428 iko kesho?", 7), ("Good morning", 8)]):
            s.add(
                ContextEvent(
                    user_id=USER,
                    event_id=f"n{i}",
                    source="notifications",
                    type="notification_posted",
                    occurred_at=datetime(2026, 10, 15, hour - 3, 0, tzinfo=UTC),
                    features={"package": "com.whatsapp", "title": "EB1/CS/23: Mel", "text": text},
                )
            )
        s.add(
            ContextEvent(
                user_id=USER,
                event_id="other",
                source="notifications",
                type="notification_posted",
                occurred_at=datetime(2026, 10, 15, 5, 30, tzinfo=UTC),
                features={"package": "com.whatsapp", "title": "Mum", "text": "Umekula?"},
            )
        )
        await s.commit()
    client.post(
        "/learning/phone-readings",
        headers=headers,
        json=[_line("m1", "Tomorrow's class moved to 4pm", "move")],
    )
    seen: list[Any] = []

    async def spy(_s: Any, _st: Any, _u: str, b: Any) -> dict[str, Any]:
        seen.append(b)
        return {"kind": "move", "confidence": 0.85}

    monkeypatch.setattr(teacher, "understand", spy)
    async with sessions() as s:
        assert await teacher.teach(s, get_settings(), USER) == 1
    (b,) = seen
    assert datetime.fromisoformat(b.now) == datetime.fromisoformat("2026-10-15T09:00:00+03:00")
    assert [h.text for h in b.history] == ["428 iko kesho?", "Good morning"]
    assert b.units == ["COSC 428"]
    assert [(t.code, t.weekday, t.start, t.end) for t in b.timetable] == [
        ("COSC 428", 3, "14:00", "16:00")
    ]


@pytest.mark.asyncio
async def test_without_his_week_a_class_disagreement_teaches_nothing(
    world: tuple[TestClient, Any, dict[str, str]], monkeypatch: pytest.MonkeyPatch
) -> None:
    client, sessions, headers = world
    client.post(
        "/learning/phone-readings",
        headers=headers,
        json=[_line("m1", "COSC 428 moved to 2pm today", "move")],
    )

    async def fyi(*_a: Any) -> dict[str, Any]:
        return {"kind": "fyi", "confidence": 0.9}

    monkeypatch.setattr(teacher, "understand", fyi)
    async with sessions() as s:
        assert await teacher.teach(s, get_settings(), USER) == 1
    assert client.get("/learning/lessons", headers=headers).json() == []
