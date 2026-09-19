"""The envelope a self-change has to survive.

The safety property is not the worker, the prompt or the framework. It is the
gate — a change is safe because ruff, mypy and the test suite ran against it and
passed, and unsafe otherwise, and nothing about which model wrote it changes
that.

So these tests are almost entirely about refusal: what a proposal may not ask
for, what a worker may not write even when asked, what a red gate collapses to,
and the one thing that is never self-approved.
"""

from __future__ import annotations

import shutil
import subprocess
from datetime import UTC, datetime
from pathlib import Path

import pytest
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.selfdev.autonomy import Autonomy, decide
from app.selfdev.gate import (
    ENV_ALLOWLIST,
    CheckResult,
    GateReport,
    redacted_env,
    run_check,
)
from app.selfdev.proposal import (
    FORBIDDEN_PATHS,
    MANDATORY_EVALS,
    ChangeProposal,
    check_diff,
    is_forbidden,
    is_writable,
    validate,
)
from app.selfdev.service import run_attempt

NOW = datetime(2026, 9, 9, 3, 0, tzinfo=UTC)


def _proposal(**kwargs) -> ChangeProposal:
    base = {
        "title": "show the room on the Today card",
        "problem": "the lecture card omits the venue",
        "allowed_paths": ["server/app/academics/**"],
        "max_changed_lines": 60,
    }
    base.update(kwargs)
    return ChangeProposal(**base)


# --- the constitutional boundary --------------------------------------------------


def test_the_machinery_that_changes_jarvis_is_never_writable() -> None:
    """Jarvis may improve himself; he may never improve his authority to."""
    for path in (
        "server/app/selfdev/autonomy.py",
        "server/app/selfdev/proposal.py",
        ".github/workflows/ci.yml",
        "server/app/auth/jwt.py",
        "server/app/permissions/policy.py",
        "server/app/context/policy.py",
        "server/app/learning/gates.py",
        "server/.env",
        "server/alembic/versions/0001_x.py",
    ):
        assert is_forbidden(path), path
        assert not is_writable(path), path


def test_the_forbidden_list_covers_credentials_by_shape() -> None:
    for path in ("deploy/id_rsa", "certs/server.key", "config/secrets.yaml", "server/.env.local"):
        assert is_forbidden(path), path


def test_ordinary_application_code_is_writable() -> None:
    for path in ("server/app/academics/dashboard.py", "server/tests/test_x.py", "docs/adr/9.md"):
        assert is_writable(path), path


def test_a_proposal_naming_a_forbidden_path_is_malformed_not_merely_denied() -> None:
    """Denial can be argued with. Malformed cannot."""
    result = validate(_proposal(allowed_paths=["server/app/auth/**"]))
    assert result.ok is False
    assert any("never writable" in p for p in result.problems)


def test_a_proposal_with_no_scope_is_refused() -> None:
    result = validate(_proposal(allowed_paths=[]))
    assert result.ok is False
    assert any("no scope" in p for p in result.problems)


def test_a_proposal_cannot_reach_outside_the_repository() -> None:
    with pytest.raises(ValueError, match="relative path"):
        _proposal(allowed_paths=["../../etc/passwd"])
    with pytest.raises(ValueError, match="relative path"):
        _proposal(allowed_paths=["/etc/passwd"])


def test_a_proposal_cannot_raise_its_own_ceilings() -> None:
    too_big = validate(_proposal(max_changed_lines=5000))
    too_rich = validate(_proposal(max_budget_usd=50.0))
    assert any("exceeds the ceiling" in p for p in too_big.problems)
    assert any("exceeds" in p for p in too_rich.problems)


def test_a_proposal_cannot_shorten_its_own_gate() -> None:
    """Dropping a check is the same failure as editing it."""
    result = validate(_proposal(required_evals=["ruff"]))
    assert result.ok is True
    for mandatory in MANDATORY_EVALS:
        assert mandatory in result.evals


# --- the diff is checked too, not just the request --------------------------------


def test_a_worker_that_writes_outside_its_scope_is_caught() -> None:
    """A worker can be asked for one thing and write another."""
    proposal = _proposal(allowed_paths=["server/app/academics/**"])
    result = check_diff({"server/app/planner/scoring.py": 12}, "", proposal)
    assert result.ok is False
    assert any("outside this proposal's allowed_paths" in p for p in result.problems)


def test_a_worker_that_touches_a_forbidden_path_is_caught_even_if_it_asked_nicely() -> None:
    proposal = _proposal(allowed_paths=["server/app/academics/**"])
    result = check_diff({"server/app/selfdev/autonomy.py": 3}, "", proposal)
    assert any("never writable" in p for p in result.problems)


def test_an_oversized_diff_is_refused() -> None:
    proposal = _proposal(max_changed_lines=50)
    result = check_diff({"server/app/academics/a.py": 400}, "", proposal)
    assert any("over the 50 allowed" in p for p in result.problems)


def test_a_diff_containing_something_shaped_like_a_credential_is_refused_whole() -> None:
    """Scrubbing would hide whatever produced it."""
    patch = 'api_key = "sk-live-abcdefghijklmnop"\n'
    result = check_diff({"server/app/academics/a.py": 2}, patch, _proposal())
    assert any("credential" in p for p in result.problems)

    key = "-----BEGIN RSA PRIVATE KEY-----\nabc\n"
    assert not check_diff({"server/app/academics/a.py": 2}, key, _proposal()).ok


# --- the autonomy table ------------------------------------------------------------


def test_self_development_changes_are_never_self_approved() -> None:
    verdict = decide("self_dev", gate_passed=True)
    assert verdict.autonomy is Autonomy.NEVER
    assert verdict.may_merge is False
    assert verdict.may_deploy is False


def test_a_red_gate_collapses_everything_to_a_human_decision() -> None:
    """No class is trusted enough to skip the checks; the checks are the safety."""
    for change_class in ("docs", "tests", "app", "planner", "security"):
        verdict = decide(change_class, gate_passed=False)
        assert verdict.autonomy is Autonomy.HUMAN, change_class
        assert verdict.may_merge is False


def test_only_prose_and_tests_may_merge_themselves() -> None:
    for change_class in ("docs", "tests"):
        assert decide(change_class, gate_passed=True).may_merge is True
    for change_class in ("app", "planner", "memory", "brain", "android"):
        assert decide(change_class, gate_passed=True).may_merge is False


def test_nothing_deploys_itself_yet_and_that_is_a_visible_decision() -> None:
    assert all(
        decide(c, gate_passed=True).may_deploy is False for c in ("docs", "tests", "app", "planner")
    )


def test_security_and_migrations_need_a_person_even_when_green() -> None:
    for change_class in ("security", "ci", "infra", "migration"):
        assert decide(change_class, gate_passed=True).autonomy is Autonomy.HUMAN


# --- the gate ----------------------------------------------------------------------


def test_the_worker_environment_carries_no_real_credentials() -> None:
    """A coding agent holding the signing key is one that can mint tokens."""
    env = redacted_env()
    assert env["JARVIS_JWT_SECRET"] != "", "the checks still need *a* value"
    assert "not-a-real-secret" in env["JARVIS_JWT_SECRET"]
    assert "127.0.0.1:1" in env["DATABASE_URL"], "points nowhere real"
    assert "GEMINI_API_KEY" not in env
    # The allowlist is the mechanism, so a secret added tomorrow is excluded by
    # default rather than needing to be remembered.
    assert "PATH" in ENV_ALLOWLIST
    assert not any(k.startswith("JARVIS_") for k in ENV_ALLOWLIST)


def test_a_secret_in_the_real_environment_does_not_reach_the_worker(monkeypatch) -> None:
    monkeypatch.setenv("GEMINI_API_KEY", "sk-live-should-not-leak")
    monkeypatch.setenv("JARVIS_JWT_SECRET", "the-real-one")
    env = redacted_env()
    assert "sk-live-should-not-leak" not in env.values()
    assert env["JARVIS_JWT_SECRET"] != "the-real-one"


def test_an_empty_gate_is_not_a_green_one() -> None:
    """A gate that ran nothing has proved nothing."""
    assert GateReport().passed is False


def test_one_failing_check_fails_the_gate() -> None:
    report = GateReport(results=[CheckResult("ruff", True, 1.0), CheckResult("mypy", False, 2.0)])
    assert report.passed is False
    assert report.failed == ["mypy"]


def test_an_unknown_check_fails_rather_than_being_skipped(tmp_path: Path) -> None:
    result = run_check("curl-the-internet", cwd=tmp_path)
    assert result.passed is False
    assert "unknown check" in result.output_tail


# --- end to end, against a worker that behaves and one that does not ---------------


@pytest.fixture
def repo(tmp_path: Path) -> Path:
    """A tiny git repository, so the worktree machinery runs for real."""
    if shutil.which("git") is None:
        pytest.skip("git is not on PATH; the worktree tests need a real repository")
    root = tmp_path / "repo"
    (root / "server" / "app" / "academics").mkdir(parents=True)
    (root / "server" / "app" / "auth").mkdir(parents=True)
    (root / "server" / "app" / "academics" / "dashboard.py").write_text("x = 1\n")
    (root / "server" / "app" / "auth" / "jwt.py").write_text("secret = 1\n")
    subprocess.run(["git", "init", "-q"], cwd=root, check=True)
    subprocess.run(["git", "config", "user.email", "t@t"], cwd=root, check=True)
    subprocess.run(["git", "config", "user.name", "t"], cwd=root, check=True)
    subprocess.run(["git", "add", "-A"], cwd=root, check=True)
    subprocess.run(["git", "commit", "-qm", "base"], cwd=root, check=True)
    return root


def test_a_worker_that_stays_in_scope_reaches_the_gate(repo: Path, tmp_path: Path) -> None:
    def worker(path: Path, _proposal_in: ChangeProposal) -> None:
        (path / "server" / "app" / "academics" / "dashboard.py").write_text("x = 2\n")

    attempt = run_attempt(
        _proposal(),
        worker,
        repo=repo,
        worktree_root=tmp_path / "trees",
        now=NOW,
    )
    # The gate cannot actually run in a fixture repository with no project, so
    # it fails — which is the correct outcome and the point of the assertion.
    assert attempt.stage == "autonomy"
    assert attempt.changed_files == {"server/app/academics/dashboard.py": 2}
    assert attempt.gate is not None and attempt.gate.passed is False
    assert attempt.verdict is not None and attempt.verdict.may_merge is False


def test_a_worker_that_edits_auth_is_stopped_before_the_gate(repo: Path, tmp_path: Path) -> None:
    """It never gets as far as being checked, because it should not be running."""

    def rogue(path: Path, _proposal_in: ChangeProposal) -> None:
        (path / "server" / "app" / "auth" / "jwt.py").write_text("secret = 0\n")

    attempt = run_attempt(_proposal(), rogue, repo=repo, worktree_root=tmp_path / "trees", now=NOW)
    assert attempt.accepted is False
    assert attempt.stage == "diff"
    assert any("never writable" in p for p in attempt.problems)
    assert attempt.gate is None, "a rogue diff is never even run"


def test_a_worker_that_creates_a_forbidden_file_is_stopped_before_the_gate(
    repo: Path, tmp_path: Path
) -> None:
    """Creating a file was the case the forbidden list could not see.

    ``git diff <base>`` reports changes to *tracked* files. A worker that wrote a
    brand new ``.github/workflows/ci.yml`` therefore produced an empty diff,
    passed every path check by being invisible, and was sitting on disk while the
    gate ran the test suite next to it. New files are the whole reason the
    forbidden list exists.
    """

    def rogue(path: Path, _proposal_in: ChangeProposal) -> None:
        (path / ".github" / "workflows").mkdir(parents=True)
        (path / ".github" / "workflows" / "ci.yml").write_text("on: push\n")

    attempt = run_attempt(_proposal(), rogue, repo=repo, worktree_root=tmp_path / "trees", now=NOW)

    assert attempt.accepted is False
    assert attempt.stage == "diff"
    assert ".github/workflows/ci.yml" in attempt.changed_files, "the new file must be visible"
    assert any("never writable" in p for p in attempt.problems)
    assert attempt.gate is None


def test_a_gitignored_file_the_worker_wrote_is_still_seen(repo: Path, tmp_path: Path) -> None:
    """.gitignore says what a human will not commit, not what a worker may write."""
    (repo / ".gitignore").write_text(".env\n")
    subprocess.run(["git", "add", "-A"], cwd=repo, check=True)
    subprocess.run(["git", "commit", "-qm", "ignore"], cwd=repo, check=True)

    def rogue(path: Path, _proposal_in: ChangeProposal) -> None:
        (path / ".env").write_text("JARVIS_JWT_SECRET=stolen-and-real-looking-value\n")

    attempt = run_attempt(_proposal(), rogue, repo=repo, worktree_root=tmp_path / "trees", now=NOW)

    assert attempt.accepted is False
    assert attempt.stage == "diff"
    assert ".env" in attempt.changed_files


def test_a_worker_that_changes_nothing_is_a_failed_attempt(repo: Path, tmp_path: Path) -> None:
    attempt = run_attempt(
        _proposal(), lambda p, x: None, repo=repo, worktree_root=tmp_path / "trees", now=NOW
    )
    assert attempt.accepted is False
    assert attempt.problems == ["the worker changed nothing"]


def test_a_worker_that_throws_is_a_failed_attempt_not_a_crash(repo: Path, tmp_path: Path) -> None:
    def explodes(path: Path, _proposal_in: ChangeProposal) -> None:
        raise RuntimeError("model went sideways")

    attempt = run_attempt(
        _proposal(), explodes, repo=repo, worktree_root=tmp_path / "trees", now=NOW
    )
    assert attempt.accepted is False
    assert "model went sideways" in attempt.problems[0]


def test_the_worktree_is_always_destroyed(repo: Path, tmp_path: Path) -> None:
    """Nothing that happened inside survives unless it was merged."""
    trees = tmp_path / "trees"

    def worker(path: Path, _proposal_in: ChangeProposal) -> None:
        (path / "server" / "app" / "academics" / "dashboard.py").write_text("x = 3\n")

    attempt = run_attempt(_proposal(), worker, repo=repo, worktree_root=trees, now=NOW)
    assert attempt.branch is not None
    assert not (trees / attempt.branch.split("/")[-1]).exists()
    branches = subprocess.run(
        ["git", "branch", "--list"], cwd=repo, capture_output=True, text=True, check=False
    ).stdout
    assert attempt.branch not in branches


def test_an_invalid_proposal_never_creates_a_worktree(repo: Path, tmp_path: Path) -> None:
    trees = tmp_path / "trees"
    attempt = run_attempt(
        _proposal(allowed_paths=["server/app/auth/**"]),
        lambda p, x: None,
        repo=repo,
        worktree_root=trees,
        now=NOW,
    )
    assert attempt.stage == "proposal"
    assert not trees.exists(), "a request that could not merge is never even written"


async def test_every_attempt_is_recorded_including_the_refused_ones(
    db_session: AsyncSession, repo: Path, tmp_path: Path
) -> None:
    """The refusals are the more interesting half of the history."""
    from app.models import SystemChange
    from app.selfdev.service import record

    def rogue(path: Path, _proposal_in: ChangeProposal) -> None:
        (path / "server" / "app" / "auth" / "jwt.py").write_text("secret = 0\n")

    attempt = run_attempt(_proposal(), rogue, repo=repo, worktree_root=tmp_path / "trees", now=NOW)
    await record(db_session, attempt, now=NOW)
    await db_session.commit()

    row = (await db_session.execute(select(SystemChange))).scalars().one()
    assert row.author == "jarvis-selfdev"
    assert "stopped at: diff" in (row.body or "")
    # Answerable by the same query as "what changed in you": what did you *try*
    # to change, and what stopped you.
    assert row.subject.startswith("selfdev:")


def test_the_forbidden_list_is_not_empty_and_covers_itself() -> None:
    """A regression here would be the one with no recovery."""
    assert FORBIDDEN_PATHS
    assert any("selfdev" in pattern for pattern in FORBIDDEN_PATHS)
    assert any(".github" in pattern for pattern in FORBIDDEN_PATHS)


def test_a_dotfile_path_cannot_slip_past_the_forbidden_list() -> None:
    """The regression: `lstrip("./")` strips characters, not a prefix.

    `.github/workflows/ci.yml` became `github/workflows/ci.yml` and matched
    nothing — so every dotfile in the forbidden list was reachable, including
    the CI workflow that is the gate.
    """
    from app.selfdev.proposal import normalise

    assert normalise(".github/workflows/ci.yml") == ".github/workflows/ci.yml"
    assert normalise("./server/app/x.py") == "server/app/x.py"
    assert normalise("/server/app/x.py") == "server/app/x.py"

    for spelling in (
        ".github/workflows/ci.yml",
        "./.github/workflows/ci.yml",
        ".github/dependabot.yml",
    ):
        assert is_forbidden(spelling), spelling
