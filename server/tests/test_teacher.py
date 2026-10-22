"""The P4 as the phone model's teacher (15 Oct): readings kept once, checked, wrong ones taught."""

from __future__ import annotations

from collections.abc import AsyncIterator, Iterator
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


def test_a_correction_needs_a_backed_reading_of_another_kind() -> None:
    assert teacher.lesson("fyi", "move", 0.85)
    assert not teacher.lesson("move", "move", 0.85)
    assert not teacher.lesson("fyi", "move", 0.3)  # unbacked: checked() left it at 0.3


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
