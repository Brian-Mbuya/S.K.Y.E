"""The reminder write path the capture bar needs (ambient pivot, phase 2).

Until now nothing but the model could create a reminder. These cover what the
user's thumb does directly: create, change, cancel — owner-scoped, idempotent
on the phone's event id, and visible in the window the phone fires from.
"""

from collections.abc import AsyncIterator, Iterator
from datetime import UTC, datetime, timedelta

import pytest
from fastapi.testclient import TestClient
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app.auth.jwt import mint_token
from app.config import get_settings
from app.db import Base, get_session
from app.main import app


@pytest.fixture
def client() -> Iterator[TestClient]:
    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )

    async def _session() -> AsyncIterator[AsyncSession]:
        async with engine.begin() as connection:
            await connection.run_sync(Base.metadata.create_all)
        async with async_sessionmaker(engine, expire_on_commit=False)() as session:
            yield session

    previous = app.dependency_overrides.get(get_session)
    app.dependency_overrides[get_session] = _session
    try:
        yield TestClient(app)
    finally:
        if previous is not None:
            app.dependency_overrides[get_session] = previous
        else:
            del app.dependency_overrides[get_session]


@pytest.fixture
def headers() -> dict[str, str]:
    return {"Authorization": f"Bearer {mint_token(get_settings(), subject='brian')}"}


def _tomorrow(hour: int = 14) -> str:
    fire = (datetime.now(UTC) + timedelta(days=1)).replace(
        hour=hour, minute=0, second=0, microsecond=0
    )
    return fire.isoformat()


def test_a_capture_becomes_a_reminder_the_phone_will_fire(
    client: TestClient, headers: dict[str, str]
) -> None:
    response = client.post(
        "/reminders",
        headers=headers,
        json={"text": "Call mum", "fire_at": _tomorrow(19), "event_id": "cap-000001"},
    )
    assert response.status_code == 201, response.text
    body = response.json()
    assert body["active"] is True
    assert body["next_fire_at"] is not None
    assert body["client_event_id"] == "cap-000001"

    listed = client.get("/reminders", headers=headers).json()
    assert [r["text"] for r in listed] == ["Call mum"]

    window = client.get("/reminders/window", headers=headers).json()
    assert any(e["source"]["id"] == body["id"] for e in window["events"])
    # The phone swaps its local alarm for this one by event id, never by words (device audit D2).
    mine = next(e for e in window["events"] if e["source"]["id"] == body["id"])
    assert mine["client_event_id"] == "cap-000001"


def test_a_retried_capture_is_one_reminder(client: TestClient, headers: dict[str, str]) -> None:
    """The outbox retries. A retry that made a second reminder would fire twice."""
    payload = {"text": "Submit lab report", "fire_at": _tomorrow(9), "event_id": "cap-000002"}
    first = client.post("/reminders", headers=headers, json=payload)
    second = client.post("/reminders", headers=headers, json=payload)
    assert first.status_code == 201
    assert second.status_code == 200
    assert second.json()["id"] == first.json()["id"]
    assert len(client.get("/reminders", headers=headers).json()) == 1


def test_a_naive_time_is_read_in_the_given_timezone(
    client: TestClient, headers: dict[str, str]
) -> None:
    response = client.post(
        "/reminders",
        headers=headers,
        json={"text": "Gym", "fire_at": "2030-03-01T06:30:00", "tz": "Africa/Nairobi"},
    )
    assert response.status_code == 201
    # 06:30 Nairobi is 03:30 UTC.
    assert response.json()["next_fire_at"].startswith("2030-03-01T03:30:00")


def test_changing_the_time_moves_the_next_fire(client: TestClient, headers: dict[str, str]) -> None:
    created = client.post(
        "/reminders", headers=headers, json={"text": "Call mum", "fire_at": _tomorrow(19)}
    ).json()
    moved = client.patch(
        f"/reminders/{created['id']}",
        headers=headers,
        json={"text": "Call mum back", "fire_at": _tomorrow(20)},
    )
    assert moved.status_code == 200, moved.text
    assert moved.json()["text"] == "Call mum back"
    assert moved.json()["next_fire_at"] > created["next_fire_at"]


def test_cancelling_keeps_the_row_and_stops_the_fire(
    client: TestClient, headers: dict[str, str]
) -> None:
    created = client.post(
        "/reminders", headers=headers, json={"text": "Pay rent", "fire_at": _tomorrow(8)}
    ).json()
    gone = client.delete(f"/reminders/{created['id']}", headers=headers)
    assert gone.status_code == 200
    assert gone.json()["active"] is False
    assert gone.json()["next_fire_at"] is None
    assert client.get("/reminders", headers=headers).json() == []
    assert len(client.get("/reminders?include_inactive=true", headers=headers).json()) == 1
    window = client.get("/reminders/window", headers=headers).json()
    assert not any(e["source"]["id"] == created["id"] for e in window["events"])


def test_another_user_cannot_touch_it(client: TestClient, headers: dict[str, str]) -> None:
    created = client.post(
        "/reminders", headers=headers, json={"text": "Private", "fire_at": _tomorrow()}
    ).json()
    other = {"Authorization": f"Bearer {mint_token(get_settings(), subject='someone-else')}"}
    assert (
        client.patch(f"/reminders/{created['id']}", headers=other, json={"text": "x"}).status_code
        == 404
    )
    assert client.delete(f"/reminders/{created['id']}", headers=other).status_code == 404
    assert client.get("/reminders", headers=other).json() == []


def test_bad_input_is_refused_not_stored(client: TestClient, headers: dict[str, str]) -> None:
    assert (
        client.post(
            "/reminders", headers=headers, json={"text": "  ", "fire_at": _tomorrow()}
        ).status_code
        == 422
    )
    assert (
        client.post(
            "/reminders", headers=headers, json={"text": "x", "fire_at": "friday 2pm"}
        ).status_code
        == 422
    )
    assert client.get("/reminders", headers=headers).json() == []


def test_writes_require_a_token(client: TestClient) -> None:
    assert client.post("/reminders", json={"text": "x", "fire_at": _tomorrow()}).status_code == 401
