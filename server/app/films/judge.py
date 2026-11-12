"""The P4 reads a plot and says what kind of story it is (2026-11-04).

First test on 15 real plots (the 4B, about 15 s each): asked to grade every trait 0 to 3 it hit 26
of 29 expected traits,
but rated nearly everything "comfort" (Life Is Beautiful 3 of 3), spoiled Memento in its pitch, and
missed Se7en's and
Hachi's endings because the plot text was cut short. So it names only the three that define a story;
it reads the plot's
ending; and the pitch is written from the article's intro alone, a second call that never saw the
twist.

Only ever the self-hosted model: this is thousands of titles, never a paid call. A few at a time at
night, while the
card is cool and nobody is waiting on it.
"""

from __future__ import annotations

import asyncio
import hashlib
import logging
import re
from collections.abc import Awaitable, Callable
from datetime import UTC, datetime
from typing import Any, Literal

import httpx
from pydantic import BaseModel, Field
from sqlalchemy import case, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.model_config import ModelSpec, load_models, resolve
from app.brain.provider import BrainProvider
from app.films.catalog import MIN_RATING, MIN_VOTES, USER_AGENT, YEAR_FROM, norm
from app.learning.live import quiet_for
from app.messages.understand import _pref
from app.models import FilmTitle

logger = logging.getLogger(__name__)

ROLE = "extraction"
PER_TICK = 30
MAX_TRIES = 3
# A chat waits 60 s for the same card (2026-11-04: an eval of mine made /jarvis/talk time out): a
# call is cut off well before.
CALL_S = 40
# Why the first night read nothing (2026-11-05): given a JSON schema, the 4B wrote blank space until
# it was cut off, on 9 of 9
# titles tried directly. In plain JSON mode the same titles took 3 to 4 s. So plain JSON, and no
# answer here is long.
MODE = "json_mode"
MAX_TOKENS = 200
# He spoke to Skye this recently: the judge stays off the card until he has stopped.
QUIET_S = 600
HEAD_CHARS = 1500
TAIL_CHARS = 800
LIST_KEY = "films.list"

Trait = Literal[
    "romance",
    "funny",
    "uplifting",
    "devastating",
    "twist",
    "villain_wins",
    "mastery",
    "mind_game",
    "wit_charm",
    "friendship",
    "meaning",
    "comfort",
]

SYSTEM = """You sort films and series by what kind of story they are, from their plot. Pick the traits that DEFINE this story, at most three, most defining first. Most stories have only one or two. Never pick a trait because it appears a little.

romance: a love story drives the plot.
funny: it is a comedy; you would laugh often.
uplifting: you end hopeful or fired up.
devastating: loss or tragedy hits hard, especially at the end.
twist: a big reveal changes what you thought was going on.
villain_wins: evil wins, or the hero fails or dies, at the end.
mastery: someone rises through skill, talent, a dream or their potential.
mind_game: schemes, puzzles or manipulation keep you thinking.
wit_charm: the lead is witty, charming, several steps ahead.
friendship: bonds between people are the heart of it.
meaning: it asks what life, faith or purpose is for.
comfort: warm, gentle, nothing terrible happens; safe when tired. A story with war, murder or a tragic death is never comfort.

tone: light (easy, fun), medium, or heavy (it stays with you and hurts)."""  # noqa: E501

PITCH = """Write one sentence, at most 25 words, saying why this film or series is worth watching. Use only the text given. Never reveal how it ends or any twist."""  # noqa: E501


class Traits(BaseModel):
    traits: list[Trait] = Field(max_length=3, description="At most three, most defining first.")
    tone: Literal["light", "medium", "heavy"]


class Pitch(BaseModel):
    # A cap in the schema: a free string once ran past the 300 s timeout on the 4B (2026-11-04).
    pitch: str = Field(max_length=220)


class Text(BaseModel):
    """What the web has on a title: the intro (safe to pitch from) and the plot (with its
    ending)."""

    intro: str
    plot: str
    source: str


def strengths(traits: list[str]) -> dict[str, int]:
    """Most defining first: 3, 2, 1."""
    out: dict[str, int] = {}
    for t in traits[:3]:
        out.setdefault(t, 3 - len(out))
    return out


def plot_for_model(text: str) -> str:
    """The start and the END of a plot: the ending is what says "devastating" or "the villain
    wins"."""
    t = text.strip()
    if len(t) <= HEAD_CHARS + TAIL_CHARS:
        return t
    return t[:HEAD_CHARS].rsplit(" ", 1)[0] + "\n[…]\n" + t[-TAIL_CHARS:].split(" ", 1)[-1]


def page_is_about(page_title: str, intro: str, title: str, year: int | None, kind: str) -> bool:
    """The article is this title: its name, the right sort of thing, and the right year (a 2010
    "Legion" is not 2017's).
    """
    head = re.sub(r"\s*\(.*\)$", "", page_title)
    if norm(head) != norm(title):
        return False
    low = intro.lower()
    sort = (
        ("film", "movie", "animated")
        if kind == "movie"
        else ("series", "anime", "miniseries", "show", "drama", "manga")
    )
    if not any(w in low for w in sort):
        return False
    return year is None or any(
        str(y) in intro or str(y) in page_title for y in (year - 1, year, year + 1)
    )


def sections(extract: str) -> tuple[str, str]:
    """(intro, plot) of a Wikipedia article's plain text."""
    intro = extract.split("\n==")[0].strip()[:700]
    m = re.search(
        r"\n==+ *(Plot|Synopsis|Premise|Story|Summary)[^=\n]*==+\n(.*?)(?=\n== |\Z)", extract, re.S
    )
    return intro, (m.group(2).strip() if m else "")


async def fetch(title: str, year: int | None, kind: str) -> Text | None:
    """The title's Wikipedia article, else (a series) TVmaze's summary; None when neither has it."""
    names = (
        [f"{title} ({year} film)", f"{title} (film)", title]
        if kind == "movie"
        else [f"{title} ({year} TV series)", f"{title} (TV series)", f"{title} (miniseries)", title]
    )
    try:
        async with httpx.AsyncClient(
            timeout=20.0, headers={"User-Agent": USER_AGENT}, follow_redirects=True
        ) as client:
            for name in names:
                r = await client.get(
                    "https://en.wikipedia.org/w/api.php",
                    params={
                        "action": "query",
                        "prop": "extracts",
                        "explaintext": 1,
                        "titles": name,
                        "format": "json",
                        "redirects": 1,
                    },
                )
                if r.status_code != 200:
                    continue
                page: dict[str, Any] = next(
                    iter(r.json().get("query", {}).get("pages", {}).values()), {}
                )
                extract = str(page.get("extract") or "")
                intro, plot = sections(extract)
                if extract and page_is_about(
                    str(page.get("title") or ""), intro, title, year, kind
                ):
                    url = "https://en.wikipedia.org/wiki/" + str(page.get("title")).replace(
                        " ", "_"
                    )
                    return Text(intro=intro, plot=plot or intro, source=url[:300])
            if kind == "series":
                r = await client.get(
                    "https://api.tvmaze.com/singlesearch/shows", params={"q": title}
                )
                if r.status_code == 200:
                    d = r.json()
                    premiered = str(d.get("premiered") or "")[:4]
                    close = (
                        year is None or not premiered.isdigit() or abs(int(premiered) - year) <= 1
                    )
                    if norm(str(d.get("name") or "")) == norm(title) and close:
                        summary = re.sub(r"<[^>]+>", "", str(d.get("summary") or "")).strip()
                        if summary:
                            return Text(
                                intro=summary[:700],
                                plot=summary,
                                source=str(d.get("url") or "")[:300],
                            )
    except (httpx.HTTPError, ValueError) as exc:
        logger.info("films: no text for %r: %s", title, exc)
    return None


Ask = Callable[[list[dict[str, Any]], type[Any]], Awaitable[Any]]


async def judge_one(row: FilmTitle, text: Text, ask: Ask, *, now: datetime) -> None:
    """Row judged: two calls, and the pitch's never saw the plot."""
    who = f"{row.title} ({row.year}, {row.genres})"
    out = await ask(
        [
            {"role": "system", "content": SYSTEM},
            {
                "role": "user",
                "content": f"{who}\n\n{text.intro}\n\nPlot: {plot_for_model(text.plot)}",
            },
        ],
        Traits,
    )
    pitch = await ask(
        [
            {"role": "system", "content": PITCH},
            {"role": "user", "content": f"{who}\n\n{text.intro}"},
        ],
        Pitch,
    )
    row.traits = strengths(list(out.traits))
    row.tone = out.tone
    row.pitch = re.sub(r"\s+", " ", pitch.pitch).strip()[:300]
    row.source = text.source
    row.judged_at = now


def order_key(imdb_id: str) -> str:
    """A stable shuffle: the sweep goes through the years evenly, not most famous first."""
    return hashlib.sha256(imdb_id.encode()).hexdigest()


async def next_up(session: AsyncSession, user_id: str, n: int, also: set[str]) -> list[FilmTitle]:
    """Who is read next: his list and his loved titles, then romances and comedies (he said he loves
    them), then the rest.
    """
    unread = (
        FilmTitle.user_id == user_id,
        FilmTitle.judged_at.is_(None),
        FilmTitle.judge_tries < MAX_TRIES,
    )
    first: list[FilmTitle] = []
    if also:
        first = list(
            (await session.execute(select(FilmTitle).where(*unread, FilmTitle.imdb_id.in_(also))))
            .scalars()
            .all()
        )
    if len(first) >= n:
        return first[:n]
    love = case(
        (FilmTitle.genres.like("%Romance%"), 0), (FilmTitle.genres.like("%Comedy%"), 1), else_=2
    )
    pool = (
        (
            await session.execute(
                select(FilmTitle)
                .where(
                    *unread,
                    FilmTitle.rating >= MIN_RATING,
                    FilmTitle.votes >= MIN_VOTES,
                    FilmTitle.year >= YEAR_FROM,
                )
                .order_by(love)
                .limit(400)
            )
        )
        .scalars()
        .all()
    )

    def band(r: FilmTitle) -> int:
        return 0 if "Romance" in r.genres else 1 if "Comedy" in r.genres else 2

    rest = sorted(pool, key=lambda r: (band(r), order_key(r.imdb_id)))
    seen = {x.imdb_id for x in first}
    return (first + [r for r in rest if r.imdb_id not in seen])[:n]


async def list_ids(session: AsyncSession, user_id: str) -> set[str]:
    pref = await _pref(session, user_id, LIST_KEY)
    items = pref.value.get("items", []) if pref is not None and isinstance(pref.value, dict) else []
    return {str(i["imdb_id"]) for i in items if i.get("imdb_id") and i.get("status") == "pass"}


async def tick(
    session: AsyncSession,
    settings: Any,
    user_id: str,
    *,
    also: set[str] | None = None,
    get: Callable[[str, int | None, str], Awaitable[Text | None]] | None = None,
    cool: Callable[[], bool] | None = None,
    now: datetime | None = None,
) -> int:
    """A few titles read, while the card stays cool and nobody is waiting. How many were judged."""
    moment = now or datetime.now(UTC)
    models = await load_models(session, settings)
    if not resolve(models, ROLE).self_hosted:
        logger.info("films: the judge runs only on the P4")
        return 0
    spec = resolve(models, ROLE)
    capped = ModelSpec(
        spec.model_string, {**spec.params, "instructor_mode": MODE, "max_tokens": MAX_TOKENS}
    )
    brain = BrainProvider(models={**models, ROLE: capped}, api_key=settings.gemini_api_key)

    async def ask(messages: list[dict[str, Any]], model: type[Any]) -> Any:
        # Never long on a card with no fan: a title that hangs is tried again another night.
        out, _usage, _cost = await asyncio.wait_for(
            brain.reason_structured(messages, response_model=model, role=ROLE), CALL_S
        )
        return out

    wanted = (also or set()) | await list_ids(session, user_id)
    done = 0
    for row in await next_up(session, user_id, PER_TICK, wanted):
        if not quiet_for(QUIET_S) or (cool is not None and not cool()):
            break
        text = await (get or fetch)(row.title, row.year, row.kind)
        if text is None:
            row.judge_tries += 1
            await session.commit()
            continue
        try:
            await judge_one(row, text, ask, now=moment)
            done += 1
        except TimeoutError:
            # The card is busy or this title hangs: stop for now, and a title that keeps hanging
            # loses its place.
            logger.info("films: timed out at %r", row.title)
            row.judge_tries += 1
            await session.commit()
            break
        except (
            Exception
        ) as exc:  # a reply that would not parse: that title again later, the rest go on
            logger.info("films: could not judge %r: %s", row.title, type(exc).__name__)
            row.judge_tries += 1
        await session.commit()
    return done
