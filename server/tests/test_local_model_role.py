"""Running a role on a local model, decided by configuration rather than code.

Gemini is charged per call and memory extraction runs after *every* turn, with
nobody waiting on it. That is the call worth moving to hardware Brian already
owns; the interactive one is not, because a 4B model on this CPU answers at
under 4 tokens a second.
"""

from __future__ import annotations

import instructor
import pytest

from app.brain.provider import _split_instructor_mode


def test_a_hosted_role_carries_no_mode_and_is_left_alone() -> None:
    params, mode = _split_instructor_mode({"temperature": 0.2})
    assert mode is None
    assert params == {"temperature": 0.2}


def test_the_mode_is_removed_before_litellm_sees_it() -> None:
    """LiteLLM rejects unknown arguments, so this must not be passed on."""
    params, mode = _split_instructor_mode(
        {"instructor_mode": "json_mode", "api_base": "http://host.docker.internal:11434"}
    )
    assert mode is instructor.Mode.JSON
    assert "instructor_mode" not in params
    assert params == {"api_base": "http://host.docker.internal:11434"}


@pytest.mark.parametrize("written", ["json_mode", "JSON", "json"])
def test_either_spelling_of_the_mode_works(written: str) -> None:
    """The enum's value and its member name differ; config uses whichever the
    author saw first, and both should mean the same thing."""
    _, mode = _split_instructor_mode({"instructor_mode": written})
    assert mode is instructor.Mode.JSON


def test_a_typo_falls_back_instead_of_taking_structured_output_down() -> None:
    """A bad config line must not break every hosted model as well."""
    params, mode = _split_instructor_mode({"instructor_mode": "jsonn", "timeout": 30})
    assert mode is None
    assert params == {"timeout": 30}


def test_the_original_params_are_not_mutated() -> None:
    """The spec is shared; popping from it in place would break the next call."""
    original = {"instructor_mode": "json_mode", "timeout": 180}
    _split_instructor_mode(original)
    assert original["instructor_mode"] == "json_mode"
