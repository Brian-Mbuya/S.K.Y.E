"""M0 auth tests: /health is public, /me requires a valid token."""

from fastapi.testclient import TestClient


def test_health_is_public(client: TestClient) -> None:
    response = client.get("/health")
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
