"""The console is a window onto the API: a public page that holds no secret."""

from fastapi.testclient import TestClient


def test_the_console_is_served_at_the_root(client: TestClient) -> None:
    response = client.get("/")
    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/html")
    assert "J.A.R.V.I.S." in response.text


def test_the_console_has_a_named_route_too(client: TestClient) -> None:
    assert client.get("/console").status_code == 200


def test_the_page_contains_no_token_and_asks_for_one(client: TestClient) -> None:
    """It is served without auth precisely because it carries nothing."""
    text = client.get("/").text
    assert "Authorise this console" in text
    assert "scripts.mint_token" in text
    assert "eyJ" not in text.replace("eyJhbGciOi…", "")  # only the placeholder shape


def test_the_page_reads_only_endpoints_the_phone_could_call(client: TestClient) -> None:
    text = client.get("/").text
    for path in ("/readyz", "/me", "/self/state", "/planner/today", "/documents", "/jobs", "/chat"):
        assert f'"{path}' in text or f"'{path}" in text or f"`{path}" in text, path


def test_the_api_is_still_authenticated(client: TestClient) -> None:
    assert client.get("/self/state").status_code == 401
