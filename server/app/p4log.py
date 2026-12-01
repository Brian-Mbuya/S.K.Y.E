"""What the P4 does, written down (Brian, 2026-12-01: "analyze what the p4 even does in the background, make sure it
keeps log and use it to analyze all aspects of our back end").

Two kinds of line, one JSON object each, to ``P4_LOG_DIR`` (``/p4logs`` in the container, the Dell's B:\\JarvisAI\\p4\\logs),
a file a day:

- ``call``: every model call through the brain seam (every role, structured or plain): when, the model, which part of
  the server asked (the first ``app.`` frame outside the brain seam), how long it took, tokens when known, ok or the
  error class. Never the prompt or the answer: they hold his messages.
- ``job``: every background job the scheduler runs: its name, how long, what it reported (counts only), ok or the error.

Nothing here can fail a call or a job: a log that cannot be written is skipped.
"""

from __future__ import annotations

import inspect
import json
import logging
import os
import time
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

logger = logging.getLogger("app.p4log")

_SKIP = ("app/brain/", "app\\brain\\", "app/p4log.py", "app\\p4log.py")


def _dir() -> Path:
    return Path(os.environ.get("P4_LOG_DIR", "/p4logs"))


def write(kind: str, **fields: Any) -> None:
    try:
        now = datetime.now(UTC)
        line = {"at": now.isoformat(timespec="seconds"), "kind": kind, **fields}
        d = _dir()
        d.mkdir(parents=True, exist_ok=True)
        with (d / f"p4-{now.date().isoformat()}.jsonl").open("a", encoding="utf-8") as f:
            f.write(json.dumps(line, default=str) + "\n")
    except Exception:  # noqa: BLE001 - a log must never break the work it records
        logger.debug("p4 log not written", exc_info=True)


def _caller() -> str:
    """The first frame in the app outside the brain seam and this module: who asked for the model."""
    for frame in inspect.stack()[2:40]:
        path = frame.filename.replace("\\", "/")
        if "/app/" in path and not any(s.replace("\\", "/") in path for s in _SKIP):
            return f"{path.split('/app/', 1)[1].removesuffix('.py').replace('/', '.')}:{frame.function}"
    return "unknown"


def _wrap(method: Any, name: str) -> Any:
    async def logged(self: Any, *args: Any, **kwargs: Any) -> Any:
        caller = _caller()
        role = kwargs.get("role", "default")
        model = None
        try:
            model = self._resolve(role).model_string
        except Exception:  # noqa: BLE001
            pass
        start = time.perf_counter()
        try:
            result = await method(self, *args, **kwargs)
        except Exception as error:
            write("call", api=name, role=role, model=model, caller=caller, ms=int((time.perf_counter() - start) * 1000), ok=False, error=type(error).__name__)
            raise
        usage = getattr(result, "usage", None)
        write(
            "call", api=name, role=role, model=model, caller=caller, ms=int((time.perf_counter() - start) * 1000), ok=True,
            tokens_in=getattr(usage, "prompt_tokens", None), tokens_out=getattr(usage, "completion_tokens", None),
        )
        return result

    logged.__p4log__ = True  # type: ignore[attr-defined]
    return logged


def install() -> None:
    """Every model call goes through the brain seam ([BrainProvider]); its three doors are logged, once."""
    try:
        from app.brain.provider import BrainProvider

        for name in ("reason", "reason_structured", "reason_schema"):
            method = getattr(BrainProvider, name, None)
            if method is not None and not getattr(method, "__p4log__", False):
                setattr(BrainProvider, name, _wrap(method, name))
    except Exception:  # noqa: BLE001
        logger.warning("p4 log not installed", exc_info=True)


@asynccontextmanager
async def job(name: str) -> AsyncIterator[dict[str, Any]]:
    """Around a background job: ``async with p4log.job("reflect") as out: out["digests"] = n``."""
    out: dict[str, Any] = {}
    start = time.perf_counter()
    try:
        yield out
    except Exception as error:
        write("job", job=name, ms=int((time.perf_counter() - start) * 1000), ok=False, error=type(error).__name__, **out)
        raise
    write("job", job=name, ms=int((time.perf_counter() - start) * 1000), ok=True, **out)
