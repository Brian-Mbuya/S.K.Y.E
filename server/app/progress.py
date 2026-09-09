"""What Jarvis is doing, while he is still doing it.

"Jarvis is thinking…" was shown for every turn — the ones that answer from one
indexed row and the ones that run six tools across four model rounds. It says
the same thing about a 300ms lookup and a twenty-second research turn, which
means it says nothing, and the user reading it has no way to tell working from
hung.

So each stage announces itself as it *begins*. The lines are fixed strings and
tool names, never model output: a progress display that a model writes is a
progress display that can be wrong, and a wrong one is worse than none.

**In memory, on purpose.** This is not a record — ``TurnTrace`` already writes
the durable one, and it is written when the turn ends. This is a window into a
request that is still open, so it dies with the process: stages from a turn
that ended before a restart are of no use to anybody. One uvicorn process
serves the app (see ``docker/Dockerfile``), so there is exactly one board and
no cross-process lookup to get wrong. If that ever changes — workers, or a
second replica — this needs Redis or the polling client silently sees an empty
board, so the check belongs here in a comment rather than in a surprise.
"""

from __future__ import annotations

import re
import time
from collections import OrderedDict
from dataclasses import dataclass, field

# One board per in-flight turn. Bounded, because a client that never finishes
# a request must not be able to grow this without limit.
_MAX_TURNS = 64
_MAX_STEPS = 40
# A board older than this is from a turn nobody is watching any more.
_TTL_SECONDS = 600.0

_ID = re.compile(r"^[A-Za-z0-9_-]{1,64}$")


@dataclass(frozen=True)
class Step:
    """One stage, and how far into the turn it started."""

    label: str
    ms: int


@dataclass
class Board:
    owner: str
    started: float = field(default_factory=time.monotonic)
    steps: list[Step] = field(default_factory=list)
    done: bool = False

    @property
    def elapsed_ms(self) -> int:
        return int((time.monotonic() - self.started) * 1000)


_boards: OrderedDict[str, Board] = OrderedDict()


# Fixed wording per stage. Deliberately in one table rather than at each call
# site: the stages are named for the code, and the user is owed a sentence.
_LABELS: dict[str, str] = {
    "load_conversation": "Reading the conversation",
    "persist_user_turn": "Saving your message",
    "build_context": "Recalling what we have said",
    "retrieval": "Searching your notes and memory",
    "fast_path": "Recognised a lookup — skipping the search",
    "reply": "Writing the reply",
    "final_answer": "Writing the reply",
    "persist_reply": "Saving the reply",
}

# The tool lines that follow say the same thing with a name attached.
_SUPPRESSED = ("tools_round_",)


def _label_for(stage: str) -> str | None:
    if stage.startswith(_SUPPRESSED):
        return None
    known = _LABELS.get(stage)
    if known is not None:
        return known
    if stage.startswith("model_round_"):
        round_number = stage.rsplit("_", 1)[-1]
        return "Thinking" if round_number == "1" else f"Thinking (round {round_number})"
    # An unknown stage is still shown. Silently dropping one would mean a new
    # stage becomes an unexplained gap in the display rather than a line to fix.
    return stage.replace("_", " ").capitalize()


def _evict() -> None:
    cutoff = time.monotonic() - _TTL_SECONDS
    for turn_id, board in list(_boards.items()):
        if board.started < cutoff:
            del _boards[turn_id]
    while len(_boards) > _MAX_TURNS:
        _boards.popitem(last=False)


def valid_key(turn_id: str | None) -> str:
    """The turn id if it is one we will store, else empty.

    The id comes from the client, so it is checked before it is used as a key.
    An empty return disables progress for that turn rather than raising: a
    malformed id should cost the user a progress display, never their answer.
    """
    if not turn_id or not _ID.match(turn_id):
        return ""
    return turn_id


def start(turn_id: str, owner: str) -> None:
    if not turn_id:
        return
    _boards[turn_id] = Board(owner=owner)
    # After the insert, not before: trimming first leaves room for the new one
    # and the bound is then one higher than it says it is.
    _evict()


def publish(turn_id: str, stage: str) -> None:
    """Record that a stage has begun. Never raises: this is a display."""
    board = _boards.get(turn_id)
    if board is None or board.done or len(board.steps) >= _MAX_STEPS:
        return
    label = _label_for(stage)
    if label is None:
        return
    if board.steps and board.steps[-1].label == label:
        return
    board.steps.append(Step(label=label, ms=int((time.monotonic() - board.started) * 1000)))


def publish_label(turn_id: str, label: str, *, owner: str = "") -> None:
    """Add a line verbatim.

    Used by durable jobs, whose stages are their own rather than the chat
    turn's. Creates the board if it does not exist: a job's first line may be
    written long after any request that would have started one, and losing the
    live view of a job because nobody called ``start`` would be silly.

    ``owner`` is carried so the same ownership check applies here as everywhere
    else — a board created without one is readable by nobody, which is the safe
    direction to be wrong in.
    """
    if not turn_id:
        return
    board = _boards.get(turn_id)
    if board is None:
        _boards[turn_id] = board = Board(owner=owner)
        _evict()
    if board.done or len(board.steps) >= _MAX_STEPS:
        return
    if board.steps and board.steps[-1].label == label:
        return
    board.steps.append(Step(label=label, ms=int((time.monotonic() - board.started) * 1000)))


def publish_tool(turn_id: str, name: str) -> None:
    """A tool is about to run. Its own name, not a paraphrase of it."""
    board = _boards.get(turn_id)
    if board is None or board.done or len(board.steps) >= _MAX_STEPS:
        return
    board.steps.append(
        Step(label=f"Running {name}", ms=int((time.monotonic() - board.started) * 1000))
    )


def finish(turn_id: str) -> None:
    board = _boards.get(turn_id)
    if board is not None:
        board.done = True


def read(turn_id: str, owner: str) -> Board | None:
    """The board, if it exists and belongs to this user."""
    board = _boards.get(turn_id)
    if board is None or board.owner != owner:
        return None
    return board
