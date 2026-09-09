"""The live progress board behind GET /chat/progress.

Two properties matter. It must say what is happening *as* it happens (a stage
recorded after the fact is a receipt, not progress), and it must never be able
to break the turn it is describing — a display that can raise is worse than no
display.
"""

from fastapi.testclient import TestClient

from app import progress
from app.auth.jwt import mint_token
from app.config import get_settings
from app.observability import TurnTrace


def _fresh(turn_id: str = "turn-1", owner: str = "brian") -> str:
    key = progress.valid_key(turn_id)
    progress.start(key, owner=owner)
    return key


def test_stages_are_recorded_in_order() -> None:
    key = _fresh()
    trace = TurnTrace(request_id="r1", progress_key=key)
    trace.enter("load_conversation")
    trace.enter("retrieval")
    trace.enter("model_round_1")
    progress.publish_tool(key, "get_next_class")
    trace.enter("model_round_2")

    board = progress.read(key, owner="brian")
    assert board is not None
    assert [step.label for step in board.steps] == [
        "Reading the conversation",
        "Searching your notes and memory",
        "Thinking",
        "Running get_next_class",
        "Thinking (round 2)",
    ]


def test_tool_rounds_do_not_duplicate_the_tool_lines() -> None:
    key = _fresh("turn-2")
    trace = TurnTrace(request_id="r2", progress_key=key)
    trace.enter("tools_round_1")
    progress.publish_tool(key, "list_units")

    board = progress.read(key, owner="brian")
    assert board is not None
    assert [step.label for step in board.steps] == ["Running list_units"]


def test_an_unknown_stage_is_shown_rather_than_dropped() -> None:
    """A new stage should read oddly, not vanish — a gap is unfixable."""
    key = _fresh("turn-3")
    TurnTrace(request_id="r3", progress_key=key).enter("summarise_conversation")

    board = progress.read(key, owner="brian")
    assert board is not None
    assert [step.label for step in board.steps] == ["Summarise conversation"]


def test_a_turn_without_an_id_publishes_nothing_and_still_runs() -> None:
    trace = TurnTrace(request_id="r4", progress_key=progress.valid_key(None))
    trace.enter("load_conversation")
    trace.finish("ok")
    assert trace.stage == "load_conversation"


def test_a_malformed_id_costs_the_display_not_the_turn() -> None:
    assert progress.valid_key("../etc/passwd") == ""
    assert progress.valid_key("x" * 65) == ""
    assert progress.valid_key("abc-123_XYZ") == "abc-123_XYZ"


def test_another_users_board_is_not_readable() -> None:
    _fresh("turn-5", owner="someone-else")
    assert progress.read("turn-5", owner="brian") is None


def test_the_board_is_bounded() -> None:
    """A client that never finishes a request must not grow this for ever."""
    for index in range(200):
        progress.start(progress.valid_key(f"flood-{index}"), owner="brian")
    assert len(progress._boards) <= 64


def test_endpoint_returns_an_empty_board_for_an_unknown_turn() -> None:
    """The poll races the POST that creates the board. That is not an error."""
    client = TestClient(__import__("app.main", fromlist=["app"]).app)
    token = mint_token(get_settings(), subject="brian")
    response = client.get(
        "/chat/progress/never-started", headers={"Authorization": f"Bearer {token}"}
    )
    assert response.status_code == 200
    assert response.json() == {"steps": [], "done": False, "ms": 0}


def test_a_real_turn_leaves_its_stages_on_the_board(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    """End to end: the phone's poll can see what the turn actually did."""
    from types import SimpleNamespace
    from typing import Any

    from app.main import app as fastapi_app

    async def fake_acompletion(*_args: Any, **_kwargs: Any) -> Any:
        message = SimpleNamespace(content="Answered.", tool_calls=None)
        return SimpleNamespace(
            choices=[SimpleNamespace(message=message)],
            usage=SimpleNamespace(prompt_tokens=1, completion_tokens=1, total_tokens=2),
            model="gemini/test",
        )

    monkeypatch.setattr("app.brain.provider.litellm.acompletion", fake_acompletion)
    client = TestClient(fastapi_app)
    headers = {"Authorization": f"Bearer {mint_token(get_settings(), subject='brian')}"}

    reply = client.post("/chat", headers=headers, json={"message": "hello", "turn_id": "e2e-turn"})
    assert reply.status_code == 200, reply.text

    board = client.get("/chat/progress/e2e-turn", headers=headers).json()
    labels = [step["label"] for step in board["steps"]]
    assert "Reading the conversation" in labels
    assert "Thinking" in labels
    assert board["done"] is True
    # Every step is stamped with when it started, so a slow turn shows *where*
    # the time went rather than only that it was slow.
    assert all(step["ms"] >= 0 for step in board["steps"])
