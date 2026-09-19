"""Readiness checks: `/healthz` is dependency-free, `/readyz` reports per subsystem.

The split matters operationally. A dead API key or a retired model ID must
degrade Jarvis to deterministic answers, not make Docker restart-loop a
container that is still answering timetable questions correctly.
"""

import httpx
import pytest
from fastapi.testclient import TestClient

from app.brain import model_check
from app.brain.model_config import ModelSpec

_FAKE_MODELS = {
    "default": ModelSpec("vendor/famous-4.0-flash"),
    "cheap": ModelSpec("vendor/famous-4.0-lite"),
}

# Self-hosted rows name their endpoint in params (ADR 0011); that is what makes
# them self-hosted, not anything about the model string.
_LOCAL = {"api_base": "http://localhost:11434"}
_ALL_LOCAL = {
    "default": ModelSpec("local_chat/small-1.7b", _LOCAL),
    "extraction": ModelSpec("local_chat/small-1.7b", _LOCAL),
}
_MIXED = {
    "default": ModelSpec("vendor/famous-4.0-flash"),
    "extraction": ModelSpec("local_chat/small-1.7b", _LOCAL),
}


@pytest.fixture(autouse=True)
def _offline(monkeypatch) -> None:
    """Keep the suite hermetic: no test may reach the provider's list endpoint.

    Tests that care about a *successful* lookup patch this again themselves.
    """
    model_check.reset_cache()

    async def refuse(_key: str) -> frozenset[str]:
        raise httpx.ConnectError("no network in tests")

    monkeypatch.setattr(model_check, "available_models", refuse)


def test_healthz_has_no_dependencies(client: TestClient) -> None:
    response = client.get("/healthz")
    assert response.status_code == 200
    assert response.json()["status"] == "ok"


def test_readyz_reports_each_subsystem(client: TestClient) -> None:
    body = client.get("/readyz").json()

    assert body["checks"]["database"]["ok"] is True
    assert body["checks"]["model_config"]["ok"] is True
    assert "default" in body["checks"]["model_config"]["roles"]
    assert "embeddings" in body["checks"]


def test_readyz_is_degraded_not_down_when_the_provider_is_unreachable(
    client: TestClient,
) -> None:
    response = client.get("/readyz")

    # No network in the suite, so the model-id check cannot pass...
    assert response.json()["checks"]["model_ids"]["ok"] is False
    # ...but the service still answers, because the database is fine.
    assert response.status_code == 200
    assert response.json()["status"] == "degraded"


async def test_verify_model_ids_needs_an_api_key() -> None:
    ok, detail = await model_check.verify_model_ids(_FAKE_MODELS, None)
    assert ok is False
    assert "api key" in detail.lower()


async def test_verify_model_ids_accepts_ids_the_provider_serves(monkeypatch) -> None:
    async def fake_list(_key: str) -> frozenset[str]:
        return frozenset({"famous-4.0-flash", "famous-4.0-lite"})

    monkeypatch.setattr(model_check, "available_models", fake_list)
    ok, detail = await model_check.verify_model_ids(_FAKE_MODELS, "key")
    assert ok is True
    assert "2 role(s)" in detail


async def test_verify_model_ids_names_the_dead_id_and_suggests_live_ones(monkeypatch) -> None:
    async def fake_list(_key: str) -> frozenset[str]:
        return frozenset({"famous-4.1-flash", "famous-4.0-lite", "other-1.0"})

    monkeypatch.setattr(model_check, "available_models", fake_list)
    ok, detail = await model_check.verify_model_ids(_FAKE_MODELS, "key")

    assert ok is False
    # Names the offending role and its dead id...
    assert "default=" in detail
    assert "famous-4.0-flash" in detail
    # ...and suggests same-family replacements, not an unrelated model.
    assert "famous-4.1-flash" in detail
    assert "other-1.0" not in detail


async def test_verify_model_ids_survives_a_provider_outage(monkeypatch) -> None:
    async def boom(_key: str) -> frozenset[str]:
        raise httpx.ConnectError("dns failure")

    monkeypatch.setattr(model_check, "available_models", boom)
    ok, detail = await model_check.verify_model_ids(_FAKE_MODELS, "key")

    assert ok is False
    assert "ConnectError" in detail


async def test_self_hosted_roles_are_verified_at_their_own_endpoint_without_a_key(
    monkeypatch,
) -> None:
    async def fake_tags(_base: str) -> frozenset[str]:
        return frozenset({"small-1.7b"})

    monkeypatch.setattr(model_check, "local_models", fake_tags)
    ok, detail = await model_check.verify_model_ids(_ALL_LOCAL, None)
    assert ok is True
    assert "2 role(s)" in detail


async def test_a_tag_pulled_without_a_version_is_listed_as_latest(monkeypatch) -> None:
    async def fake_tags(_base: str) -> frozenset[str]:
        return frozenset({"small-1.7b:latest"})

    monkeypatch.setattr(model_check, "local_models", fake_tags)
    ok, _ = await model_check.verify_model_ids(_ALL_LOCAL, None)
    assert ok is True


async def test_a_stopped_local_server_is_reported_not_fatal(monkeypatch) -> None:
    async def down(_base: str) -> frozenset[str]:
        raise httpx.ConnectError("connection refused")

    monkeypatch.setattr(model_check, "local_models", down)
    ok, detail = await model_check.verify_model_ids(_ALL_LOCAL, None)
    assert ok is False
    assert "could not reach http://localhost:11434" in detail
    assert "ConnectError" in detail


async def test_a_tag_the_local_server_lacks_is_named_with_what_it_has(monkeypatch) -> None:
    async def fake_tags(_base: str) -> frozenset[str]:
        return frozenset({"other:latest"})

    monkeypatch.setattr(model_check, "local_models", fake_tags)
    ok, detail = await model_check.verify_model_ids(_ALL_LOCAL, None)
    assert ok is False
    assert "default='local_chat/small-1.7b'" in detail
    assert "other:latest" in detail


async def test_mixed_rows_need_the_key_only_for_the_hosted_ones(monkeypatch) -> None:
    async def fake_tags(_base: str) -> frozenset[str]:
        return frozenset({"small-1.7b"})

    monkeypatch.setattr(model_check, "local_models", fake_tags)
    ok, detail = await model_check.verify_model_ids(_MIXED, None)
    assert ok is False
    assert "hosted role(s): default" in detail
    # The local role is fine and is not blamed for the missing key.
    assert "extraction" not in detail


def test_the_hash_embedder_never_reports_ready(client: TestClient) -> None:
    """Serving retrieval on pseudo-embeddings returns arbitrary neighbours with
    full confidence — the exact failure the citation rule exists to prevent."""
    from app.config import get_settings

    settings = get_settings()
    original = settings.embedding_provider
    settings.embedding_provider = "hash"
    try:
        body = client.get("/readyz").json()
        assert body["checks"]["embeddings"]["ok"] is False
        assert "stub" in body["checks"]["embeddings"]["detail"]
        assert body["status"] == "degraded"
    finally:
        settings.embedding_provider = original
