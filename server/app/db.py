"""Async SQLAlchemy engine, session factory, and FastAPI session dependency.

No tables are defined yet (M0). ``Base`` exists so future models and Alembic
autogenerate have a shared metadata to hang off.
"""

from collections.abc import AsyncGenerator

from sqlalchemy.ext.asyncio import (
    AsyncSession,
    async_sessionmaker,
    create_async_engine,
)
from sqlalchemy.orm import DeclarativeBase

from app.config import get_settings


class Base(DeclarativeBase):
    """Declarative base shared by all ORM models (none yet)."""


_settings = get_settings()

# Creating the engine does not open a connection; that happens lazily on first
# use, so importing this module never requires a live database.
engine = create_async_engine(_settings.database_url, echo=False, future=True)

SessionLocal = async_sessionmaker(engine, expire_on_commit=False)


async def get_session() -> AsyncGenerator[AsyncSession, None]:
    async with SessionLocal() as session:
        yield session
