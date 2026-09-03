"""Test configuration.

Environment variables are set before the application is imported so that
``get_settings()`` (cached) picks up hermetic test values. No network or
database is required to run the suite.
"""

import os

os.environ.setdefault("JARVIS_JWT_SECRET", "test-secret-not-for-production-0123456789")
os.environ.setdefault("JARVIS_USER_ID", "brian")
os.environ.setdefault("GEMINI_API_KEY", "test-gemini-key")
os.environ.setdefault("DATABASE_URL", "postgresql+asyncpg://jarvis:jarvis@localhost:5432/jarvis")

import pytest
from fastapi.testclient import TestClient

from app.main import app


@pytest.fixture
def client() -> TestClient:
    return TestClient(app)
