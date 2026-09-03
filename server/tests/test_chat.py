"""M1 chat tests. LiteLLM is mocked — no real API calls in CI."""

from types import SimpleNamespace
from typing import Any

import pytest
from fastapi.testclient import TestClient

from app.auth.jwt import mint_token
from app.brain.router import (
    DEFAULT_MODEL,
    ESCALATION_MODEL,
    LOCAL_MODEL,
    RoutingContext,
    pick_model,
)
from app.config import Settings, get_settings
from app.main import app


def test_chat_requires_auth(client: TestClient) -> None:
    response = client.post("/chat", json={"message": "hi"})
    assert response.status_code == 401


def test_router_defaults_to_flash_lite() -> None:
    assert pick_model(RoutingContext()) == DEFAULT_MODEL


def test_router_escalates_on_flag() -> None:
    assert pick_model(RoutingContext(needs_escalation=True)) == ESCALATION_MODEL


def test_router_local_only_when_enabled() -> None:
    ctx = RoutingContext(cloud_unreachable=True)
    assert pick_model(ctx, local_fallback_enabled=False) == DEFAULT_MODEL
    assert pick_model(ctx, local_fallback_enabled=True) == LOCAL_MODEL


def _fake_response() -> Any:
    message = SimpleNamespace(content="Hello from a mocked brain.", tool_calls=None)
    usage = SimpleNamespace(prompt_tokens=5, completion_tokens=4, total_tokens=9)
    return SimpleNamespace(
        choices=[SimpleNamespace(message=message)], usage=usage, model=DEFAULT_MODEL
    )


def test_chat_returns_reply(client: TestClient, monkeypatch: pytest.MonkeyPatch) -> None:
    async def fake_acompletion(*_args: Any, **_kwargs: Any) -> Any:
        return _fake_response()

    monkeypatch.setattr("app.brain.provider.litellm.acompletion", fake_acompletion)

    token = mint_token(get_settings())
    response = client.post(
        "/chat",
        headers={"Authorization": f"Bearer {token}"},
        json={"message": "hi"},
    )
    assert response.status_code == 200
    body = response.json()
    assert body["reply"] == "Hello from a mocked brain."
    assert body["model"] == DEFAULT_MODEL
    assert body["conversation_id"]


def test_chat_without_gemini_key_returns_503(client: TestClient) -> None:
    def keyless_settings() -> Settings:
        return get_settings().model_copy(update={"gemini_api_key": None})

    app.dependency_overrides[get_settings] = keyless_settings
    try:
        token = mint_token(get_settings())
        response = client.post(
            "/chat",
            headers={"Authorization": f"Bearer {token}"},
            json={"message": "hi"},
        )
        assert response.status_code == 503
    finally:
        app.dependency_overrides.pop(get_settings, None)


def test_chat_maps_provider_failure_to_502(
    client: TestClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    async def boom(*_args: Any, **_kwargs: Any) -> Any:
        raise RuntimeError("provider exploded")

    monkeypatch.setattr("app.brain.provider.litellm.acompletion", boom)

    token = mint_token(get_settings())
    response = client.post(
        "/chat",
        headers={"Authorization": f"Bearer {token}"},
        json={"message": "hi"},
    )
    assert response.status_code == 502
