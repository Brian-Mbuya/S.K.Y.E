"""Per-request correlation and structured turn logging.

A chat turn that failed used to leave nothing behind: the fallback message went
out with HTTP 200 and no record of what actually happened. That made the same
bug unfixable three times running.

Every turn now carries a request id through every stage, and one structured
line is written whether it succeeded or not. The fallback message is only ever
shown *after* the real exception class, stage and duration have been recorded.

Nothing here logs secrets, tokens, or document text — stages and counts only.
"""

from __future__ import annotations

import logging
import time
import uuid
from contextvars import ContextVar
from dataclasses import dataclass, field
from typing import Any

from app import progress

logger = logging.getLogger("app.turn")

_request_id: ContextVar[str] = ContextVar("request_id", default="")


def new_request_id() -> str:
    value = uuid.uuid4().hex[:12]
    _request_id.set(value)
    return value


def request_id() -> str:
    return _request_id.get() or "-"


@dataclass
class TurnTrace:
    """The lifecycle of one chat turn, recorded stage by stage."""

    request_id: str
    conversation_id: str = ""
    user_ref: str = ""
    stage: str = "received"
    model: str = ""
    tool_calls: int = 0
    tool_errors: int = 0
    rounds: int = 0
    model_ms: int = 0
    tool_ms: int = 0
    # The work before the model is even asked. Invisible until now, which is
    # why "why does this take 20 seconds" could only be answered by guessing:
    # a turn embeds the query and runs a hybrid search before the first token,
    # and neither showed up anywhere.
    retrieval_ms: int = 0
    context_ms: int = 0
    # Set when a request skipped the model entirely. The number worth watching
    # as the fast path grows: a router that never fires is not a fast path.
    fast_path: str = ""
    # Which lane this turn ran in, and why it was chosen. Recorded because a
    # lane decision nobody can see is a lane decision nobody can correct — and
    # because "was it escalated, and after how long" is the number that says
    # whether the budget is set anywhere near right.
    lane: str = ""
    lane_reason: str = ""
    # Set when the turn became a durable job.
    job_id: str = ""
    # The live progress board this turn publishes to, if the client asked for
    # one. Hung off the trace rather than published at each call site because
    # `enter` is already the one place every stage transition goes through, and
    # two parallel lists of stages would drift apart within a month.
    progress_key: str = ""
    started: float = field(default_factory=time.perf_counter)
    outcome: str = "pending"
    error_type: str | None = None
    error_detail: str | None = None

    def enter(self, stage: str) -> None:
        """Mark the stage. If a turn dies, this is where it died."""
        self.stage = stage
        if self.progress_key:
            progress.publish(self.progress_key, stage)

    def record_model(self, milliseconds: int, model: str) -> None:
        self.model_ms += milliseconds
        if model:
            self.model = model

    def record_retrieval(self, milliseconds: int) -> None:
        self.retrieval_ms += milliseconds

    def record_context(self, milliseconds: int) -> None:
        self.context_ms += milliseconds

    def record_tool(self, milliseconds: int, *, ok: bool) -> None:
        self.tool_calls += 1
        self.tool_ms += milliseconds
        if not ok:
            self.tool_errors += 1

    @property
    def total_ms(self) -> int:
        return int((time.perf_counter() - self.started) * 1000)

    def fields(self) -> dict[str, Any]:
        return {
            "request_id": self.request_id,
            "conversation_id": self.conversation_id,
            "user": self.user_ref,
            "stage": self.stage,
            "outcome": self.outcome,
            "model": self.model,
            "rounds": self.rounds,
            "tool_calls": self.tool_calls,
            "tool_errors": self.tool_errors,
            "total_ms": self.total_ms,
            "model_ms": self.model_ms,
            "tool_ms": self.tool_ms,
            "retrieval_ms": self.retrieval_ms,
            "context_ms": self.context_ms,
            "fast_path": self.fast_path,
            "lane": self.lane,
            "lane_reason": self.lane_reason,
            "job_id": self.job_id,
            "error_type": self.error_type,
            "error": self.error_detail,
        }

    def finish(self, outcome: str, *, error: BaseException | None = None) -> None:
        self.outcome = outcome
        if self.progress_key:
            progress.finish(self.progress_key)
        if error is not None:
            self.error_type = type(error).__name__
            # The message, not the payload: enough to identify the fault
            # without putting a document or a token in the log.
            self.error_detail = str(error)[:300]
        line = " ".join(
            f"{key}={value}"
            for key, value in self.fields().items()
            if value != "" and value is not None
        )
        if outcome == "ok":
            logger.info("turn %s", line)
        else:
            logger.warning("turn %s", line)


def user_ref(user_id: str) -> str:
    """A stable short reference for logs, not the raw id."""
    import hashlib

    return hashlib.sha256(user_id.encode()).hexdigest()[:10]
