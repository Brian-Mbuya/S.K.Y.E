"""His taste and the week's slate: arithmetic, no model (2026-11-04).

The P4's traits say what a story is; these numbers say how much he likes that. They start from what
he said, are nudged by
what ChatGPT's profile guessed (hypotheses, weighed less), and move with every verdict he gives. His
own word overrides
the profile's "romance unknown": Brian: "i perticularly LOVE romcoms...even stuff that destoy me
emotionally i love them".
"""

from __future__ import annotations

from collections import Counter, defaultdict
from collections.abc import Iterable
from datetime import UTC, datetime
from hashlib import sha256
from typing import Any

from app.films.catalog import MIN_RATING, MIN_VOTES, YEAR_FROM, passes
from app.models import FilmFeedback, FilmTitle

SLATE_SIZE = 40
SURPRISES = 6
STEP = 0.25

# His words, 2026-11-04.
STATED = {
    "romance": 1.0,
    "funny": 0.7,
    "devastating": 0.8,
    "twist": 0.6,
    "villain_wins": 0.4,
    "mastery": 0.5,
    "uplifting": 0.5,
    "friendship": 0.3,
    "meaning": 0.3,
}
# ChatGPT's profile: to be tested, so they weigh less, and his verdicts soon outweigh them.
PROFILE = {"mind_game": 0.5, "wit_charm": 0.5, "mastery": 0.1, "comfort": 0.1}
# "shows i've already watched and loved" (2026-11-04); "Budapest" read as The Grand Budapest Hotel.
LOVED = {
    "tt2278388": "The Grand Budapest Hotel",
    "tt1196946": "The Mentalist",
    "tt2560140": "Attack on Titan",
    "tt0325980": "Pirates of the Caribbean: The Curse of the Black Pearl",
    "tt0111161": "The Shawshank Redemption",
}
VERDICT = {"loved": 1.0, "fine": 0.2, "nope": -1.0}


def taste(rows: Iterable[FilmFeedback], traits_of: dict[str, dict[str, int]]) -> dict[str, float]:
    """What he likes, per trait: what he said, the profile's guesses, the titles he loved, then each
    verdict since.
    """
    t: dict[str, float] = defaultdict(float)
    for stated in (STATED, PROFILE):
        for k, v in stated.items():
            t[k] += v
    for imdb_id in LOVED:
        for k, v in traits_of.get(imdb_id, {}).items():
            t[k] += STEP * 0.4 * v / 3
    for f in rows:
        move = VERDICT.get(f.verdict)
        if move is None:
            continue
        for k, v in traits_of.get(f.imdb_id, {}).items():
            t[k] += STEP * move * v / 3
    return {k: round(max(-1.0, min(2.5, v)), 3) for k, v in t.items()}


def score(row: FilmTitle, likes: dict[str, float]) -> float:
    traits = row.traits or {}
    fit = sum(likes.get(k, 0.0) * v / 3 for k, v in traits.items())
    # A romcom is what he named first: romance and funny together count for more than each.
    both = 0.4 if "romance" in traits and "funny" in traits else 0.0
    return fit + both + (row.rating - MIN_RATING) * 0.3


def _top(row: FilmTitle) -> str:
    traits = row.traits or {}
    return max(traits, key=lambda k: traits[k]) if traits else ""


def _item(row: FilmTitle, *, on_list: bool, surprise: bool = False) -> dict[str, Any]:
    return {
        "imdb_id": row.imdb_id,
        "kind": row.kind,
        "title": row.title,
        "year": row.year,
        "runtime_min": row.runtime_min,
        "genres": row.genres,
        "rating": row.rating,
        "traits": row.traits or {},
        "tone": row.tone or "medium",
        "pitch": row.pitch or "",
        "on_list": on_list,
        "surprise": surprise,
    }


def build(
    rows: Iterable[FilmTitle],
    likes: dict[str, float],
    *,
    on_list: set[str],
    watched: set[str],
    now: datetime | None = None,
) -> list[dict[str, Any]]:
    """The week's slate: everything on his list that passed, the best fits with no one kind of story
    crowding the rest, and
    a few surprises from the kinds he has rated least. The bar is checked here, on every title, at
    every read.
    """
    week = (now or datetime.now(UTC)).strftime("%G-W%V")
    fair = [
        r
        for r in rows
        if passes(r.rating) and r.traits and r.imdb_id not in watched and r.imdb_id not in LOVED
    ]
    mine = sorted((r for r in fair if r.imdb_id in on_list), key=lambda r: -score(r, likes))
    out = [_item(r, on_list=True) for r in mine]
    searched = [
        r
        for r in fair
        if r.imdb_id not in on_list and r.votes >= MIN_VOTES and (r.year or 0) >= YEAR_FROM
    ]
    used: Counter[str] = Counter(_top(r) for r in mine)

    # Surprises first, so the fits cannot use them up: a different few each week, from what he has
    # liked least so far.
    def quiet(r: FilmTitle) -> tuple[float, str]:
        return min(likes.get(k, 0.0) for k in (r.traits or {"": 0})), sha256(
            f"{week}{r.imdb_id}".encode()
        ).hexdigest()

    surprises = sorted(searched, key=quiet)[:SURPRISES]
    out += [_item(r, on_list=False, surprise=True) for r in surprises]
    taken = {r.imdb_id for r in surprises}
    left = [r for r in searched if r.imdb_id not in taken]
    while left and len(out) < len(mine) + SURPRISES + SLATE_SIZE:
        best = max(left, key=lambda r: score(r, likes) - 0.15 * used[_top(r)])
        out.append(_item(best, on_list=False))
        used[_top(best)] += 1
        left.remove(best)
    return out
