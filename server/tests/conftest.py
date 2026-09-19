"""Test configuration.

Hermetic: the environment is set before the app is imported, and the database is
a throwaway SQLite file whose schema is built from the ORM models. No network, no
Postgres, no API key required. The app's ``get_session`` dependency is overridden
to hit that SQLite file.
"""

import os
import tempfile
from collections.abc import AsyncIterator
from datetime import UTC, datetime
from pathlib import Path
from zoneinfo import ZoneInfo

os.environ.setdefault("JARVIS_JWT_SECRET", "test-secret-not-for-production-0123456789")
os.environ.setdefault("JARVIS_USER_ID", "brian")
os.environ.setdefault("GEMINI_API_KEY", "test-gemini-key")
os.environ.setdefault("DATABASE_URL", "postgresql+asyncpg://jarvis:jarvis@localhost:5432/jarvis")
# Background extraction is exercised directly in tests, not via the endpoint.
os.environ.setdefault("JARVIS_MEMORY_EXTRACTION", "0")
# The 7D boundary is tested in its strict shape; Full Context Mode (ADR 0012)
# has tests of its own that switch it on explicitly.
os.environ.setdefault("FULL_CONTEXT_MODE", "0")
# The scheduler is exercised directly in tests, not started by the app lifespan.
os.environ.setdefault("JARVIS_SCHEDULER_ENABLED", "0")

import pytest
import pytest_asyncio
from fastapi.testclient import TestClient
from sqlalchemy import create_engine
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.orm import Session
from sqlalchemy.pool import StaticPool

import app.academics.assistant_tools  # noqa: F401  -- register the academic CRUD tools
import app.academics.tools  # noqa: F401  -- register the academic read tools
import app.context.tools  # noqa: F401  -- registers the context tools
import app.learning.tools  # noqa: F401  -- registers the learning tools
import app.memory.recall  # noqa: F401  -- register the conversation-history tools
import app.models  # noqa: F401  -- register ORM tables on Base.metadata
import app.planner.tools  # noqa: F401  -- register the planner tools
import app.self_knowledge.tools  # noqa: F401  -- registers the self-knowledge tools
import app.tools.builtin  # noqa: F401  -- register the built-in tools
from app.db import Base, get_session
from app.main import app
from app.models import Model

# The models config table seed (lives in tests + the migration, never in app/).
_MODEL_SEED = [
    ("default", "gemini/gemini-3.8-flash"),
    ("cheap", "gemini/gemini-3.1-flash-lite"),
    ("extraction", "gemini/gemini-3.1-flash-lite"),
    ("multimodal_ocr", "gemini/gemini-3.8-flash"),
]


def _seed_models(session: Session) -> None:
    session.add_all([Model(role=r, model_string=m, params={}) for r, m in _MODEL_SEED])
    session.commit()


# Build the schema once, synchronously, in a throwaway SQLite file, and seed it.
_TEST_DB_PATH = Path(tempfile.gettempdir()) / "jarvis_test.db"
_TEST_DB_PATH.unlink(missing_ok=True)
_sync_engine = create_engine(f"sqlite:///{_TEST_DB_PATH}")
Base.metadata.create_all(_sync_engine)
with Session(_sync_engine) as _seed_session:
    _seed_models(_seed_session)
_sync_engine.dispose()


async def _override_get_session() -> AsyncIterator[AsyncSession]:
    engine = create_async_engine(f"sqlite+aiosqlite:///{_TEST_DB_PATH}")
    try:
        async with async_sessionmaker(engine, expire_on_commit=False)() as session:
            yield session
    finally:
        await engine.dispose()


app.dependency_overrides[get_session] = _override_get_session


@pytest.fixture
def client() -> TestClient:
    return TestClient(app)


@pytest_asyncio.fixture
async def db_session() -> AsyncIterator[AsyncSession]:
    """A fresh in-memory SQLite session per test (isolated), for executor tests."""
    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )
    async with engine.begin() as conn:
        await conn.run_sync(Base.metadata.create_all)
    async with async_sessionmaker(engine, expire_on_commit=False)() as session:
        await session.run_sync(_seed_models)
        yield session
    await engine.dispose()


@pytest.fixture
def planner_at_morning(monkeypatch: pytest.MonkeyPatch) -> datetime:
    """Pin the planner's clock to 09:00 in the user's timezone.

    Not because the hour matters to what these tests assert, but because it
    must not. The planner drops windows that have already passed, so between
    23:05 and midnight local there is no room for even a minimum block and a
    plan is *correctly* empty — which made three tests fail for 55 minutes a
    day on CI, where UTC runs against an Africa/Nairobi profile, and pass the
    rest of the time. A suite whose result depends on when it ran is not
    evidence of anything.

    Only the time of day is pinned. The date stays real, so anything measured
    in days from today — deadlines, review intervals — keeps working.
    """
    zone = ZoneInfo("Africa/Nairobi")
    pinned = datetime.now(UTC).astimezone(zone).replace(hour=9, minute=0, second=0, microsecond=0)
    monkeypatch.setattr("app.planner.service._now", lambda: pinned.astimezone(UTC))
    return pinned
