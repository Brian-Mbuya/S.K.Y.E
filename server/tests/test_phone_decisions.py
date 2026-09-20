"""The phone's decisions become the Dell's log (v5, 2026-09-20)."""

from __future__ import annotations

from collections.abc import AsyncIterator, Iterator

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


def test_phone_decisions_land_once_and_a_dismissal_scores_them(
    client: TestClient, headers: dict[str, str]
) -> None:
    batch = {
        "decisions": [
            {
                "id": "11111111-1111-1111-1111-111111111111",
                "at": "2026-09-20T15:30:00+03:00",
                "action": "CHARGE_NOW",
                "reasons": ["3% and not charging"],
                "spoke": True,
                "urgent": True,
            },
            {
                "id": "22222222-2222-2222-2222-222222222222",
                "at": "2026-09-20T15:45:00+03:00",
                "action": "DO_NOTHING",
                "spoke": False,
                "suppressed_by": "cooldown",
            },
        ]
    }
    first = client.post("/learning/decisions:batch", headers=headers, json=batch)
    assert first.status_code == 200, first.text
    assert first.json() == {"accepted": 2, "updated": 0}

    # A retry over a flaky link records nothing twice.
    again = client.post("/learning/decisions:batch", headers=headers, json=batch)
    assert again.json() == {"accepted": 0, "updated": 0}

    # The response comes later, on the same id.
    batch["decisions"][0]["response"] = "dismissed"
    third = client.post("/learning/decisions:batch", headers=headers, json=batch)
    assert third.json() == {"accepted": 0, "updated": 1}

    log = client.get("/learning/log", headers=headers, params={"day": "2026-09-20"}).json()
    spoken = [row for row in log if row["spoke"]]
    assert [r["action"] for r in spoken] == ["CHARGE_NOW"]
    assert spoken[0]["response"] == "dismissed"
    assert spoken[0]["reward"] is not None
    silent = [row for row in log if not row["spoke"]]
    assert silent[0]["suppressed_by"] == "cooldown"


def test_an_action_the_dell_does_not_know_is_logged_as_silence(
    client: TestClient, headers: dict[str, str]
) -> None:
    response = client.post(
        "/learning/decisions:batch",
        headers=headers,
        json={
            "decisions": [
                {
                    "id": "33333333-3333-3333-3333-333333333333",
                    "at": "2026-09-20T16:00:00+03:00",
                    "action": "MADE_UP",
                    "spoke": True,
                }
            ]
        },
    )
    assert response.json()["accepted"] == 1
    log = client.get("/learning/log", headers=headers, params={"day": "2026-09-20"}).json()
    assert log[0]["action"] == "DO_NOTHING"
