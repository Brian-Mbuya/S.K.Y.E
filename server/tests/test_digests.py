"""Durable reflection (Brief v2, milestone 1): his days queued, read once when the Dell is on.

Done when: with the Dell off for three days, then started, all three days are processed once,
with no duplicates, and the phone has the results to keep.
"""

from __future__ import annotations

from collections.abc import AsyncIterator, Iterator
from datetime import UTC, datetime, timedelta
from typing import Any

import pytest
from fastapi.testclient import TestClient
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app.auth.jwt import mint_token
from app.config import Settings, get_settings
from app.db import Base, get_session
from app.learning import live, reflect
from app.learning.reflect import Digest, Stay, heat_ok, run_backlog
from app.main import app

NOW = datetime(2026, 10, 17, 9, 0, tzinfo=UTC)
USER = "brian"


def _day(n: int) -> dict[str, Any]:
    d = Digest(
        day=f"Day {n}",
        stays=[Stay(place="HILLSIDE", start="16:00", end="17:30", minutes=90, apps={"study": 60})],
        steps=4000 + n,
    )
    return {"digest_id": f"digest:2026-10-{13 + n}", "digest": d.model_dump()}


def _cool() -> dict[str, Any]:
    return {"at": (NOW - timedelta(seconds=20)).isoformat(), "ollama_up": True, "temperature_c": 38}


class Fake:
    """Stands in for the P4: records which days it read."""

    def __init__(self) -> None:
        self.read: list[str] = []
        self.fail = False

    async def __call__(
        self, _s: AsyncSession, _st: Settings, _u: str, d: Digest
    ) -> tuple[str, list[dict[str, str]], str]:
        if self.fail:
            raise RuntimeError("model error")
        self.read.append(d.day)
        return f"You walked {d.steps} steps.", [], "fake-model"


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


async def _run(sessions: Any, fake: Fake, status: Any = _cool) -> list[str]:
    return await run_backlog(
        sessions, get_settings(), USER, status=status, reflector=fake, now=lambda: NOW, settle_s=0
    )


@pytest.mark.asyncio
async def test_three_days_off_then_on_each_day_read_once_and_kept_by_the_phone(
    world: tuple[TestClient, Any, dict[str, str]],
) -> None:
    client, sessions, headers = world
    # The Dell off: the phone's outbox delivers all three when it comes back, one even twice.
    for n in (3, 1, 2, 1):
        r = client.post("/learning/digests", headers=headers, json=_day(n))
        assert r.status_code == 200, r.text
    assert client.post("/learning/digests", headers=headers, json=_day(1)).json() == {
        "stored": True,
        "changed": False,
    }
    fake = Fake()
    assert await _run(sessions, fake) == [
        "digest:2026-10-14",
        "digest:2026-10-15",
        "digest:2026-10-16",
    ]
    assert fake.read == ["Day 1", "Day 2", "Day 3"]  # oldest first
    assert await _run(sessions, fake) == []  # once each
    got = client.get("/learning/reflections", headers=headers).json()
    assert [g["digest_id"] for g in got] == [
        "digest:2026-10-14",
        "digest:2026-10-15",
        "digest:2026-10-16",
    ]
    assert got[0]["summary"] == "You walked 4001 steps." and got[0]["model"] == "fake-model"
    later = client.get(
        "/learning/reflections", headers=headers, params={"since": got[-1]["processed_at"]}
    )
    assert later.json() == []


@pytest.mark.asyncio
async def test_a_changed_day_is_read_again_and_replaces_its_result(
    world: tuple[TestClient, Any, dict[str, str]],
) -> None:
    client, sessions, headers = world
    client.post("/learning/digests", headers=headers, json=_day(1))
    fake = Fake()
    await _run(sessions, fake)
    changed = _day(1)
    changed["digest"]["steps"] = 9999
    assert client.post("/learning/digests", headers=headers, json=changed).json()["changed"]
    await _run(sessions, fake)
    got = client.get("/learning/reflections", headers=headers).json()
    assert len(got) == 1 and got[0]["summary"] == "You walked 9999 steps."


@pytest.mark.asyncio
async def test_a_hot_unwatched_or_failing_card_leaves_the_days_for_next_time(
    world: tuple[TestClient, Any, dict[str, str]],
) -> None:
    client, sessions, headers = world
    for n in (1, 2):
        client.post("/learning/digests", headers=headers, json=_day(n))
    fake = Fake()
    hot = {**_cool(), "temperature_c": 78}
    assert await _run(sessions, fake, status=lambda: hot) == []
    assert await _run(sessions, fake, status=lambda: None) == []
    fake.fail = True
    assert await _run(sessions, fake) == []
    fake.fail = False
    assert len(await _run(sessions, fake)) == 2
    assert client.get("/learning/reflections", headers=headers).json()[0]["day"] == "2026-10-14"


def test_the_heat_check() -> None:
    assert heat_ok(_cool(), NOW)[0]
    assert heat_ok({**_cool(), "temperature_c": 70}, NOW) == (False, "card at 70 C")
    assert not heat_ok({**_cool(), "ollama_up": False}, NOW)[0]
    stale = {**_cool(), "at": (NOW - timedelta(minutes=10)).isoformat()}
    assert heat_ok(stale, NOW) == (False, "guardian status is stale")
    assert not heat_ok(_cool(), NOW, previous_c=30)[0]  # 30 → 38 C while idle: climbing
    assert heat_ok({**_cool(), "temperature_c": 75}, NOW, limit=80)[0]  # mid-run, reading heats it
    assert heat_ok(None, NOW) == (False, "no guardian status")


def test_the_guardian_writes_its_file_with_a_bom(tmp_path: Any) -> None:
    f = tmp_path / "status.json"
    f.write_text('{"ollama_up": true, "temperature_c": 31}', encoding="utf-8-sig")
    assert reflect.read_status(str(f)) == {"ollama_up": True, "temperature_c": 31}
    assert reflect.read_status(str(tmp_path / "none.json")) is None


@pytest.mark.asyncio
async def test_live_requests_go_first() -> None:
    assert not live.busy()
    async with live.live_request():
        assert live.busy()
    assert not live.busy()


def test_a_bad_day_id_is_refused(world: tuple[TestClient, Any, dict[str, str]]) -> None:
    client, _, headers = world
    bad = {**_day(1), "digest_id": "today"}
    assert client.post("/learning/digests", headers=headers, json=bad).status_code == 422
