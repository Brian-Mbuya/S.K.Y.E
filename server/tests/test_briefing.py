"""The morning brief (ambient pivot, phase 5): one model job, nobody waiting.

What these defend: the facts come from rows and are stored beside the text;
a model that is missing or fails still leaves true sentences behind; there is
one brief a day and none before five; and Today can tell a stale one.
"""

from __future__ import annotations

from collections.abc import AsyncIterator, Iterator
from datetime import UTC, date, datetime, time, timedelta
from typing import Any
from zoneinfo import ZoneInfo

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app.auth.jwt import mint_token
from app.briefing.service import (
    BRIEF_AFTER_HOUR,
    DETERMINISTIC,
    BriefText,
    gather,
    plain_text,
    write_brief,
)
from app.config import get_settings
from app.db import Base, get_session
from app.main import app
from app.models import Assessment, Course, DailyBrief, Memory, StudySession, TimetableEvent

NAIROBI = ZoneInfo("Africa/Nairobi")
DAY = date(2026, 9, 9)  # a Wednesday
MORNING = datetime(2026, 9, 9, 5, 30, tzinfo=NAIROBI).astimezone(UTC)


class _Brain:
    """Returns a fixed brief, or raises, and remembers what it was asked."""

    def __init__(self, text: str | None = "Two classes today. CAT on Friday.") -> None:
        self.text = text
        self.calls: list[dict[str, Any]] = []

    async def reason(self, messages: Any, *, response_model: Any = None, **kwargs: Any) -> Any:
        self.calls.append({"messages": messages, "role": kwargs.get("role")})
        if self.text is None:
            raise RuntimeError("model down")
        return BriefText(text=self.text)


async def _semester(session: AsyncSession) -> None:
    course = Course(id="c-451", user_id="brian", code="COSC 451", title="Databases", semester="S1")
    session.add(course)
    await session.flush()
    session.add(
        TimetableEvent(
            user_id="brian",
            course_id=course.id,
            weekday=DAY.weekday(),
            start_time=time(13, 0),
            end_time=time(16, 0),
            venue="LT1",
        )
    )
    session.add(
        Assessment(
            user_id="brian",
            course_id=course.id,
            kind="CAT",
            title="CAT 1",
            weight=30.0,
            assessment_date=DAY + timedelta(days=2),
        )
    )
    session.add(
        StudySession(
            user_id="brian",
            outcome="completed",
            planned_minutes=60,
            actual_minutes=50,
            created_at=MORNING - timedelta(days=2),
        )
    )
    session.add(
        StudySession(
            user_id="brian",
            outcome="skipped",
            planned_minutes=60,
            actual_minutes=0,
            created_at=MORNING - timedelta(days=1),
        )
    )
    await session.commit()


async def test_the_facts_come_from_rows(db_session: AsyncSession) -> None:
    await _semester(db_session)
    facts = await gather(db_session, "brian", day=DAY, zone=NAIROBI)
    assert facts["weekday"] == "Wednesday"
    assert facts["classes"] == [{"label": "COSC 451", "start": "13:00", "end": "16:00"}]
    assert facts["deadlines"][0]["what"] == "CAT 1"
    assert facts["deadlines"][0]["in_days"] == 2
    assert facts["last_7_days"] == {"completed": 1, "partial": 0, "skipped": 1, "minutes": 50}
    assert facts["reviews_due"] == 0


async def test_the_plain_brief_is_the_facts_as_sentences(db_session: AsyncSession) -> None:
    await _semester(db_session)
    facts = await gather(db_session, "brian", day=DAY, zone=NAIROBI)
    assert plain_text(facts) == (
        "Wednesday: 1 class — COSC 451 13:00–16:00. "
        "Due this week: CAT 1 (COSC 451) in 2 days, 30%. "
        "Last 7 days: 1 block done, 1 skipped, 50 min."
    )
    assert plain_text({**facts, "classes": [], "deadlines": []}) == (
        "Wednesday: no classes. Last 7 days: 1 block done, 1 skipped, 50 min."
    )


async def test_the_model_writes_it_and_the_facts_are_kept_beside_it(
    db_session: AsyncSession,
) -> None:
    await _semester(db_session)
    brain = _Brain()
    row = await write_brief(db_session, "brian", brain=brain, now=MORNING)  # type: ignore[arg-type]
    assert row is not None
    assert row.text == "Two classes today. CAT on Friday."
    assert row.model == "model" and row.error is None
    assert row.inputs["classes"][0]["label"] == "COSC 451"
    assert brain.calls[0]["role"] == "cheap", "the cheap role: nobody is waiting on it"
    assert "COSC 451" in str(brain.calls[0]["messages"][-1]["content"])


async def test_the_brief_is_written_in_his_voice_when_he_has_said_what_that_is(
    db_session: AsyncSession,
) -> None:
    await _semester(db_session)
    db_session.add(
        Memory(
            user_id="brian",
            content="user profile · communication preferences · style: Direct, Plainspoken, Warm",
            kind="profile",
        )
    )
    await db_session.commit()
    brain = _Brain()
    await write_brief(db_session, "brian", brain=brain, now=MORNING)  # type: ignore[arg-type]
    system = brain.calls[0]["messages"][0]["content"]
    assert "How he wants to be spoken to" in system
    assert "Direct, Plainspoken, Warm" in system


async def test_a_failed_model_leaves_true_sentences_and_says_why(
    db_session: AsyncSession,
) -> None:
    await _semester(db_session)
    row = await write_brief(db_session, "brian", brain=_Brain(text=None), now=MORNING)  # type: ignore[arg-type]
    assert row is not None
    assert row.model == DETERMINISTIC
    assert row.error and "model down" in row.error
    assert row.text.startswith("Wednesday: 1 class")
    none = await write_brief(db_session, "brian", brain=None, now=MORNING, force=True)
    assert none is not None and none.error == "no model available"


async def test_an_empty_day_is_written_plainly_and_the_model_is_not_asked(
    db_session: AsyncSession,
) -> None:
    """The first live brief invented deadlines from an empty day. Never again."""
    brain = _Brain(text="All deadlines are due.")
    row = await write_brief(db_session, "brian", brain=brain, now=MORNING)  # type: ignore[arg-type]
    assert row is not None
    assert row.text == "Wednesday: no classes."
    assert row.model == DETERMINISTIC and row.error is None
    assert brain.calls == [], "nothing to phrase, so no call"


async def test_a_brief_that_ignores_the_limit_is_not_trusted(db_session: AsyncSession) -> None:
    await _semester(db_session)
    brain = _Brain(text="word " * 200)
    row = await write_brief(db_session, "brian", brain=brain, now=MORNING)  # type: ignore[arg-type]
    assert row is not None and row.model == DETERMINISTIC and row.error == "model brief too long"


async def test_one_brief_a_day_and_none_before_five(db_session: AsyncSession) -> None:
    await _semester(db_session)
    early = datetime(2026, 9, 9, BRIEF_AFTER_HOUR - 1, 50, tzinfo=NAIROBI).astimezone(UTC)
    assert await write_brief(db_session, "brian", brain=_Brain(), now=early) is None  # type: ignore[arg-type]

    first = await write_brief(db_session, "brian", brain=_Brain(), now=MORNING)  # type: ignore[arg-type]
    assert first is not None
    later = MORNING + timedelta(hours=6)
    assert await write_brief(db_session, "brian", brain=_Brain("again"), now=later) is None  # type: ignore[arg-type]
    rows = (await db_session.execute(select(DailyBrief))).scalars().all()
    assert len(rows) == 1 and rows[0].text == "Two classes today. CAT on Friday."

    forced = await write_brief(db_session, "brian", brain=_Brain("again"), now=later, force=True)  # type: ignore[arg-type]
    assert forced is not None and forced.text == "again"
    assert len((await db_session.execute(select(DailyBrief))).scalars().all()) == 1


@pytest.fixture
def api() -> Iterator[TestClient]:
    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )

    async def _session() -> AsyncIterator[AsyncSession]:
        async with engine.begin() as connection:
            await connection.run_sync(Base.metadata.create_all)
        async with async_sessionmaker(engine, expire_on_commit=False)() as session:
            yield session

    previous = app.dependency_overrides.get(get_session)
    app.dependency_overrides[get_session] = _session
    try:
        yield TestClient(app)
    finally:
        if previous is not None:
            app.dependency_overrides[get_session] = previous
        else:
            del app.dependency_overrides[get_session]


def test_today_reads_the_stored_brief_and_knows_when_it_is_stale(api: TestClient) -> None:
    headers = {"Authorization": f"Bearer {mint_token(get_settings(), subject='brian')}"}
    assert api.get("/brief/today", headers=headers).status_code == 404

    async def _seed() -> None:
        override = app.dependency_overrides[get_session]
        async for session in override():
            session.add(
                DailyBrief(
                    user_id="brian",
                    brief_date=date(2026, 1, 1),
                    text="Old news.",
                    model="model",
                    inputs={"classes": []},
                )
            )
            await session.commit()

    import asyncio

    asyncio.run(_seed())
    response = api.get("/brief/today", headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["text"] == "Old news."
    assert body["stale"] is True, "yesterday's true sentences, but say so"
    assert body["date"] == "2026-01-01"
