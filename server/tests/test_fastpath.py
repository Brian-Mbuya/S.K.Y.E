"""The router that answers lookups without a model.

"What time is my next class?" took twenty seconds for an indexed row. This
suite defends the two properties that make the shortcut safe: it fires on the
shapes it is meant to, and it *declines* on everything else — because a false
positive answers a question nobody asked, which is worse than a slow correct
answer.
"""

from __future__ import annotations

import pytest

from app import fastpath


@pytest.mark.parametrize(
    ("message", "tool"),
    [
        ("what's my next class?", "get_next_class"),
        ("What is my next class", "get_next_class"),
        ("when is my next class?", "get_next_class"),
        ("what classes today?", "get_today_classes"),
        ("what time is it", "get_current_time"),
        ("what should I study today?", "get_study_plan"),
        ("what's my plan for today", "get_study_plan"),
        ("what reminders do I have?", "list_reminders"),
        ("what's due?", "get_upcoming_deadlines"),
        ("list my tasks", "list_tasks"),
        ("where am I?", "get_current_context"),
        ("list my units", "list_units"),
    ],
)
def test_lookups_are_routed(message: str, tool: str) -> None:
    intent = fastpath.match(message)
    assert intent is not None, f"{message!r} should have matched"
    assert intent.tool == tool


@pytest.mark.parametrize(
    "message",
    [
        # A second clause means a second request. Half-answering is worse than
        # taking the slow path.
        "what's my next class and should I skip it",
        "what time is it then remind me in an hour",
        # Reasoning, not lookup.
        "why is my next class so early",
        "should I go to my next class?",
        "move my next class to Friday",
        # Writes never belong here: "remind me at six" is not a lookup, and a
        # router that guesses at a write eventually creates the wrong thing.
        "remind me about my next class",
        "delete my reminders",
        # Open-ended, however short.
        "help",
        "what do you think",
        "",
        "   ",
    ],
)
def test_anything_else_falls_through(message: str) -> None:
    assert fastpath.match(message) is None


def test_a_long_message_is_never_fast() -> None:
    """Length alone disqualifies: that shape is not one of these questions."""
    padded = "what is my next class " + ("x" * 80)
    assert fastpath.match(padded) is None


def test_every_route_names_a_registered_read_tool() -> None:
    """A route to a tool that does not exist is a 500 on the fast path.

    Also asserts they are all READ: a shortcut that writes has skipped the
    model's reading of intent, which is the one thing a write needs.
    """
    import app.academics.tools  # noqa: F401
    import app.context.tools  # noqa: F401
    import app.planner.tools  # noqa: F401
    import app.tools.builtin  # noqa: F401
    from app.tools.registry import REGISTRY

    for _pattern, intent in fastpath._ROUTES:
        assert intent.tool in REGISTRY, f"{intent.tool} is routed but not registered"
        assert REGISTRY[intent.tool].policy.risk == "READ", (
            f"{intent.tool} is not a READ tool and must not be on the fast path"
        )


def test_normalisation_is_forgiving_about_punctuation_only() -> None:
    assert fastpath.match("What time is it?!") is not None
    assert fastpath.match("  what time is it  ") is not None
