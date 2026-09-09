"""A harmless job that proves the durable lane, from the phone.

Nothing in the real toolset is reliably slow. That is a good property of the
toolset and a bad one for testing: it left "work outlives its request" as a
claim backed only by unit tests, with no way for the owner to watch it happen
on the device where it matters.

So this exists purely to be observed. It declares a duration far beyond the
interactive budget, which makes the orchestrator escalate it to a durable job
*before* running it (``chat.py`` checks the declared cost against the remaining
budget when the model selects a tool). Then it sleeps in stages, reporting each
one, and returns a sentence you can recognise.

What it deliberately does not do:

* touch anything outside its own job row — no reminder, no file, no message to
  anyone, no network call;
* exist when ``diagnostics_enabled`` is false, in either direction: it is
  filtered out of the tool list the model is shown, *and* it refuses if called
  anyway. One of those is the gate and the other is the backstop, because a
  capability that is only hidden is not disabled;
* run unauthenticated. It is a registered tool, so it reaches the executor
  through the same owner-scoped chat endpoint as everything else. There is no
  sleep endpoint anybody can curl.

It is registered ``retry_safe=False`` even though it has nothing to repeat.
That is the point: a retry-safe tool skips the side-effect ledger entirely, so
marking it unsafe is what makes it exercise ``job_side_effects`` — the record
that makes "already done" survive a crash. The self-test should walk the same
path a real write walks, or it proves nothing about it.
"""

from __future__ import annotations

import asyncio
import logging
from datetime import UTC, datetime
from typing import Any

from app.config import get_settings
from app.permissions.policy import Risk
from app.tools.registry import ToolContext, jarvis_tool

logger = logging.getLogger(__name__)

#: The phrase the owner looks for. Fixed, so "did the durable answer arrive?"
#: is a question about a string rather than a judgement about tone.
COMPLETION_MARKER = "DURABLE SELF-TEST COMPLETE"

#: Declared far above any interactive budget so escalation is certain rather
#: than likely. The tool does not actually take ten minutes; it only has to be
#: unaffordable inside a request for the lane decision to be forced.
DECLARED_SECONDS = 600.0

#: Bounded so a mistyped argument cannot queue an hour of sleeping.
MAX_STAGES = 8


@jarvis_tool(
    risk=Risk.READ,
    expected_seconds=DECLARED_SECONDS,
    retry_safe=False,
    diagnostic=True,
)
async def run_execution_selftest(ctx: ToolContext, stages: int = 4) -> dict[str, Any]:
    """Run the durable-execution self-test: a slow, harmless job that reports its
    progress and then returns a completion marker. Use it only when the user
    explicitly asks to test durable jobs, background work, or the execution
    lanes. It changes nothing and reads nothing."""
    settings = get_settings()
    if not settings.diagnostics_enabled:
        # The backstop. The tool should not have been offered at all; if it was
        # called regardless, refusing here is what keeps "disabled" true.
        return {"error": "Diagnostics are disabled on this server."}

    stages = max(1, min(int(stages), MAX_STAGES))
    per_stage = settings.diagnostics_stage_seconds
    started = datetime.now(UTC)
    observed: list[str] = []

    for stage in range(1, stages + 1):
        label = f"Self-test stage {stage} of {stages}"
        if ctx.report_progress is not None:
            await ctx.report_progress(label)
        observed.append(label)
        logger.info("execution self-test: %s", label)
        await asyncio.sleep(per_stage)

    finished = datetime.now(UTC)
    elapsed = (finished - started).total_seconds()
    return {
        "marker": COMPLETION_MARKER,
        "stages": stages,
        "seconds_per_stage": per_stage,
        "elapsed_seconds": round(elapsed, 1),
        "started_at": started.isoformat(),
        "finished_at": finished.isoformat(),
        "progress_reported": ctx.report_progress is not None,
        "side_effects": "none — this tool changes nothing",
    }
