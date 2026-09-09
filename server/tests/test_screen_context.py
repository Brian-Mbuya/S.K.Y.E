"""Screen context: identifiers in, nothing else.

Jarvis is reachable from inside a unit, a question, a planner block, so "why is
this wrong?" has to resolve against what is on screen. The risk that comes with
that is the prompt quietly growing to hold whatever the client felt like
sending, so the boundary is tested rather than documented.
"""

from __future__ import annotations

import json

import pytest
from pydantic import ValidationError

from app.screen_context import ScreenContext, screen_context_line


def test_identifiers_survive() -> None:
    line = screen_context_line(
        ScreenContext(
            screen="question",
            unit_id="u1",
            unit_code="COSC 464",
            question_id="q3",
        )
    )
    payload = json.loads(line.split(": ", 1)[1])
    assert payload == {
        "screen": "question",
        "unit_id": "u1",
        "unit_code": "COSC 464",
        "question_id": "q3",
    }


def test_an_unknown_field_is_refused_whole_rather_than_stripped() -> None:
    """The 7D rule, applied to the prompt.

    Stripping the offending key would teach the client that sending it is fine,
    and the one time the stripper has a gap the content is in a prompt for ever.
    """
    with pytest.raises(ValidationError):
        ScreenContext(screen="question", question_text="Explain RSA key exchange.")


def test_an_id_field_cannot_smuggle_a_paragraph() -> None:
    with pytest.raises(ValidationError):
        ScreenContext(screen="question", question_id="x" * 400)


def test_no_context_produces_no_line() -> None:
    """Absent, not empty. A null screen invites reasoning about why it is null."""
    assert screen_context_line(None) == ""


def test_nulls_are_dropped_rather_than_sent() -> None:
    line = screen_context_line(ScreenContext(screen="today"))
    assert json.loads(line.split(": ", 1)[1]) == {"screen": "today"}


def test_the_chat_request_accepts_it() -> None:
    from app.chat import ChatRequest

    request = ChatRequest(
        message="why is this wrong?",
        attachment_ids=[],
        screen_context=ScreenContext(screen="question", question_id="q3"),
    )
    assert request.screen_context is not None
    assert request.screen_context.question_id == "q3"
