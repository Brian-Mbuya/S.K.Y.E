"""Two drains of one outbox must not make a 500 (2026-09-23).

The phone's worker and its screen both flush the outbox when the link comes
back. Both read "not seen yet", both insert, and the loser hit the unique key —
a 500 the phone reads as "Dell unreachable", so its queue stopped behind it
(259 rows waited on 23 Sep). The endpoints now roll back and read again; the
second read sees the winner's rows as duplicates.
"""

from __future__ import annotations

from collections.abc import AsyncIterator, Iterator
from typing import Any

import pytest
from fastapi.testclient import TestClient
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

import app.context.api as context_api
import app.learning.api as learning_api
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


def _collide_once(real: Any) -> Any:
    """The first call loses the race; the retry goes through the real code."""
    calls = {"n": 0}

    async def wrapper(*args: Any, **kwargs: Any) -> Any:
        calls["n"] += 1
        if calls["n"] == 1:
            raise IntegrityError("INSERT", {}, Exception("duplicate key value"))
        return await real(*args, **kwargs)

    wrapper.calls = calls  # type: ignore[attr-defined]
    return wrapper


def test_a_colliding_context_batch_is_retried_not_a_500(
    client: TestClient, headers: dict[str, str], monkeypatch: pytest.MonkeyPatch
) -> None:
    # Tests run with Full Context Mode off, so the source needs its consent row.
    granted = client.put(
        "/context/consent", headers=headers, json={"source": "device", "enabled": True}
    )
    assert granted.status_code == 200, granted.text
    wrapped = _collide_once(context_api.ingest)
    monkeypatch.setattr(context_api, "ingest", wrapped)
    body = {
        "device_id": "phone",
        "events": [
            {
                "event_id": "e-1",
                "source": "device",
                "type": "battery",
                "occurred_at": "2026-09-23T06:00:00+00:00",
                "features": {"battery_pct": 80, "charging": False},
            }
        ],
    }
    response = client.post("/context/events:batch", headers=headers, json=body)
    assert response.status_code == 200, response.text
    assert wrapped.calls["n"] == 2  # type: ignore[attr-defined]
    # And a true re-send is a duplicate, never a second row or an error.
    again = client.post("/context/events:batch", headers=headers, json=body)
    assert again.status_code == 200
    assert again.json()["duplicates"] == ["e-1"]


def test_a_colliding_decisions_batch_is_retried_not_a_500(
    client: TestClient, headers: dict[str, str], monkeypatch: pytest.MonkeyPatch
) -> None:
    wrapped = _collide_once(learning_api._import_decisions)
    monkeypatch.setattr(learning_api, "_import_decisions", wrapped)
    batch = {
        "decisions": [
            {
                "id": "33333333-3333-3333-3333-333333333333",
                "at": "2026-09-23T01:28:00+03:00",
                "action": "SLEEP_NOW",
                "reasons": ["Bedtime was 22:10 — 198 min ago. Phone down."],
                "spoke": True,
            }
        ]
    }
    response = client.post("/learning/decisions:batch", headers=headers, json=batch)
    assert response.status_code == 200, response.text
    assert response.json() == {"accepted": 1, "updated": 0}
    assert wrapped.calls["n"] == 2  # type: ignore[attr-defined]


def test_message_notifications_labelled_personal_are_stored_as_sensitive(
    client: TestClient, headers: dict[str, str], monkeypatch: pytest.MonkeyPatch
) -> None:
    # Shipped phones label WhatsApp rows "personal"; that used to be refused
    # inside a 200 and silently deleted from the phone's outbox.
    real_ingest = context_api.ingest

    async def full_context(*args: Any, **kwargs: Any) -> Any:
        return await real_ingest(*args, **{**kwargs, "full_context": True})

    monkeypatch.setattr(context_api, "ingest", full_context)
    body = {
        "device_id": "phone",
        "events": [
            {
                "event_id": "n-1",
                "source": "notifications",
                "type": "message",
                "occurred_at": "2026-09-22T14:17:00+00:00",
                "privacy_class": "personal",
                "package": "com.whatsapp",
                "features": {
                    "package": "com.whatsapp",
                    "title": "EB1/CS/23",
                    "text": "Tomorrow classes",
                },
            }
        ],
    }
    response = client.post("/context/events:batch", headers=headers, json=body)
    assert response.status_code == 200, response.text
    assert response.json()["accepted"] == ["n-1"], response.json()


def test_the_phone_brain_snapshot_round_trips(client: TestClient, headers: dict[str, str]) -> None:
    assert client.get("/self/phone", headers=headers).json() == {}
    snapshot = {
        "place": "HOME",
        "alerts": [{"action": "SLEEP_NOW", "at": "01:28"}],
        "version": "0.1.240",
    }
    put = client.put("/self/phone", headers=headers, json=snapshot)
    assert put.status_code == 200, put.text
    got = client.get("/self/phone", headers=headers).json()
    assert got["snapshot"] == snapshot
    assert "received_at" in got
