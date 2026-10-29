"""The console's Status panel (19 Oct, brief 05): each day is a job with a precise state."""

from __future__ import annotations

from datetime import UTC, datetime

from app.learning.overview import job_state

NOW = datetime(2026, 10, 19, 20, 0, tzinfo=UTC)
NEXT = datetime(2026, 10, 19, 20, 29, tzinfo=UTC)


def test_a_day_says_exactly_why_it_has_not_been_read() -> None:
    assert job_state(NOW, 1, None, "idle", NEXT) == ("DONE", "read by the P4")
    assert job_state(None, 0, None, "work-waiting", NEXT) == (
        "QUEUED",
        "waits for the P4's next read window at 20:29 UTC",
    )
    assert job_state(None, 0, None, "guardian-stale", NEXT)[0] == "WAITING"
    assert "model server is down" in job_state(None, 0, None, "ollama-down", NEXT)[1]
    assert job_state(None, 1, "TimeoutError", "work-waiting", NEXT) == (
        "FAILED",
        "TimeoutError; retry 2/3 at the next window",
    )
    assert job_state(None, 3, "TimeoutError", "work-waiting", NEXT) == (
        "FAILED",
        "gave up after 3 tries: TimeoutError",
    )
