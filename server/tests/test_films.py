"""Films: the bar is code's, the P4 only says what kind of story it is, his list is matched honestly
(2026-11-04).
"""

from __future__ import annotations

import gzip
from datetime import UTC, datetime, timedelta
from typing import Any

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import mint_token
from app.config import get_settings
from app.films import catalog, judge, slate
from app.films.catalog import Index, Row, norm, passes, split_year
from app.models import FilmFeedback, FilmTitle

NOW = datetime(2026, 11, 4, 12, tzinfo=UTC)


def _row(imdb_id: str, title: str, year: int, kind: str, rating: float, votes: int) -> Row:
    return Row(imdb_id, kind, title, norm(title), year, rating, votes)


CATALOG = Index(
    [
        _row("tt1", "Memento", 2000, "movie", 8.4, 1465707),
        _row("tt2", "Hannibal", 2001, "movie", 6.8, 318452),
        _row("tt3", "Hannibal", 2013, "series", 8.5, 316097),
        _row("tt4", "The Nice Guys", 2016, "movie", 7.4, 427692),
        _row("tt5", "Devilman: Crybaby", 2018, "series", 7.6, 37542),
        _row("tt6", "Puss in Boots", 2011, "movie", 6.6, 216306),
        _row("tt7", "Puss in Boots: The Last Wish", 2022, "movie", 7.9, 300000),
        _row("tt8", "The Unusual Suspects", 2021, "series", 6.9, 1435),
        _row("tt9", "The Usual Suspects", 1995, "movie", 8.5, 1200000),
        _row("tt10", "Takopi's Original Sin", 2025, "series", 8.4, 9000),
        _row("tt11", "King Arthur: Legend of the Sword", 2017, "movie", 6.7, 250000),
        _row(
            "tt12",
            "The Chronicles of Narnia: The Lion, the Witch and the Wardrobe",
            2005,
            "movie",
            6.9,
            450000,
        ),
        _row("tt13", "Pride & Prejudice", 2005, "movie", 7.8, 350000),
    ]
)


def test_the_bar_is_strict_and_the_same_for_movies_and_series() -> None:
    assert passes(7.5) and passes(8.8)
    assert not passes(7.49) and not passes(None)
    # Brian, 2026-11-04: Devilman Crybaby (7.6) passes now the series bar is 7.5; The Nice Guys
    # (7.4) does not.
    assert CATALOG.match("Devil man crybaby", False).status == "pass"
    assert CATALOG.match("the nice guys", False).status == "below"


def test_his_list_is_matched_with_his_spellings() -> None:
    assert CATALOG.match("memento", False).row.imdb_id == "tt1"
    assert CATALOG.match("pride and prejudice", False).row.imdb_id == "tt13"
    assert CATALOG.match("takopi originals sin", False).row.imdb_id == "tt10"
    assert CATALOG.match("Romcoms", False).status == "taste"
    assert CATALOG.match("Green lantern:2026", False).status == "unknown"
    assert (
        CATALOG.match("King Arthur:2017", False).row.imdb_id == "tt11"
    )  # his year finds the sequel-titled one
    assert split_year("King Arthur:2017") == ("King Arthur", 2017)


def test_which_one_he_means_is_his_to_say_when_the_bar_turns_on_it() -> None:
    hannibal = CATALOG.match("Hannibal", False)
    assert hannibal.status == "ask" and {c.imdb_id for c in hannibal.choices} == {"tt2", "tt3"}
    assert CATALOG.match("puss in boots", False).status == "ask"
    usual = CATALOG.match("The unusual suspects", True)
    assert usual.status == "ask" and usual.choices[0].imdb_id == "tt9"
    assert CATALOG.match("chronicles", False).status == "ask"
    # His answer settles it, and the bar still holds.
    assert CATALOG.match("Hannibal", False, "tt3").status == "pass"
    assert CATALOG.match("Hannibal", False, "tt2").status == "below"


def _tsv(rows: list[str]) -> list[bytes]:
    return [gzip.compress(("\n".join(rows) + "\n").encode())]


def test_the_datasets_are_read_by_stream_and_only_stories_are_kept() -> None:
    rated = catalog.read_ratings(
        catalog.rows_of(
            _tsv(
                [
                    "tconst\taverageRating\tnumVotes",
                    "tt1\t8.4\t1465707",
                    "tt2\t9.9\t12",
                    "tt3\t7.6\t5000",
                    "tt4\t9.0\t9000",
                    "tt5\t8.0\t9000",
                ]
            )
        )
    )
    assert set(rated) == {"tt1", "tt3", "tt4", "tt5"}  # 12 votes is nobody's opinion
    head = (
        "tconst\ttitleType\tprimaryTitle\toriginalTitle\tisAdult\tstartYear\tendYear"
        "\truntimeMinutes\tgenres"
    )
    titles = catalog.read_titles(
        catalog.rows_of(
            _tsv(
                [
                    head,
                    "tt1\tmovie\tMemento\tMemento\t0\t2000\t\\N\t113\tMystery,Thriller",
                    "tt3\ttvMiniSeries\tDevilman: Crybaby\tx\t0\t2018\t2018\t25\tAnimation",
                    "tt4\tmovie\tSome Doc\tx\t0\t2010\t\\N\t90\tDocumentary",
                    "tt5\tmovie\tNope\tx\t1\t2010\t\\N\t\\N\tDrama",
                ]
            )
        ),
        rated,
    )
    assert [(t["imdb_id"], t["kind"], t["runtime_min"]) for t in titles] == [
        ("tt1", "movie", 113),
        ("tt3", "series", 25),
    ]


@pytest.mark.asyncio
async def test_ratings_are_weekly_titles_monthly_and_a_new_rating_is_taken(
    db_session: AsyncSession,
) -> None:
    asked: list[str] = []
    rating = {"v": "8.4"}

    def download(url: str) -> list[dict[str, str]]:
        asked.append("ratings" if url == catalog.RATINGS_URL else "titles")
        if url == catalog.RATINGS_URL:
            return [{"tconst": "tt1", "averageRating": rating["v"], "numVotes": "2000"}]
        return [
            {
                "tconst": "tt1",
                "titleType": "movie",
                "primaryTitle": "Memento",
                "isAdult": "0",
                "startYear": "2000",
                "runtimeMinutes": "113",
                "genres": "Mystery",
            }
        ]

    assert await catalog.refresh(db_session, "u1", now=NOW, download=download) == {
        "added": 1,
        "changed": 0,
    }
    assert asked == ["ratings", "titles"]
    assert (
        await catalog.refresh(db_session, "u1", now=NOW + timedelta(days=6), download=download)
        is None
    )
    rating["v"] = "7.4"
    await catalog.refresh(db_session, "u1", now=NOW + timedelta(days=8), download=download)
    assert asked == ["ratings", "titles", "ratings"]
    row = (
        await db_session.execute(select(FilmTitle).execution_options(populate_existing=True))
    ).scalar_one()
    assert row.rating == 7.4


def test_the_plot_keeps_its_ending_and_only_top_traits_count() -> None:
    plot = "start " * 500 + "and then he dies at the very end"
    assert plot_ends(judge.plot_for_model(plot))
    assert judge.strengths(["romance", "funny", "twist", "comfort"]) == {
        "romance": 3,
        "funny": 2,
        "twist": 1,
    }


def plot_ends(text: str) -> bool:
    return text.endswith("he dies at the very end") and "[…]" in text


def test_an_article_must_be_this_title() -> None:
    assert judge.page_is_about(
        "Legion (TV series)",
        "Legion is an American television series from 2017.",
        "Legion",
        2017,
        "series",
    )
    assert not judge.page_is_about(
        "Legion (2010 film)", "Legion is a 2010 film.", "Legion", 2017, "series"
    )
    assert not judge.page_is_about("Memento", "A memento is a keepsake.", "Memento", 2000, "movie")
    assert judge.sections("Intro.\n\n== Plot ==\nHe forgets.\n\n== Cast ==\nGuy") == (
        "Intro.",
        "He forgets.",
    )


@pytest.mark.asyncio
async def test_the_pitch_never_sees_the_plot(db_session: AsyncSession) -> None:
    row = FilmTitle(
        user_id="u1",
        imdb_id="tt1",
        kind="movie",
        title="Memento",
        norm="memento",
        year=2000,
        genres="Mystery",
        rating=8.4,
        votes=2000,
    )
    seen: list[str] = []

    async def ask(messages: list[dict[str, Any]], model: type[Any]) -> Any:
        seen.append(messages[-1]["content"])
        return (
            judge.Traits(traits=["twist", "mind_game"], tone="heavy")
            if model is judge.Traits
            else judge.Pitch(pitch=" A man  with no memory hunts a killer. ")
        )

    await judge.judge_one(
        row,
        judge.Text(
            intro="A man with no memory.", plot="THE TWIST IS HE DID IT", source="https://x"
        ),
        ask,
        now=NOW,
    )
    assert "THE TWIST" in seen[0] and "THE TWIST" not in seen[1]
    assert row.traits == {"twist": 3, "mind_game": 2} and row.tone == "heavy"
    assert row.pitch == "A man with no memory hunts a killer."


def _title(
    imdb_id: str, rating: float, traits: dict[str, int], votes: int = 50000, year: int = 2010
) -> FilmTitle:
    return FilmTitle(
        user_id="u1",
        imdb_id=imdb_id,
        kind="movie",
        title=imdb_id,
        norm=imdb_id,
        year=year,
        genres="",
        rating=rating,
        votes=votes,
        traits=traits,
        tone="light",
        pitch="p",
    )


def test_the_slate_never_holds_a_title_under_the_bar_or_one_he_has_seen() -> None:
    rows = [
        _title("low", 7.4, {"romance": 3, "funny": 2}),
        _title("seen", 8.9, {"romance": 3}),
        _title("loved", 9.0, {"romance": 3}),
        _title("tt0111161", 9.3, {"uplifting": 3}),
        _title("old", 8.8, {"twist": 3}, year=1995),
        _title("mine", 7.5, {"twist": 3}, votes=2000, year=1995),
        _title("romcom", 7.6, {"romance": 3, "funny": 2}),
        _title("war", 8.8, {"devastating": 3}),
    ]
    out = slate.build(
        rows, slate.taste([], {}), on_list={"mine"}, watched={"seen", "loved"}, now=NOW
    )
    ids = [t["imdb_id"] for t in out]
    assert "low" not in ids and "seen" not in ids and "loved" not in ids and "tt0111161" not in ids
    assert "old" not in ids  # the search starts in 2000; his own list does not
    assert ids[0] == "mine" and out[0]["on_list"]
    assert "romcom" in ids


def test_a_romcom_beats_a_better_rated_story_of_a_kind_he_has_not_named() -> None:
    likes = slate.taste([], {})
    assert slate.score(_title("a", 7.6, {"romance": 3, "funny": 2}), likes) > slate.score(
        _title("b", 8.4, {"comfort": 3}), likes
    )


def test_his_verdicts_move_his_taste_past_what_the_profile_guessed() -> None:
    before = slate.taste([], {})["mind_game"]
    nopes = [FilmFeedback(imdb_id="x", verdict="nope") for _ in range(4)]
    after = slate.taste(nopes, {"x": {"mind_game": 3}})["mind_game"]
    assert after < 0 < before
    # "watching" says nothing about whether he liked it.
    assert (
        slate.taste([FilmFeedback(imdb_id="x", verdict="watching")], {"x": {"mind_game": 3}})[
            "mind_game"
        ]
        == before
    )


def test_the_doors_need_his_token_and_the_flow_works(client: TestClient) -> None:
    assert client.get("/films/slate").status_code in (401, 403)
    headers = {"Authorization": "Bearer " + mint_token(get_settings(), subject="u9")}
    got = client.post(
        "/films/list",
        json={
            "items": [{"text": "Romcoms"}, {"text": "memento", "done": True}, {"text": "MEMENTO"}]
        },
        headers=headers,
    )
    assert got.status_code == 200
    lines = got.json()
    assert [(x["text"], x["status"]) for x in lines] == [
        ("Romcoms", "taste"),
        ("MEMENTO", "unknown"),
    ]
    assert lines[1]["done"] is True  # written twice, ticked once
    body = {"event_id": "e1", "imdb_id": "tt1", "verdict": "loved", "mood": "happy"}
    assert client.post("/films/feedback", json=body, headers=headers).status_code == 204
    assert client.post("/films/feedback", json=body, headers=headers).status_code == 204
    state = client.get("/films/slate", headers=headers).json()
    assert (
        state["watched"] == ["tt1"]
        and state["status"]["pool"] == 0
        and state["taste"]["romance"] == 1.0
    )


def test_the_judge_keeps_off_the_card_while_he_is_talking_to_skye() -> None:
    import asyncio

    from app.learning import live

    async def talk() -> bool:
        async with live.live_request():
            return live.quiet_for(0)

    assert asyncio.run(talk()) is False  # mid-answer, never
    assert live.quiet_for(judge.QUIET_S) is False  # just answered
    assert live.quiet_for(0) is True


@pytest.mark.asyncio
async def test_a_timeout_stops_the_run_and_costs_one_try(
    db_session: AsyncSession, monkeypatch: pytest.MonkeyPatch
) -> None:
    from app.brain.model_config import ModelSpec

    row = FilmTitle(
        user_id="u1",
        imdb_id="tt1",
        kind="movie",
        title="Memento",
        norm="memento",
        year=2000,
        genres="",
        rating=8.4,
        votes=9000,
    )
    db_session.add(row)
    await db_session.commit()

    async def models(*_a: Any, **_k: Any) -> dict[str, ModelSpec]:
        return {"default": ModelSpec("local", {"api_base": "http://p4"})}

    async def busy(*_a: Any, **_k: Any) -> None:
        raise TimeoutError

    async def text(*_a: Any) -> judge.Text:
        return judge.Text(intro="i", plot="p", source="s")

    monkeypatch.setattr(judge, "load_models", models)
    monkeypatch.setattr(judge, "judge_one", busy)
    monkeypatch.setattr(judge, "quiet_for", lambda _s: True)
    assert await judge.tick(db_session, get_settings(), "u1", also={"tt1"}, get=text) == 0
    assert row.judge_tries == 1
