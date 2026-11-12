"""A name in his world is looked up by the term alone, kept with its source and an expiry
(2026-11-03).
"""

from __future__ import annotations

from datetime import UTC, datetime, timedelta

import pytest
from fastapi.testclient import TestClient
from sqlalchemy.ext.asyncio import AsyncSession

from app import knowledge_terms
from app.auth.jwt import mint_token
from app.config import get_settings
from app.knowledge_terms import known_lines, lookup, term_ok
from app.talk import TalkIn, render

ROTARACT = (
    "Rotaract is a Rotary-sponsored service club for young adults aged 18 and older.",
    "https://en.wikipedia.org/wiki/Rotaract",
)


def test_only_a_name_may_leave_for_the_web() -> None:
    assert term_ok("Rotaract")
    assert term_ok("GDG Chuka")
    assert not term_ok("Paste number alafu uwashe usiku huu sasa")  # a line, not a name
    assert not term_ok("+254 743 125012")
    assert not term_ok("brian@example.com")
    assert not term_ok("x")


@pytest.mark.asyncio
async def test_looked_up_once_then_kept_until_it_expires(db_session: AsyncSession) -> None:
    asked: list[str] = []

    async def web(term: str) -> tuple[str, str] | None:
        asked.append(term)
        return ROTARACT if term == "Rotaract" else None

    now = datetime(2026, 11, 3, 12, tzinfo=UTC)
    rows = await lookup(
        db_session,
        "u1",
        [
            "Rotaract",
            "  Rotaract ",
            "Paste number alafu uwashe usiku huu sasa",
            "Hollime Residents",
        ],
        now=now,
        get=web,
    )
    assert [r.term for r in rows] == ["Rotaract", "Rotaract", "Hollime Residents"]
    assert rows[0].source == ROTARACT[1]
    assert rows[2].summary == ""  # nothing found is kept too, so it is not asked every day
    assert asked == ["Rotaract", "Hollime Residents"]
    await lookup(db_session, "u1", ["Rotaract"], now=now + timedelta(days=29), get=web)
    assert asked.count("Rotaract") == 1
    await lookup(db_session, "u1", ["Rotaract"], now=now + timedelta(days=31), get=web)
    assert asked.count("Rotaract") == 2


@pytest.mark.asyncio
async def test_the_p4_is_told_what_a_name_it_meets_is(db_session: AsyncSession) -> None:
    async def web(term: str) -> tuple[str, str] | None:
        return ROTARACT

    now = datetime(2026, 11, 3, 12, tzinfo=UTC)
    await lookup(db_session, "u1", ["Rotaract"], now=now, get=web)
    lines = await known_lines(db_session, "u1", "Should I go to rotaract tonight?", now=now)
    assert lines == ["Rotaract: " + ROTARACT[0]]
    assert await known_lines(db_session, "u1", "What's next?", now=now) == []
    system = render(
        TalkIn(
            text="Should I go to rotaract tonight?",
            now="2026-11-03T18:00:00+03:00",
            briefing="Rotaract 19:00",
        ),
        None,
        terms=lines,
    )[0]["content"]
    assert "WHAT THESE NAMES ARE" in system and "service club" in system


def test_the_endpoint_needs_his_token_and_returns_the_terms(
    client: TestClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    async def web(term: str) -> tuple[str, str] | None:
        return ROTARACT

    monkeypatch.setattr(knowledge_terms, "fetch", web)
    assert client.post("/knowledge/terms", json={"terms": ["Rotaract"]}).status_code in (401, 403)
    headers = {"Authorization": f"Bearer {mint_token(get_settings(), subject='brian-terms')}"}
    got = client.post(
        "/knowledge/terms", headers=headers, json={"terms": ["Rotaract", "+254 743 125012"]}
    ).json()
    assert [g["term"] for g in got] == ["Rotaract"]
    assert got[0]["source"] == ROTARACT[1]


def test_a_page_counts_only_when_it_is_about_that_name() -> None:
    # The first run on his phone (2026-11-03).
    assert knowledge_terms.about(
        "Rotaract",
        "Rotaract",
        "Rotaract originally began as a Rotary International youth program in 1968.",
    )
    assert not knowledge_terms.about("Church", "Church", "Church may refer to:")
    assert not knowledge_terms.about(
        "Daniel's family",
        "Daniels family murders",
        "The Daniels family murders occurred on December 4.",
    )
    assert knowledge_terms.organisation("GDG Chuka") and knowledge_terms.organisation("Rotaract")
    assert not knowledge_terms.organisation("Friends") and not knowledge_terms.organisation(
        "Daniel's family"
    )


@pytest.mark.asyncio
async def test_rows_kept_before_the_check_are_never_said(db_session: AsyncSession) -> None:
    now = datetime(2026, 11, 3, 12, tzinfo=UTC)
    bad = {
        "Friends": (
            "Friends is an American television sitcom.",
            "https://en.wikipedia.org/wiki/Friends",
        ),
        "Daniel's family": (
            "The Daniels family murders occurred on December 4.",
            "https://en.wikipedia.org/wiki/Daniels_family_murders",
        ),
        "Church": ("Church may refer to:", "https://en.wikipedia.org/wiki/Church"),
        "Rotaract": ROTARACT,
    }

    async def web(term: str) -> tuple[str, str] | None:
        return bad[term]

    await lookup(db_session, "u1", list(bad), now=now, get=web)
    lines = await known_lines(
        db_session, "u1", "Friends, Daniel's family and Church, then Rotaract", now=now
    )
    assert lines == ["Rotaract: " + ROTARACT[0]]
