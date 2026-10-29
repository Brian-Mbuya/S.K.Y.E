"""Live requests on the P4, counted, so the reflection backlog lets them go first (2026-10-14).

Brief v2: one model serves talk, message reads and reflection (his answer: one model for every
P4 role, reflection waits until the queue is empty). Talk and message reads wrap their model call
in ``live_request``; ``reflect.run_backlog`` waits for ``busy()`` to clear between days.
"""

from __future__ import annotations

import contextlib
from collections.abc import AsyncIterator

_live = 0


@contextlib.asynccontextmanager
async def live_request() -> AsyncIterator[None]:
    """Around a model call someone is waiting on."""
    global _live
    _live += 1
    try:
        yield
    finally:
        _live -= 1


def busy() -> bool:
    return _live > 0
