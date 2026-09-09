"""Running the checks a change has to survive.

This is the safety property. Not the worker, not the prompt, not the framework —
the gate. A change is safe because ruff, mypy and the test suite ran against it
and passed, and unsafe otherwise, and nothing about which model wrote it changes
that.

Two rules about how it runs.

**The environment is redacted.** A worker's checks run without the JWT signing
key, the model API key, the database URL or anything else that could act on the
real world. A coding agent holding ``JARVIS_JWT_SECRET`` is a coding agent that
can mint tokens, and the checks do not need it — the suite is hermetic by
design.

**A timeout is a failure.** A check that hangs has not passed, and treating "no
result yet" as anything other than red is how a gate stops being one.
"""

from __future__ import annotations

import os
import subprocess
import time
from dataclasses import dataclass, field
from pathlib import Path

# Environment variables a checked-out worker may see. Everything else is
# stripped: the allowlist is the mechanism, so a new secret added to the app
# tomorrow is excluded by default rather than needing to be remembered.
ENV_ALLOWLIST = frozenset({"PATH", "HOME", "LANG", "LC_ALL", "TZ", "TERM", "CI"})

# Values the checks need, none of which can act on anything real.
SAFE_DEFAULTS = {
    "JARVIS_JWT_SECRET": "selfdev-checks-not-a-real-secret-0000",
    "JARVIS_USER_ID": "selfdev",
    "DATABASE_URL": "postgresql+asyncpg://selfdev:selfdev@127.0.0.1:1/selfdev",
    "JARVIS_MEMORY_EXTRACTION": "0",
    "JARVIS_SCHEDULER_ENABLED": "0",
}

CHECKS: dict[str, list[str]] = {
    "ruff": ["uv", "run", "ruff", "check", "."],
    "ruff-format": ["uv", "run", "ruff", "format", "--check", "."],
    "mypy": ["uv", "run", "mypy", "app"],
    "pytest": ["uv", "run", "pytest", "-q"],
}

DEFAULT_TIMEOUT = 900


@dataclass
class CheckResult:
    name: str
    passed: bool
    seconds: float
    output_tail: str = ""


@dataclass
class GateReport:
    results: list[CheckResult] = field(default_factory=list)

    @property
    def passed(self) -> bool:
        # Empty is not green. A gate that ran nothing has proved nothing.
        return bool(self.results) and all(r.passed for r in self.results)

    @property
    def failed(self) -> list[str]:
        return [r.name for r in self.results if not r.passed]

    def as_dict(self) -> dict[str, object]:
        return {
            "passed": self.passed,
            "failed": self.failed,
            "checks": [
                {"name": r.name, "passed": r.passed, "seconds": round(r.seconds, 1)}
                for r in self.results
            ],
        }


def redacted_env() -> dict[str, str]:
    """The environment a worker's checks run in. Nothing that can act for real."""
    env = {k: v for k, v in os.environ.items() if k in ENV_ALLOWLIST}
    env.update(SAFE_DEFAULTS)
    return env


def run_check(name: str, *, cwd: Path, timeout: int = DEFAULT_TIMEOUT) -> CheckResult:
    """Run one check. A timeout is a failure, never an unknown."""
    command = CHECKS.get(name)
    if command is None:
        return CheckResult(name, False, 0.0, f"unknown check {name!r}")

    started = time.monotonic()
    try:
        completed = subprocess.run(
            command,
            cwd=cwd,
            env=redacted_env(),
            capture_output=True,
            text=True,
            timeout=timeout,
            check=False,
        )
    except subprocess.TimeoutExpired:
        return CheckResult(name, False, time.monotonic() - started, "timed out")
    except FileNotFoundError as exc:
        return CheckResult(name, False, time.monotonic() - started, str(exc))

    output = (completed.stdout or "") + (completed.stderr or "")
    return CheckResult(
        name,
        completed.returncode == 0,
        time.monotonic() - started,
        output[-2000:],
    )


def run_gate(names: list[str], *, cwd: Path, timeout: int = DEFAULT_TIMEOUT) -> GateReport:
    """Run every named check. Stops at the first failure — a red gate is red."""
    report = GateReport()
    for name in names:
        result = run_check(name, cwd=cwd, timeout=timeout)
        report.results.append(result)
        if not result.passed:
            break
    return report
