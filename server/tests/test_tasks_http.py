"""The tasks REST surface the phone talks to, and Undo in particular.

The tool-level tests next door cover what Jarvis can do with tasks. These
cover what the *user's thumb* can do, which is a different path: the checkbox
completes immediately and the snackbar has to be able to take it back.
"""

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


def _create(client: TestClient, headers: dict[str, str], title: str) -> str:
    response = client.post("/tasks", headers=headers, json={"title": title})
    assert response.status_code == 200, response.text
    return response.json()["id"]


def test_undo_puts_the_task_back(client: TestClient, headers: dict[str, str]) -> None:
    """The snackbar's Undo has to reach the server, not just the screen."""
    task_id = _create(client, headers, "Email the lecturer")

    assert client.post(f"/tasks/{task_id}/complete", headers=headers).status_code == 200
    assert client.get("/tasks", headers=headers).json() == []

    reopened = client.post(f"/tasks/{task_id}/reopen", headers=headers)
    assert reopened.status_code == 200, reopened.text
    assert reopened.json()["status"] == "pending"

    open_ids = [t["id"] for t in client.get("/tasks", headers=headers).json()]
    assert open_ids == [task_id]


def test_reopen_is_idempotent(client: TestClient, headers: dict[str, str]) -> None:
    """A retry over a flaky link must not fail on the second attempt."""
    task_id = _create(client, headers, "Print the past paper")
    client.post(f"/tasks/{task_id}/complete", headers=headers)

    first = client.post(f"/tasks/{task_id}/reopen", headers=headers)
    second = client.post(f"/tasks/{task_id}/reopen", headers=headers)
    assert first.json() == second.json()


def test_reopen_unknown_task_is_404(client: TestClient, headers: dict[str, str]) -> None:
    assert client.post("/tasks/does-not-exist/reopen", headers=headers).status_code == 404


def test_a_task_keeps_its_due_date(client: TestClient, headers: dict[str, str]) -> None:
    """Repair notes M3 (2026-10-07): "COSC 464 CAT/test Tuesday" lost its Tuesday."""
    response = client.post(
        "/tasks",
        headers=headers,
        json={"title": "COSC 464 CAT", "due_at": "2026-10-13T09:00:00+03:00"},
    )
    assert response.status_code == 200, response.text
    listed = client.get("/tasks", headers=headers).json()
    assert listed[0]["due_at"].startswith("2026-10-13")


def test_a_skipped_task_stays_skipped_through_every_sync(
    client: TestClient, headers: dict[str, str]
) -> None:
    """Repair notes Y: skipped on the phone, it came back as pending on day 8."""
    task_id = _create(client, headers, "Read chapter 4")
    assert client.post(f"/tasks/{task_id}/skip", headers=headers).json()["status"] == "skipped"
    # Again: the same act, not an error.
    assert client.post(f"/tasks/{task_id}/skip", headers=headers).status_code == 200
    assert all(t["id"] != task_id for t in client.get("/tasks", headers=headers).json())
    assert any(
        t["id"] == task_id for t in client.get("/tasks?include_done=true", headers=headers).json()
    )


def test_delete_that_task_is_gone_and_idempotent(
    client: TestClient, headers: dict[str, str]
) -> None:
    """Repair notes M: "delete that task" is gone on the phone and the server."""
    task_id = _create(client, headers, "how to send money to my kcb account")
    assert client.delete(f"/tasks/{task_id}", headers=headers).status_code == 204
    assert client.delete(f"/tasks/{task_id}", headers=headers).status_code == 204
    assert all(
        t["id"] != task_id for t in client.get("/tasks?include_done=true", headers=headers).json()
    )


def test_a_tapped_task_is_edited_however_he_wants(
    client: TestClient, headers: dict[str, str]
) -> None:
    """2026-10-13: "why can't i just tap on the task and modify or edit however i want"."""
    task_id = _create(client, headers, "Email the lecturer")
    r = client.patch(
        f"/tasks/{task_id}",
        headers=headers,
        json={
            "title": "Email Dr Kamau",
            "detail": "due Fri 17:00 · about the CAT",
            "due_at": "2026-10-16T17:00:00+03:00",
        },
    )
    assert r.status_code == 200, r.text
    body = r.json()
    assert body["title"] == "Email Dr Kamau"
    assert body["detail"] == "due Fri 17:00 · about the CAT"
    assert body["due_at"].startswith("2026-10-16")
    # Left out is left alone; a date taken off is gone.
    again = client.patch(f"/tasks/{task_id}", headers=headers, json={"clear_due": True}).json()
    assert again["title"] == "Email Dr Kamau" and again["due_at"] is None
    assert (
        client.patch(f"/tasks/{task_id}", headers=headers, json={"title": "  "}).status_code == 400
    )
    assert client.patch("/tasks/nope", headers=headers, json={"title": "x"}).status_code == 404


def test_the_same_task_twice_in_a_week_is_one_task(
    client: TestClient, headers: dict[str, str]
) -> None:
    """2026-10-20: one event poster heard nine times became nine tasks. The same words again
    are the task already there."""
    first = _create(client, headers, "Prison Visit 🤝 A day to connect")
    again = _create(client, headers, "prison visit — a day to connect!")
    other = _create(client, headers, "Send the 451 notes — Kevin")
    assert again == first
    assert other != first
    titles = [t["title"] for t in client.get("/tasks", headers=headers).json()]
    assert len(titles) == 2


def test_a_phone_create_retried_is_one_task_and_two_real_ones_stay_two(
    client: TestClient, headers: dict[str, str]
) -> None:
    """2026-10-27: a create the outbox retries after a timeout the Dell had committed is the same
    task (its event id), and two tasks he typed with the same words are two tasks."""
    body = {"title": "Buy milk", "event_id": "ev-1"}
    first = client.post("/tasks", json=body, headers=headers).json()["id"]
    retried = client.post("/tasks", json=body, headers=headers).json()["id"]
    second = client.post(
        "/tasks", json={"title": "Buy milk", "event_id": "ev-2"}, headers=headers
    ).json()["id"]
    assert retried == first
    assert second != first
    titles = [t["title"] for t in client.get("/tasks", headers=headers).json()]
    assert titles.count("Buy milk") == 2
