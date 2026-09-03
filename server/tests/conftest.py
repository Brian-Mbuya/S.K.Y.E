"""Test configuration.

Environment variables are set before the application is imported so that
``get_settings()`` (cached) picks up hermetic test values. No network,
database, or Supabase project is required to run the suite.
"""

import os

os.environ.setdefault("SUPABASE_URL", "https://example.supabase.co")
os.environ.setdefault("SUPABASE_JWT_AUD", "authenticated")
os.environ.setdefault("DATABASE_URL", "postgresql+asyncpg://jarvis:jarvis@localhost:5432/jarvis")

import pytest
from fastapi.testclient import TestClient

from app.main import app


@pytest.fixture
def client() -> TestClient:
    return TestClient(app)
