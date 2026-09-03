"""Device registration endpoint."""

from fastapi.testclient import TestClient

from app.auth.jwt import mint_token
from app.config import get_settings


def _auth() -> dict[str, str]:
    return {"Authorization": f"Bearer {mint_token(get_settings())}"}


def test_register_requires_auth(client: TestClient) -> None:
    response = client.post("/devices/register", json={"fcm_token": "abc"})
    assert response.status_code == 401


def test_register_device(client: TestClient) -> None:
    response = client.post(
        "/devices/register", headers=_auth(), json={"fcm_token": "device-token-1"}
    )
    assert response.status_code == 200
    assert response.json()["device_id"]


def test_register_is_idempotent_by_token(client: TestClient) -> None:
    first = client.post("/devices/register", headers=_auth(), json={"fcm_token": "device-token-2"})
    second = client.post("/devices/register", headers=_auth(), json={"fcm_token": "device-token-2"})
    assert first.json()["device_id"] == second.json()["device_id"]  # upsert, not a new row
