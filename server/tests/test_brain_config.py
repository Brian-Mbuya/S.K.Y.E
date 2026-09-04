"""Model-role resolution and the Instructor structured-output path."""

from typing import Any

import pytest
from pydantic import BaseModel

from app.brain.model_config import ModelSpec
from app.brain.provider import BrainProvider

_DEFAULT = "gemini/gemini-3.8-flash"
_LITE = "gemini/gemini-3.1-flash-lite"


class _Answer(BaseModel):
    value: int


def test_role_resolves_and_falls_back_to_default() -> None:
    brain = BrainProvider(models={"default": ModelSpec(_DEFAULT), "extraction": ModelSpec(_LITE)})
    assert brain._resolve("extraction").model_string == _LITE
    assert brain._resolve("nonexistent").model_string == _DEFAULT  # falls back to default


async def test_structured_output_routes_through_instructor(monkeypatch: pytest.MonkeyPatch) -> None:
    captured: dict[str, Any] = {}

    class _FakeCompletions:
        async def create(self, **kwargs: Any) -> _Answer:
            captured.update(kwargs)
            return _Answer(value=42)

    class _FakeChat:
        completions = _FakeCompletions()

    class _FakeClient:
        chat = _FakeChat()

    monkeypatch.setattr(
        "app.brain.provider.instructor.from_litellm", lambda *_a, **_k: _FakeClient()
    )

    brain = BrainProvider(models={"default": ModelSpec(_DEFAULT)}, api_key="k")
    result = await brain.reason([{"role": "user", "content": "give me 42"}], response_model=_Answer)

    assert isinstance(result, _Answer)
    assert result.value == 42
    assert captured["model"] == _DEFAULT
    assert captured["response_model"] is _Answer
