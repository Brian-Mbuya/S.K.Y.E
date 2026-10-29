"""Knowledge records and the weekly reading (Brief v2, milestone 3).

Done when: a record goes proposed → confirmed through his answer, and an expired record no longer
steers anything (the phone skips a record past ``review_at``; a new timetable sets it to now).
"""

from __future__ import annotations

from collections.abc import AsyncIterator, Iterator
from datetime import UTC, datetime, time, timedelta
from typing import Any

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app.auth.jwt import mint_token
from app.config import Settings, get_settings
from app.db import Base, get_session
from app.learning import records, weekly
from app.learning.reflect import Digest, HomeStretch, Stay, run_backlog
from app.learning.weekly import WeekQuestion, WeekReading, candidates, run_week, week_of
from app.main import app
from app.models import Course, KnowledgeRecord, TimetableEvent, WeekReflection

USER = "brian"
# Sunday 18 Oct 2026, 20:00 in Nairobi: the week of Mon 12 Oct is ready.
SUNDAY_EVENING = datetime(2026, 10, 18, 17, 0, tzinfo=UTC)


def _cool(now: datetime) -> Any:
    return lambda: {
        "at": (now - timedelta(seconds=20)).isoformat(),
        "ollama_up": True,
        "temperature_c": 40,
    }


def _day(n: int, *, games: int = 150, kings: bool = False) -> Digest:
    """Mon 12 Oct + n: a class day with an evening of games, and Kings on some days."""
    names = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]
    stays = (
        [Stay(place="KINGS", start="13:10", end="14:40", minutes=90, apps={"game": 55})]
        if kings
        else []
    )
    return Digest(
        day=f"{names[n]} {12 + n} Oct 2026",
        stays=stays,
        home=[HomeStretch(key="classday|EVENING", minutes=200, apps={"game": games, "social": 20})],
        open=["band:classday|EVENING", "place:KINGS"],
    )


@pytest.fixture
def world() -> Iterator[tuple[TestClient, Any, dict[str, str]]]:
    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )
    sessions = async_sessionmaker(engine, expire_on_commit=False)
    made = False

    async def _session() -> AsyncIterator[AsyncSession]:
        nonlocal made
        if not made:
            async with engine.begin() as c:
                await c.run_sync(Base.metadata.create_all)
            made = True
        async with sessions() as s:
            yield s

    previous = app.dependency_overrides.get(get_session)
    app.dependency_overrides[get_session] = _session
    headers = {"Authorization": f"Bearer {mint_token(get_settings(), subject=USER)}"}
    try:
        client = TestClient(app)
        # The tables exist before a test touches sessions directly.
        client.get("/learning/records", headers=headers)
        yield client, sessions, headers
    finally:
        if previous is not None:
            app.dependency_overrides[get_session] = previous
        else:
            del app.dependency_overrides[get_session]


async def _guessing(
    _s: AsyncSession, _st: Settings, _u: str, d: Digest
) -> tuple[str, list[dict[str, str]], str]:
    return (
        "A day.",
        [{"key": "band:classday|EVENING", "value": "Gaming", "because": "games 150 min"}],
        "fake-model",
    )


def _post(client: TestClient, headers: dict[str, str], n: int, d: Digest) -> None:
    body = {"digest_id": f"digest:2026-10-{12 + n}", "digest": d.model_dump()}
    assert client.post("/learning/digests", headers=headers, json=body).status_code == 200


@pytest.mark.asyncio
async def test_a_days_guess_is_a_record_and_his_answer_confirms_it(
    world: tuple[TestClient, Any, dict[str, str]],
) -> None:
    client, sessions, headers = world
    _post(client, headers, 0, _day(0))
    now = datetime(2026, 10, 13, 9, 0, tzinfo=UTC)
    await run_backlog(
        sessions, get_settings(), USER, status=_cool(now), reflector=_guessing,
        now=lambda: now, settle_s=0,
    )  # fmt: skip
    got = client.get("/learning/records", headers=headers).json()
    assert len(got) == 1
    r = got[0]
    assert (r["key"], r["value"], r["status"], r["kind"]) == (
        "band:classday|EVENING",
        "Gaming",
        "proposed",
        "preference",
    )
    assert r["claim"] == "class-day evening (17:00–21:00) at home: Gaming (games 150 min)"
    assert r["evidence"] == [
        "- class-day evening block (17:00–21:00): 3 h 20 min of it at home; "
        "on the phone: games 150 min, social apps 20 min"
    ]
    assert datetime.fromisoformat(r["review_at"]) == now + records.REVIEW_DAY
    # Reading the day again replaces its guess rather than adding one.
    changed = _day(0, games=160)
    _post(client, headers, 0, changed)
    await run_backlog(
        sessions, get_settings(), USER, status=_cool(now), reflector=_guessing,
        now=lambda: now, settle_s=0,
    )  # fmt: skip
    assert len(client.get("/learning/records", headers=headers).json()) == 1
    # His answer: the guess was right.
    done = client.post(
        "/learning/records/answer",
        headers=headers,
        json={"key": "band:classday|EVENING", "value": "gaming"},
    )
    assert done.json() == {"confirmed": 1, "rejected": 0}
    assert client.get("/learning/records", headers=headers).json()[0]["status"] == "confirmed"
    # A resend finds nothing left to answer; a later reading of the day keeps his answer.
    again = client.post(
        "/learning/records/answer",
        headers=headers,
        json={"key": "band:classday|EVENING", "value": "Gaming"},
    )
    assert again.json() == {"confirmed": 0, "rejected": 0}
    _post(client, headers, 0, _day(0, games=170))
    await run_backlog(
        sessions, get_settings(), USER, status=_cool(now), reflector=_guessing,
        now=lambda: now, settle_s=0,
    )  # fmt: skip
    statuses = [x["status"] for x in client.get("/learning/records", headers=headers).json()]
    assert statuses == ["confirmed"]


@pytest.mark.asyncio
async def test_a_wrong_guess_is_rejected_by_his_answer(
    world: tuple[TestClient, Any, dict[str, str]],
) -> None:
    client, sessions, headers = world
    _post(client, headers, 0, _day(0))
    now = datetime(2026, 10, 13, 9, 0, tzinfo=UTC)
    await run_backlog(
        sessions, get_settings(), USER, status=_cool(now), reflector=_guessing,
        now=lambda: now, settle_s=0,
    )  # fmt: skip
    done = client.post(
        "/learning/records/answer",
        headers=headers,
        json={"key": "band:classday|EVENING", "value": "Studying"},
    )
    assert done.json() == {"confirmed": 0, "rejected": 1}


@pytest.mark.asyncio
async def test_a_new_timetable_sends_home_block_guesses_back_for_review(
    world: tuple[TestClient, Any, dict[str, str]],
) -> None:
    client, sessions, headers = world
    async with sessions() as s:
        course = Course(user_id=USER, code="COSC 428", title="OS Design", semester="Y4S1")
        s.add(course)
        await s.flush()
        s.add(
            TimetableEvent(
                user_id=USER,
                course_id=course.id,
                weekday=2,
                start_time=time(10),
                end_time=time(13),
            )
        )
        await s.commit()
    client.get("/learning/records", headers=headers)  # the timetable as it stands, remembered
    _post(client, headers, 0, _day(0, kings=True))
    now = datetime.now(UTC)

    async def both(
        _s: AsyncSession, _st: Settings, _u: str, d: Digest
    ) -> tuple[str, list[dict[str, str]], str]:
        return (
            "A day.",
            [
                {"key": "band:classday|EVENING", "value": "Gaming", "because": ""},
                {"key": "place:KINGS", "value": "Hanging out", "because": ""},
            ],
            "fake-model",
        )

    await run_backlog(
        sessions, get_settings(), USER, status=_cool(now), reflector=both,
        now=lambda: now, settle_s=0,
    )  # fmt: skip
    before = {
        r["key"]: r["review_at"] for r in client.get("/learning/records", headers=headers).json()
    }
    assert all(datetime.fromisoformat(v) > now for v in before.values())
    # A new semester: COSC 428 moves to Thursday.
    async with sessions() as s:
        row = (await s.execute(select(TimetableEvent))).scalar_one()
        row.weekday = 3
        await s.commit()
    after = {
        r["key"]: r["review_at"] for r in client.get("/learning/records", headers=headers).json()
    }
    assert datetime.fromisoformat(after["band:classday|EVENING"]) <= datetime.now(UTC)
    assert after["place:KINGS"] == before["place:KINGS"]  # a place is not a timetable's


def test_the_week_counts_its_patterns_before_any_model_reads_it() -> None:
    week = [_day(n, kings=n in (0, 2, 4)) for n in range(5)] + [_day(5, games=30)]
    cands = {c.key: c for c in candidates(week)}
    assert cands["band:classday|EVENING"].lead == "Gaming"
    assert len(cands["band:classday|EVENING"].days) == 6  # Saturday's 30 min still a day of it
    assert cands["band:classday|EVENING"].days[0] == (
        "Mon: 3 h 20 min at home; on the phone: games 150 min, social apps 20 min"
    )
    # A block back on three days with nothing leading is still a pattern to look at, unled.
    social = [
        d.model_copy(
            update={"home": [HomeStretch(key="classday|EVENING", minutes=200, apps={"social": 90})]}
        )
        for d in week[:3]
    ]
    assert [(c.key, c.lead) for c in candidates(social)] == [("band:classday|EVENING", None)]
    assert cands["place:KINGS"].lead == "Hanging out" and len(cands["place:KINGS"].days) == 3
    # Two days is not a pattern; a key he has answered (no longer open) is never counted.
    assert "place:KINGS" not in {c.key for c in candidates(week[:2])}
    closed = [d.model_copy(update={"open": ["place:KINGS"]}) for d in week]
    assert "band:classday|EVENING" not in {c.key for c in candidates(closed)}


def test_the_week_is_ready_from_sunday_evening_his_time() -> None:
    from zoneinfo import ZoneInfo

    nairobi = ZoneInfo("Africa/Nairobi")
    assert str(week_of(SUNDAY_EVENING, nairobi)) == "2026-10-12"
    sunday_noon = datetime(2026, 10, 18, 9, 0, tzinfo=UTC)
    assert str(week_of(sunday_noon, nairobi)) == "2026-10-05"
    monday = datetime(2026, 10, 19, 6, 0, tzinfo=UTC)
    assert str(week_of(monday, nairobi)) == "2026-10-12"


@pytest.mark.asyncio
async def test_a_week_is_read_once_and_its_belief_becomes_a_routine_record(
    world: tuple[TestClient, Any, dict[str, str]],
) -> None:
    client, sessions, headers = world
    for n in range(6):
        _post(client, headers, n, _day(n, kings=n in (0, 2, 4)))
    asked: list[int] = []

    async def reader(
        _s: AsyncSession, _st: Settings, week: list[Digest], cands: list[weekly.Candidate]
    ) -> tuple[WeekReading, str]:
        asked.append(len(week))
        return (
            WeekReading(
                summary="Five evenings of games.",
                questions=[
                    WeekQuestion(
                        key="band:classday|EVENING",
                        value="Gaming",
                        claim="Games filled your evenings Monday to Friday, 150 min each.",
                    ),
                    WeekQuestion(key="place:LIBRARY", value="Studying", claim="Not counted."),
                    WeekQuestion(key="place:KINGS", value="Partying", claim="Not a listed value."),
                ],
            ),
            "fake-model",
        )

    got = await run_week(
        sessions, get_settings(), USER, status=_cool(SUNDAY_EVENING), reader=reader,
        now=lambda: SUNDAY_EVENING,
    )  # fmt: skip
    assert got == "week:2026-10-12" and asked == [6]
    rows = client.get("/learning/records", headers=headers).json()
    assert [(r["key"], r["value"], r["kind"], r["source"]) for r in rows] == [
        ("band:classday|EVENING", "Gaming", "routine", "week:2026-10-12")
    ]
    assert rows[0]["evidence"][0] == (
        "Mon: 3 h 20 min at home; on the phone: games 150 min, social apps 20 min"
    )
    assert datetime.fromisoformat(rows[0]["review_at"]) == SUNDAY_EVENING + records.REVIEW_WEEK
    # Once: the next tick does nothing.
    assert (
        await run_week(
            sessions,
            get_settings(),
            USER,
            status=_cool(SUNDAY_EVENING),
            reader=reader,
            now=lambda: SUNDAY_EVENING,
        )  # fmt: skip
        is None
    )
    assert asked == [6]


@pytest.mark.asyncio
async def test_a_thin_week_is_done_without_the_model(
    world: tuple[TestClient, Any, dict[str, str]],
) -> None:
    client, sessions, headers = world
    _post(client, headers, 0, _day(0))
    _post(client, headers, 1, _day(1))

    async def never(*_a: Any) -> tuple[WeekReading, str]:
        raise AssertionError("no model for two days")

    got = await run_week(
        sessions, get_settings(), USER, status=_cool(SUNDAY_EVENING), reader=never,
        now=lambda: SUNDAY_EVENING,
    )  # fmt: skip
    assert got == "week:2026-10-12"
    async with sessions() as s:
        row = (await s.execute(select(WeekReflection))).scalar_one()
        assert row.result["days"] == 2 and row.result["candidates"] == 0
        assert (await s.execute(select(KnowledgeRecord))).scalars().all() == []
