"""Alembic configuration tests that do not require a live database."""

import os
import subprocess
import sys
from pathlib import Path


def test_alembic_accepts_percent_encoded_database_urls() -> None:
    env = os.environ.copy()
    env["DATABASE_URL"] = "postgresql+asyncpg://postgres:p%40ssword@localhost:5432/postgres"
    server_dir = Path(__file__).parents[1]

    result = subprocess.run(
        [sys.executable, "-m", "alembic", "upgrade", "head", "--sql"],
        cwd=server_dir,
        env=env,
        capture_output=True,
        text=True,
        check=False,
    )

    assert result.returncode == 0, result.stderr
    assert "0001_initial_empty" in result.stdout


def test_command_job_tables_are_created_by_a_migration() -> None:
    """The ORM is not the schema. A table only tests describe does not exist."""
    env = os.environ.copy()
    env["DATABASE_URL"] = "postgresql+asyncpg://postgres:pw@localhost:5432/postgres"
    env.setdefault("JARVIS_JWT_SECRET", "test-secret")
    server_dir = Path(__file__).parents[1]

    result = subprocess.run(
        [sys.executable, "-m", "alembic", "upgrade", "head", "--sql"],
        cwd=server_dir,
        env=env,
        capture_output=True,
        text=True,
        check=False,
    )
    assert result.returncode == 0, result.stderr
    sql = result.stdout
    assert "CREATE TABLE command_jobs" in sql
    assert "CREATE TABLE job_side_effects" in sql
    # The constraint is the idempotency guarantee, so its absence is the bug.
    assert "uq_job_effect_key" in sql
    # And the claim/reclaim queries have indexes to run against.
    assert "ix_command_jobs_state" in sql
    assert "ix_command_jobs_lease" in sql


def test_the_holdout_column_is_created_by_a_migration() -> None:
    """A control group only tests know about is not one the deployed table has."""
    env = os.environ.copy()
    env["DATABASE_URL"] = "postgresql+asyncpg://postgres:pw@localhost:5432/postgres"
    env.setdefault("JARVIS_JWT_SECRET", "test-secret")
    server_dir = Path(__file__).parents[1]

    result = subprocess.run(
        [sys.executable, "-m", "alembic", "upgrade", "head", "--sql"],
        cwd=server_dir,
        env=env,
        capture_output=True,
        text=True,
        check=False,
    )
    assert result.returncode == 0, result.stderr
    assert "ALTER TABLE recommendations ADD COLUMN withheld_action" in result.stdout


def test_the_reminder_client_event_id_is_created_by_a_migration() -> None:
    """Idempotency the ORM knows about but the deployed table lacks is none at all."""
    env = os.environ.copy()
    env["DATABASE_URL"] = "postgresql+asyncpg://postgres:pw@localhost:5432/postgres"
    env.setdefault("JARVIS_JWT_SECRET", "test-secret")
    server_dir = Path(__file__).parents[1]

    result = subprocess.run(
        [sys.executable, "-m", "alembic", "upgrade", "head", "--sql"],
        cwd=server_dir,
        env=env,
        capture_output=True,
        text=True,
        check=False,
    )
    assert result.returncode == 0, result.stderr
    assert "ALTER TABLE reminders ADD COLUMN client_event_id" in result.stdout
    assert "uq_reminders_client_event" in result.stdout
