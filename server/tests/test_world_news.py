"""The news that could change his day (2026-10-20): read from the feeds, sorted, kept 48 hours."""

from collections.abc import AsyncIterator, Iterator
from datetime import UTC, datetime, timedelta

import pytest
from fastapi.testclient import TestClient
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app import world_news
from app.auth.jwt import mint_token
from app.config import get_settings
from app.db import Base, get_session
from app.main import app

FEED = """<?xml version="1.0"?><rss><channel><title>The Standard Kenya</title>
<item><title>Lecturers announce a nationwide strike from Monday</title><link>https://example.ke/a</link>
<pubDate>Tue, 20 Oct 2026 08:00:00 +0300</pubDate></item>
<item><title>  Fuel prices   rise by KSh 5 a litre </title>
<pubDate>Tue, 20 Oct 2026 06:00:00 +0300</pubDate></item>
<item><title>Celebrity wedding in Nairobi</title></item>
<item><title></title></item>
</channel></rss>"""


def test_a_feed_is_read_into_titles_links_and_times() -> None:
    items = world_news.parse(FEED)
    assert [t for t, _, _ in items] == [
        "Lecturers announce a nationwide strike from Monday",
        "Fuel prices rise by KSh 5 a litre",
        "Celebrity wedding in Nairobi",
    ]
    assert items[0][1] == "https://example.ke/a"
    assert items[0][2] == datetime(2026, 10, 20, 5, 0, tzinfo=UTC)
    assert world_news.parse("not xml") == []


def test_without_the_model_the_words_sort_them() -> None:
    assert (
        world_news.kind_by_words("Lecturers announce a nationwide strike from Monday") == "strike"
    )
    assert world_news.kind_by_words("HELB loans released to university students") == "university"
    assert world_news.kind_by_words("Fuel prices rise by KSh 5 a litre") == "transport"
    assert world_news.kind_by_words("Kenya Power announces outages in Meru") == "power_water"
    assert world_news.kind_by_words("Celebrity wedding in Nairobi") is None


@pytest.fixture
def sessions() -> async_sessionmaker[AsyncSession]:
    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )
    return async_sessionmaker(engine, expire_on_commit=False)


@pytest.fixture
def client(sessions: async_sessionmaker[AsyncSession]) -> Iterator[TestClient]:
    async def _session() -> AsyncIterator[AsyncSession]:
        async with sessions.kw["bind"].begin() as connection:
            await connection.run_sync(Base.metadata.create_all)
        async with sessions() as session:
            yield session

    app.dependency_overrides[get_session] = _session
    try:
        yield TestClient(app)
    finally:
        del app.dependency_overrides[get_session]


async def test_refresh_keeps_what_matters_and_the_phone_reads_it(
    client: TestClient, sessions: async_sessionmaker[AsyncSession], monkeypatch: pytest.MonkeyPatch
) -> None:
    # The phone's read keeps 48 h by the real clock, so the news is dated by it.
    now = datetime.now(UTC).replace(microsecond=0)
    old = now - timedelta(days=3)

    async def fake_fetch(_client: object) -> list[tuple[str, str | None, datetime | None]]:
        return [
            ("Lecturers announce a nationwide strike from Monday", None, now),
            ("Floods close the Chuka road", None, old),
            ("Celebrity wedding", None, now),
        ]

    monkeypatch.setattr(world_news, "fetch", fake_fetch)
    async with sessions.kw["bind"].begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    settings = get_settings()
    async with sessions() as session:
        items = await world_news.refresh(session, settings, settings.jarvis_user_id, now=now)
        await session.commit()
    # No model in the test database: the words sorted them; the three-day-old one is gone.
    assert [(i.title, i.kind) for i in items] == [
        ("Lecturers announce a nationwide strike from Monday", "strike")
    ]
    headers = {"Authorization": f"Bearer {mint_token(settings, subject=settings.jarvis_user_id)}"}
    body = client.get("/world/news", headers=headers).json()
    assert [i["title"] for i in body["items"]] == [
        "Lecturers announce a nationwide strike from Monday"
    ]
