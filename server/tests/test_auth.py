"""M0 auth tests: /healthz is public, /me requires a valid self-issued token."""

from fastapi.testclient import TestClient

from app.auth.jwt import mint_token
from app.config import get_settings


def test_healthz_is_public(client: TestClient) -> None:
    response = client.get("/healthz")
    assert response.status_code == 200
    body = response.json()
    assert body["status"] == "ok"
    assert "version" in body


def test_me_rejects_missing_token(client: TestClient) -> None:
    response = client.get("/me")
    assert response.status_code == 401


def test_me_rejects_bad_token(client: TestClient) -> None:
    response = client.get("/me", headers={"Authorization": "Bearer garbage-token"})
    assert response.status_code == 401


def test_me_accepts_valid_token(client: TestClient) -> None:
    settings = get_settings()
    token = mint_token(settings)
    response = client.get("/me", headers={"Authorization": f"Bearer {token}"})
    assert response.status_code == 200
    assert response.json()["user_id"] == settings.jarvis_user_id
