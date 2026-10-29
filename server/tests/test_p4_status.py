"""P4 observability (15 Oct brief): one read says why the P4 is or is not reading his days."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta

from app.learning.p4 import ollama, verdict

NOW = datetime(2026, 10, 15, 14, 0, tzinfo=UTC)


def _guardian(age_s: int) -> dict[str, object]:
    return {
        "at": (NOW - timedelta(seconds=age_s)).isoformat(),
        "temperature_c": 31,
        "ollama_up": True,
    }


def test_the_verdict_names_the_first_thing_in_the_way() -> None:
    assert verdict(None, NOW, True, 0) == "no-guardian"
    assert verdict(_guardian(600), NOW, True, 3) == "guardian-stale"
    assert verdict(_guardian(20), NOW, False, 3) == "ollama-down"
    assert verdict(_guardian(20), NOW, True, 3) == "work-waiting"
    assert verdict(_guardian(20), NOW, True, 0) == "idle"
    assert verdict({"at": "not a time"}, NOW, True, 0) == "guardian-stale"


def test_an_unreachable_ollama_is_down_not_an_error_page() -> None:
    out = ollama("http://127.0.0.1:9", timeout=0.2)
    assert out["up"] is False and out["models"] == [] and "error" in out
