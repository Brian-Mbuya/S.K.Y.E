"""Tests for the dependency-free M0 web interface."""

from fastapi.testclient import TestClient


def test_interface_is_served(client: TestClient) -> None:
    response = client.get("/")
    assert response.status_code == 200
    assert "Ready when" in response.text
    assert "PRIVATE ASSISTANT" in response.text
    assert "Bearer" not in response.text
    assert "Supabase" not in response.text
    assert response.headers["content-type"].startswith("text/html")


def test_interface_assets_are_served(client: TestClient) -> None:
    stylesheet = client.get("/static/styles.css")
    script = client.get("/static/app.js")

    assert stylesheet.status_code == 200
    assert "--canvas" in stylesheet.text
    assert script.status_code == 200
    assert 'fetch("/health"' in script.text
    assert "Authorization" not in script.text
