"""The P4 writes the briefs (22 Oct): Python vouches for every number, or there is no P4 brief."""

from __future__ import annotations

from typing import Any

import pytest

from app import briefs
from app.config import get_settings

FACTS = ["2 classes today: COSC 428 at 9:00 in BSR 302, then COSC 434 at 14:00.", "KSh 159 left."]
ADVICE = [
    "15:00 Walk 30 min, your free hour after class",
    "Library 16:00-18:00 for COSC 435 CAT Mon",
]


def test_a_brief_says_only_numbers_it_was_given() -> None:
    ok = (
        "Two classes, sir: COSC 428 at 9:00 in BSR 302 and COSC 434 at 14:00, with KSh 159 "
        "left. A 15:00 walk would suit you, and the library from 16:00-18:00 for the 435 CAT."
    )
    assert briefs.vouched(ok.replace("Two", "2"), FACTS, ADVICE) is None
    made_up = ok.replace("14:00", "15:30")
    assert "said what it was not given" in (briefs.vouched(made_up, FACTS, ADVICE) or "")
    lost = "COSC 428 at 9:00 in BSR 302, then a walk at 15:00. KSh 159 left."
    assert "dropped a fact" in (briefs.vouched(lost, FACTS, ADVICE) or "")
    # A weekly brief may leave a number out; never invent one.
    assert briefs.vouched(lost, FACTS, ADVICE, keep_all=False) is None


def test_the_brief_is_one_paragraph_without_a_greeting() -> None:
    assert (
        briefs.tidy("Good morning, sir. **Two** classes\ntoday.", "morning") == "Two classes today."
    )


class _Out:
    def __init__(self, text: str) -> None:
        self.text = text


class _Brain:
    def __init__(self, texts: list[str]) -> None:
        self.texts = texts
        self.calls = 0

    async def reason_structured(self, _m: Any, response_model: Any, role: str) -> Any:
        self.calls += 1
        return _Out(self.texts.pop(0)), None, 0.0


@pytest.mark.asyncio
async def test_stricter_retries_then_nothing(monkeypatch: pytest.MonkeyPatch) -> None:
    good = "2 classes: COSC 428 at 9:00 in BSR 302, then COSC 434 at 14:00. KSh 159 left."
    bad = good.replace("9:00", "8:00")
    brain = _Brain([bad, good])

    async def models(*_a: Any) -> Any:
        return None

    async def build(*_a: Any) -> Any:
        return brain

    monkeypatch.setattr(briefs, "load_models", models)
    monkeypatch.setattr(briefs, "unavailable_reason", lambda *_a: None)
    monkeypatch.setattr(briefs, "build_brain", build)
    body = briefs.BriefIn(kind="morning", day="2026-10-23", facts=FACTS, advice=ADVICE)
    got = await briefs.write(None, get_settings(), body)  # type: ignore[arg-type]
    assert got == {"text": good, "by": "p4", "why": None}
    assert brain.calls == 2
    brain.texts = [bad, bad, bad]
    got = await briefs.write(None, get_settings(), body)  # type: ignore[arg-type]
    assert got["text"] is None and "8:00" in got["why"]


@pytest.mark.asyncio
async def test_no_model_no_brief(monkeypatch: pytest.MonkeyPatch) -> None:
    async def models(*_a: Any) -> Any:
        return None

    monkeypatch.setattr(briefs, "load_models", models)
    monkeypatch.setattr(briefs, "unavailable_reason", lambda *_a: "no model configured")
    got = await briefs.write(None, get_settings(), briefs.BriefIn(day="2026-10-23"))  # type: ignore[arg-type]
    assert got == {"text": None, "by": None, "why": "no model configured"}


def test_the_rules_are_never_said_back() -> None:
    said = "COSC 428 at 9:00. You can take it or leave it, as you like. No need to say sir."
    assert briefs.tidy(said, "morning") == "COSC 428 at 9:00."


def test_a_brief_names_nothing_it_was_not_given_and_stays_short() -> None:
    facts = ["2 classes today: COSC 428 at 9:00 in BSR 302, then COSC 434 at 14:00."]
    advice = ["15:30 Walk 30 min: a free hour after class"]
    ok = "COSC 428 at 9:00 in BSR 302, then COSC 434 at 14:00. Perhaps a 30 min walk at 15:30."
    assert briefs.vouched(ok, facts, advice) is None
    named = ok + " It passes the old library near Gate B."
    assert "named what it was not given: Gate" in (briefs.vouched(named, facts, advice) or "")
    long = ok + " That gives you time to stretch and clear your mind before dinner." * 5
    assert "too long" in (briefs.vouched(long, facts, advice) or "")
