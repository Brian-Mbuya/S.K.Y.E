"""The Dell's window (/skye, 2026-11-03): what the P4 did, and his corrections reaching the
lessons the phone fetches and the answers the P4 reads with."""

from __future__ import annotations

from collections.abc import AsyncIterator, Iterator
from datetime import UTC, date, datetime, time, timedelta
from typing import Any

import pytest
from fastapi.testclient import TestClient
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app.auth.jwt import mint_token
from app.config import get_settings
from app.db import Base, get_session
from app.main import app
from app.messages import learned
from app.models import Course, DayDigest, PhoneReading, Preference, Task, TimetableEvent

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


def _reading(
    i: str, text: str, phone: str, p4: str, lesson: bool, user: str = USER
) -> PhoneReading:
    return PhoneReading(
        id=i,
        user_id=user,
        line_id=f"line-{i}",
        conversation="EB1/CS/23",
        is_group=True,
        sender="Mel",
        text=text,
        said_at="2026-11-02T09:00:00+03:00",
        phone_kind=phone,
        checked_at=datetime(2026, 11, 2, 10, 0, tzinfo=UTC),
        teacher_kind=p4,
        teacher_confidence=0.85,
        lesson=lesson,
    )


async def _seed(client: TestClient, headers: dict[str, str], sessions: Any) -> None:
    client.get("/console/feed", headers=headers)  # the in-memory tables are made on first use
    async with sessions() as s:
        s.add(_reading("r1", "COSC 434 moved to 2pm in BSR 302", "fyi", "move", True))
        s.add(_reading("r2", "good morning class", "noise", "noise", False))
        s.add(_reading("r3", "someone else's line", "fyi", "task", True, user="friend"))
        s.add(
            DayDigest(
                id="d1",
                user_id=USER,
                digest_id="dg1",
                day=date(2026, 11, 2),
                payload={},
                processed_at=datetime(2026, 11, 3, 0, 39, tzinfo=UTC),
                result={"summary": "You were home from 17:00 to 21:00.", "proposals": []},
                model="ollama_chat/qwen",
            )
        )
        s.add(Task(user_id=USER, title="Edit the publicity video", status="pending"))
        await s.commit()


def test_the_window_is_served_without_a_token_and_asks_for_one(world: Any) -> None:
    client, _, _ = world
    page = client.get("/skye")
    assert page.status_code == 200
    assert "Authorise this window" in page.text
    assert client.get("/console/feed").status_code == 401


async def test_the_feed_shows_days_and_lessons_and_hides_agreements(world: Any) -> None:
    client, sessions, headers = world
    await _seed(client, headers, sessions)
    items = client.get("/console/feed", headers=headers).json()["items"]
    assert [(i["type"], i["id"]) for i in items] == [("day", "d1"), ("reading", "r1")]
    assert items[0]["text"] == "You were home from 17:00 to 21:00."
    assert items[1]["phone"] == "fyi" and items[1]["p4"] == "move" and not items[1]["his"]
    every = client.get("/console/feed?everything=true", headers=headers).json()["items"]
    assert {i["id"] for i in every} == {"d1", "r1", "r2"}  # never the friend's line


async def test_his_kind_becomes_the_lesson_and_his_answer(world: Any) -> None:
    client, sessions, headers = world
    await _seed(client, headers, sessions)
    got = client.post("/console/readings/r1/kind", headers=headers, json={"kind": "venue"})
    assert got.status_code == 200
    lessons = client.get("/learning/lessons", headers=headers).json()
    assert [(lsn["line_id"], lsn["kind"], lsn["tier"]) for lsn in lessons] == [
        ("line-r1", "venue", "candidate")
    ]
    async with sessions() as s:
        answers = await learned.load(s, USER)
    assert [(a["message_id"], learned.truth(a)) for a in answers] == [("line-r1", "venue")]
    item = next(
        i for i in client.get("/console/feed", headers=headers).json()["items"] if i["id"] == "r1"
    )
    assert item["his"] and item["p4"] == "venue"


async def test_agreeing_with_the_phone_is_still_sent_so_the_old_lesson_is_undone(
    world: Any,
) -> None:
    client, sessions, headers = world
    await _seed(client, headers, sessions)
    client.post("/console/readings/r1/kind", headers=headers, json={"kind": "fyi"})
    lessons = client.get("/learning/lessons", headers=headers).json()
    assert [(lsn["line_id"], lsn["kind"]) for lsn in lessons] == [("line-r1", "fyi")]


async def test_a_fix_needs_a_known_kind_and_his_own_line(world: Any) -> None:
    client, sessions, headers = world
    await _seed(client, headers, sessions)
    assert (
        client.post("/console/readings/r1/kind", headers=headers, json={"kind": "lol"}).status_code
        == 422
    )
    assert (
        client.post("/console/readings/r3/kind", headers=headers, json={"kind": "fyi"}).status_code
        == 404
    )


async def test_a_note_on_a_day_is_shown_and_read_to_skye(world: Any) -> None:
    client, sessions, headers = world
    await _seed(client, headers, sessions)
    note = "I was at church from 17:00, not home"
    assert (
        client.post("/console/days/d1/note", headers=headers, json={"note": note}).json()["note"]
        == note
    )
    day = client.get("/console/feed", headers=headers).json()["items"][0]
    assert day["note"] == note
    facts = client.get("/console/briefing", headers=headers).json()["briefing"]
    assert "Open task: Edit the publicity video" in facts
    assert "You were home from 17:00 to 21:00." in facts
    assert f"Brian's correction about 2026-11-02: {note}" in facts
    client.post("/console/days/d1/note", headers=headers, json={"note": "  "})
    assert client.get("/console/feed", headers=headers).json()["items"][0]["note"] is None


async def test_a_class_is_in_the_facts_only_when_the_group_announced_it(world: Any) -> None:
    client, sessions, headers = world
    await _seed(client, headers, sessions)
    now = datetime.now(UTC) + timedelta(hours=3)
    tomorrow = (now + timedelta(days=1)).date()
    other = tomorrow + timedelta(days=1)
    at = int(datetime.now(UTC).timestamp() * 1000)
    events = [
        {"at": at, "type": "ClassConfirmed", "ref": f"class:COSC 428:{tomorrow}"},
        {"at": at, "type": "ClassState", "ref": f"class:COSC 434:{other}"},
    ]
    async with sessions() as s:
        s.add(Course(id="c428", user_id=USER, code="COSC 428", title="OS Design", semester="1"))
        s.add(Course(id="c434", user_id=USER, code="COSC 434", title="AI", semester="1"))
        for cid, day in (("c428", tomorrow), ("c434", other)):
            s.add(
                TimetableEvent(
                    user_id=USER,
                    course_id=cid,
                    weekday=day.weekday(),
                    start_time=time(10, 0),
                    end_time=time(13, 0),
                    venue="SRP B01C",
                )
            )
        await s.commit()
    empty = client.get("/console/briefing", headers=headers).json()
    assert "No class has been announced" in empty["briefing"]
    assert "Class announced" not in empty["briefing"] and empty["next"] == ""
    async with sessions() as s:
        s.add(
            Preference(
                user_id=USER,
                key="phone_memory:events",
                value={"saved_at": "2026-11-04T00:00:00+00:00", "data": events},
            )
        )
        await s.commit()
    got = client.get("/console/briefing", headers=headers).json()
    assert f"COSC 428 OS Design on {tomorrow:%a %d %b} 10:00-13:00 at SRP B01C" in got["briefing"]
    assert "Class announced in the class group: COSC 434" not in got["briefing"]
    assert got["next"] == f"COSC 428, {tomorrow:%a %d %b} 10:00"


async def test_the_class_groups_latest_lines_are_in_the_facts_as_said(world: Any) -> None:
    client, sessions, headers = world
    await _seed(client, headers, sessions)
    said = (datetime.now(UTC) - timedelta(hours=2)).isoformat()
    stale = (datetime.now(UTC) - timedelta(days=4)).isoformat()
    async with sessions() as s:
        fresh = _reading("g1", "Cosc 435\n  on meet at 2", "fyi", "confirm", False)
        fresh.said_at = said
        old = _reading("g2", "last week's line", "fyi", "fyi", False)
        old.said_at = stale
        s.add_all([fresh, old])
        await s.commit()
    facts = client.get("/console/briefing", headers=headers).json()["briefing"]
    assert "Cosc 435 on meet at 2" in facts
    assert "last week's line" not in facts


async def test_a_login_posted_in_the_group_is_left_out_of_the_facts(world: Any) -> None:
    client, sessions, headers = world
    await _seed(client, headers, sessions)
    said = (datetime.now(UTC) - timedelta(hours=2)).isoformat()
    async with sessions() as s:
        for i, text in enumerate(("Password ni hunter2", "Use this PIN 1234", "Cosc 435 at 2")):
            line = _reading(f"p{i}", text, "fyi", "fyi", False)
            line.said_at = said
            s.add(line)
        await s.commit()
    facts = client.get("/console/briefing", headers=headers).json()["briefing"]
    assert "hunter2" not in facts and "1234" not in facts
    assert "Cosc 435 at 2" in facts
