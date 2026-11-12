"""Every film and series worth asking about, from IMDb's own datasets, and his list matched against
them.

A 4B model cannot recall ratings, so it is never asked: ratings come from datasets.imdbws.com (free,
no key). The weekly
ratings file is 9 MB; the titles file is 230 MB and is read once a month, streamed and never kept on
disk. [passes] is the
bar Brian set (2026-11-04): 7.5 and above, strictly, for movies and series alike.
"""

from __future__ import annotations

import asyncio
import difflib
import gzip
import io
import logging
import re
import unicodedata
from collections.abc import Iterable, Iterator
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from typing import Any

import httpx
from sqlalchemy import bindparam, func, insert, select, update
from sqlalchemy.ext.asyncio import AsyncSession

from app.messages.understand import _pref, _put
from app.models import FilmTitle, _uuid

logger = logging.getLogger(__name__)

RATINGS_URL = "https://datasets.imdbws.com/title.ratings.tsv.gz"
TITLES_URL = "https://datasets.imdbws.com/title.basics.tsv.gz"
USER_AGENT = "Skye/1 (personal assistant; https://github.com/Brian-Mbuya/jarvis)"

# Brian, 2026-11-04: "lets put it at 7.5 rating and above instead of strictly 8, but strictly,
# nothing bellow 7.5".
MIN_RATING = 7.5
YEAR_FROM = 2000
# Under this, a rating is a few fans' opinion: the search leaves it out. His own list is held to the
# rating only.
MIN_VOTES = 5000
# What is kept to match his list against: anything anyone has heard of.
KEEP_VOTES = 1000
KINDS = {"movie": "movie", "tvSeries": "series", "tvMiniSeries": "series"}
NOT_STORIES = {"Documentary", "Reality-TV", "Talk-Show", "News", "Game-Show", "Adult", "Short"}

STATE = "films.catalog"
RATINGS_EVERY = timedelta(days=7)
TITLES_EVERY = timedelta(days=30)
# His list's words that are a taste, not a title.
TASTE_WORDS = {"romcom", "romcoms", "romcomedies", "comedies", "romance"}
# Both a hit and a miss this well known: which one he means is his to say.
KNOWN_VOTES = 20000


def passes(rating: float | None) -> bool:
    """The bar, for movies and series alike."""
    return rating is not None and rating >= MIN_RATING


def norm(title: str) -> str:
    """ "Amélie", "Pride & Prejudice" → "amelie", "prideandprejudice"."""
    t = (
        unicodedata.normalize("NFKD", title)
        .encode("ascii", "ignore")
        .decode()
        .lower()
        .replace("&", "and")
    )
    return re.sub(r"[^a-z0-9]", "", t)


class _Chunks(io.RawIOBase):
    """Network chunks as a file, so a 230 MB download is never held whole."""

    def __init__(self, chunks: Iterator[bytes]) -> None:
        self._chunks = chunks
        self._left = b""

    def readable(self) -> bool:
        return True

    def readinto(self, b: Any) -> int:
        while not self._left:
            try:
                self._left = next(self._chunks)
            except StopIteration:
                return 0
        n = min(len(b), len(self._left))
        b[:n] = self._left[:n]
        self._left = self._left[n:]
        return n


def rows_of(raw: Iterable[bytes]) -> Iterator[dict[str, str]]:
    """A gzipped TSV as dicts, one row at a time."""
    text = io.TextIOWrapper(
        gzip.GzipFile(fileobj=io.BufferedReader(_Chunks(iter(raw)))), encoding="utf-8"
    )
    head = text.readline().rstrip("\n").split("\t")
    for line in text:
        yield dict(zip(head, line.rstrip("\n").split("\t"), strict=False))


def _download(url: str) -> Iterator[dict[str, str]]:
    with httpx.stream(
        "GET", url, timeout=120.0, headers={"User-Agent": USER_AGENT}, follow_redirects=True
    ) as r:
        r.raise_for_status()
        yield from rows_of(r.iter_bytes())


def read_ratings(rows: Iterable[dict[str, str]]) -> dict[str, tuple[float, int]]:
    out: dict[str, tuple[float, int]] = {}
    for x in rows:
        try:
            votes = int(x["numVotes"])
            if votes >= KEEP_VOTES:
                out[x["tconst"]] = (float(x["averageRating"]), votes)
        except (KeyError, ValueError):
            continue
    return out


def read_titles(
    rows: Iterable[dict[str, str]], rated: dict[str, tuple[float, int]]
) -> list[dict[str, Any]]:
    """The films and series among [rated]: never an adult title, a documentary, a short or a game
    show.
    """
    out: list[dict[str, Any]] = []
    for x in rows:
        kind = KINDS.get(x.get("titleType", ""))
        got = rated.get(x.get("tconst", ""))
        if kind is None or got is None or x.get("isAdult") == "1":
            continue
        genres = "" if x.get("genres") == "\\N" else x.get("genres", "")
        if NOT_STORIES & set(genres.split(",")):
            continue
        year, runtime = x.get("startYear", ""), x.get("runtimeMinutes", "")
        title = x.get("primaryTitle", "")[:200]
        out.append(
            {
                "imdb_id": x["tconst"],
                "kind": kind,
                "title": title,
                "norm": norm(title)[:200],
                "year": int(year) if year.isdigit() else None,
                "runtime_min": int(runtime) if runtime.isdigit() else None,
                "genres": genres[:100],
                "rating": got[0],
                "votes": got[1],
            }
        )
    return out


async def store(
    session: AsyncSession,
    user_id: str,
    titles: list[dict[str, Any]],
    rated: dict[str, tuple[float, int]],
) -> tuple[int, int]:
    """New titles added; every known title takes this week's rating. (added, changed). A rating that
    fell under the bar is
    the slate's to refuse: [passes] reads the row, so nothing has to be deleted."""
    known = {
        r.imdb_id: (r.rating, r.votes)
        for r in (
            await session.execute(
                select(FilmTitle.imdb_id, FilmTitle.rating, FilmTitle.votes).where(
                    FilmTitle.user_id == user_id
                )
            )
        ).all()
    }
    fresh = [
        dict(t, id=_uuid(), user_id=user_id, judge_tries=0)
        for t in titles
        if t["imdb_id"] not in known
    ]
    for i in range(0, len(fresh), 2000):
        await session.execute(insert(FilmTitle), fresh[i : i + 2000])
    changed = [
        {"b_id": k, "b_user": user_id, "b_rating": v[0], "b_votes": v[1]}
        for k, v in rated.items()
        if k in known and known[k] != v
    ]
    stmt = (
        update(FilmTitle.__table__)  # type: ignore[arg-type]
        .where(FilmTitle.imdb_id == bindparam("b_id"), FilmTitle.user_id == bindparam("b_user"))
        .values(rating=bindparam("b_rating"), votes=bindparam("b_votes"))
    )
    connection = await session.connection()
    for i in range(0, len(changed), 2000):
        await connection.execute(stmt, changed[i : i + 2000])
    return len(fresh), len(changed)


def _when(value: Any) -> datetime | None:
    try:
        at = datetime.fromisoformat(str(value))
    except ValueError:
        return None
    return at if at.tzinfo else at.replace(tzinfo=UTC)


async def refresh(
    session: AsyncSession, user_id: str, *, now: datetime | None = None, download: Any = None
) -> dict[str, Any] | None:
    """The week's ratings, and the month's titles, when they are due; caught up on the first tick
    after the Dell was off.
    None when nothing was due."""
    moment = now or datetime.now(UTC)
    pref = await _pref(session, user_id, STATE)
    state: dict[str, Any] = (
        dict(pref.value) if pref is not None and isinstance(pref.value, dict) else {}
    )
    ratings_at, titles_at = _when(state.get("ratings_at")), _when(state.get("titles_at"))
    want_titles = titles_at is None or moment - titles_at >= TITLES_EVERY
    if not want_titles and ratings_at is not None and moment - ratings_at < RATINGS_EVERY:
        return None
    get = download or _download

    def read() -> tuple[dict[str, tuple[float, int]], list[dict[str, Any]]]:
        rated = read_ratings(get(RATINGS_URL))
        return rated, read_titles(get(TITLES_URL), rated) if want_titles else []

    rated, titles = await asyncio.to_thread(read)
    added, changed = await store(session, user_id, titles, rated)
    # Titles the judge gave up on get another go each week: a busy card says nothing about them.
    await session.execute(
        update(FilmTitle)
        .where(
            FilmTitle.user_id == user_id, FilmTitle.judged_at.is_(None), FilmTitle.judge_tries > 0
        )
        .values(judge_tries=0)
    )
    state["ratings_at"] = moment.isoformat()
    if want_titles:
        state["titles_at"] = moment.isoformat()
    await _put(session, user_id, STATE, state)
    await session.commit()
    logger.info("films: %d new title(s), %d rating(s) changed", added, changed)
    return {"added": added, "changed": changed}


async def counts(session: AsyncSession, user_id: str) -> dict[str, Any]:
    """How far the search has got, for the phone's sheet and the report."""
    base = (
        FilmTitle.user_id == user_id,
        FilmTitle.rating >= MIN_RATING,
        FilmTitle.votes >= MIN_VOTES,
        FilmTitle.year >= YEAR_FROM,
    )
    pool = (
        await session.execute(select(func.count()).select_from(FilmTitle).where(*base))
    ).scalar_one()
    judged = (
        await session.execute(
            select(func.count())
            .select_from(FilmTitle)
            .where(*base, FilmTitle.judged_at.is_not(None))
        )
    ).scalar_one()
    pref = await _pref(session, user_id, STATE)
    state = pref.value if pref is not None and isinstance(pref.value, dict) else {}
    return {"pool": pool, "judged": judged, "ratings_at": state.get("ratings_at")}


# --- his list
# ------------------------------------------------------------------------------------------------


@dataclass
class Row:
    """What matching needs of a title."""

    imdb_id: str
    kind: str
    title: str
    norm: str
    year: int | None
    rating: float
    votes: int

    def label(self) -> str:
        what = "series" if self.kind == "series" else "film"
        return f"{self.title} ({self.year or '?'} {what}, {self.rating:.1f})"


@dataclass
class Match:
    """One line of his list. [status]: pass, below (the bar refused it), ask (which one he means is
    his to say), unknown,
    or taste (a word like "Romcoms", read as what he likes)."""

    text: str
    done: bool
    status: str
    row: Row | None = None
    choices: list[Row] = field(default_factory=list)


def split_year(text: str) -> tuple[str, int | None]:
    """ "King Arthur:2017" → ("King Arthur", 2017)."""
    m = re.match(r"^(.*?)[\s:(-]+((?:19|20)\d{2})\)?\s*$", text.strip())
    return (m.group(1).strip(), int(m.group(2))) if m else (text.strip(), None)


class Index:
    """His list's words against the catalog: exact names, then "Name: …" sequels, then near
    spellings.
    """

    def __init__(self, rows: list[Row]) -> None:
        self.by_norm: dict[str, list[Row]] = {}
        for r in rows:
            self.by_norm.setdefault(r.norm, []).append(r)
        self.rows = rows
        self.by_id = {r.imdb_id: r for r in rows}
        self.keys = list(self.by_norm)

    def near(self, key: str) -> list[tuple[float, Row]]:
        """Near spellings ("takopi originals sin"), the likeliest first: same first letter, about
        the same length.
        """
        close = [k for k in self.keys if k[:1] == key[:1] and abs(len(k) - len(key)) <= 3]
        out: list[tuple[float, Row]] = []
        for k in difflib.get_close_matches(key, close, n=4, cutoff=0.82):
            ratio = difflib.SequenceMatcher(None, key, k).ratio()
            out += [(ratio, r) for r in self.by_norm[k]]
        return sorted(out, key=lambda x: (-x[0], -x[1].votes))

    def match(self, text: str, done: bool, chosen: str | None = None) -> Match:
        name, year = split_year(text)
        key = norm(name)
        if key in TASTE_WORDS:
            return Match(text, done, "taste")
        row = self.by_id.get(chosen) if chosen else None
        if row is not None:
            return Match(text, done, "pass" if passes(row.rating) else "below", row)
        exact = list(self.by_norm.get(key, []))
        low = name.lower() + ":"
        sequels = [r for r in self.rows if r.title.lower().startswith(low)] if len(key) >= 4 else []
        if year is not None:
            # He gave the year: that year's or nothing, never another film's rating ("Green
            # lantern:2026" is not 2011's).
            dated = [r for r in exact + sequels if r.year == year]
            return self._one(text, done, dated, key) if dated else Match(text, done, "unknown")
        if exact and max(r.votes for r in exact) >= MIN_VOTES:
            return self._one(text, done, exact + sequels, key)
        near = [x for x in self.near(key) if x[1].norm != key] if len(key) >= 4 else []
        # An obscure exact name and a famous near one ("The unusual suspects"): his to say.
        famous = [r for _, r in near if r.votes >= 100 * max([x.votes for x in exact] or [1])][:3]
        if exact and famous:
            return Match(text, done, "ask", choices=famous + exact[:1])
        if exact:
            return self._one(text, done, exact + sequels, key)
        if sequels:
            return self._one(text, done, sequels)
        if near and near[0][0] >= 0.88:
            return self._one(text, done, [r for ratio, r in near if ratio == near[0][0]])
        if near:
            return Match(text, done, "ask", choices=[r for _, r in near][:4])
        # One word that many titles hold ("chronicles"): the best known of them, to ask about.
        word = name.lower()
        if len(word) >= 5:
            holding = sorted(
                (r for r in self.rows if word in r.title.lower()), key=lambda r: -r.votes
            )[:4]
            if holding:
                return Match(text, done, "ask", choices=holding)
        return Match(text, done, "unknown")

    def _one(self, text: str, done: bool, rows: list[Row], key: str = "") -> Match:
        """The best known title of this very name (a sequel only if he named none), unless the bar
        would turn on which one he
        means."""
        rows = sorted(
            {r.imdb_id: r for r in rows}.values(), key=lambda r: (r.norm != key, -r.votes)
        )
        top = rows[0]
        if passes(top.rating):
            return Match(text, done, "pass", top)
        good = [r for r in rows if passes(r.rating)]
        rival = next((r for r in good if r.votes >= KNOWN_VOTES), None)
        if rival is not None:
            return Match(
                text, done, "ask", choices=[top, rival, *[r for r in good if r is not rival]][:4]
            )
        return Match(text, done, "below", top)


async def index(session: AsyncSession, user_id: str) -> Index:
    got = await session.execute(
        select(
            FilmTitle.imdb_id,
            FilmTitle.kind,
            FilmTitle.title,
            FilmTitle.norm,
            FilmTitle.year,
            FilmTitle.rating,
            FilmTitle.votes,
        ).where(FilmTitle.user_id == user_id)
    )
    return Index([Row(*r) for r in got.all()])
