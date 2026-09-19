"""Whether a role can run is decided by where its row points, not by the key.

ADR 0011 made "local" a fact about the model row: a row with ``api_base`` in
its params is served on this machine. Before this, every endpoint that needed
the brain checked for the hosted key instead — so a server whose every role ran
locally still refused to chat.
"""

from app.brain.model_config import ModelSpec, resolve, unavailable_reason
from app.config import Settings

_LOCAL = {"api_base": "http://localhost:11434"}
_ALL_LOCAL = {
    "default": ModelSpec("local_chat/small-1.7b", _LOCAL),
    "extraction": ModelSpec("local_chat/small-1.7b", _LOCAL),
}
_MIXED = {
    "default": ModelSpec("vendor/famous-4.0-flash"),
    "extraction": ModelSpec("local_chat/small-1.7b", _LOCAL),
}


def _settings(**overrides: object) -> Settings:
    base: dict[str, object] = {"jarvis_jwt_secret": "test-secret", "database_url": "sqlite://"}
    return Settings(**{**base, **overrides})  # type: ignore[arg-type]


def test_a_row_is_self_hosted_when_it_names_its_endpoint() -> None:
    assert ModelSpec("local_chat/small-1.7b", _LOCAL).self_hosted is True
    assert ModelSpec("vendor/famous-4.0-flash").self_hosted is False
    # An empty api_base is not an endpoint.
    assert ModelSpec("vendor/famous-4.0-flash", {"api_base": ""}).self_hosted is False


def test_a_self_hosted_default_runs_with_no_key_at_all() -> None:
    settings = _settings(gemini_api_key=None)
    assert unavailable_reason(_ALL_LOCAL, settings) is None
    assert unavailable_reason(_ALL_LOCAL, settings, role="extraction") is None


def test_a_hosted_role_without_a_key_names_the_role_and_the_fix() -> None:
    settings = _settings(gemini_api_key=None)
    reason = unavailable_reason(_MIXED, settings)
    assert reason is not None
    assert "'default'" in reason
    assert "GEMINI_API_KEY" in reason
    assert "ADR 0011" in reason
    # The local role beside it is unaffected.
    assert unavailable_reason(_MIXED, settings, role="extraction") is None


def test_a_key_makes_a_hosted_role_available() -> None:
    assert unavailable_reason(_MIXED, _settings(gemini_api_key="key")) is None


def test_a_role_with_no_row_is_judged_by_the_default_it_falls_back_to() -> None:
    settings = _settings(gemini_api_key=None)
    assert resolve(_ALL_LOCAL, "cheap") is _ALL_LOCAL["default"]
    assert unavailable_reason(_ALL_LOCAL, settings, role="cheap") is None
    assert unavailable_reason(_MIXED, settings, role="cheap") is not None
