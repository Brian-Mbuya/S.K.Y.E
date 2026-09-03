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
