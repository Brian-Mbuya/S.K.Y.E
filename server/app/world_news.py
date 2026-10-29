"""The news that could change his day (2026-10-20, Brian: "context awareness of the world,
news and everything to help task creation").

Every three hours the Dell reads a few Kenyan feeds and keeps the headlines that touch a
student's day at Chuka University: strikes and closures, the university and exams,
transport and fuel, power and water, weather, health alerts, holidays, money and fees,
security. The P4 sorts them (one call for the batch); with the model off, the kinds are
read from the words instead. The titles are the feeds' own, never the model's words. The
phone pulls them (GET /world/news) for its brief and its reading of messages and tasks.
"""

from __future__ import annotations

import logging
import re
import xml.etree.ElementTree as ET
from datetime import UTC, datetime, timedelta
from email.utils import parsedate_to_datetime
from typing import Any, Literal

import httpx
from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.messages.understand import _pref, _put

logger = logging.getLogger(__name__)

router = APIRouter(tags=["world"])

KEY = "world.news"
KEEP_HOURS = 48
ROLE = "extraction"

# (feed, Kenyan): a feed about all of Africa keeps only the stories that name Kenya.
FEEDS = (
    ("https://www.standardmedia.co.ke/rss/kenya.php", True),
    ("https://www.capitalfm.co.ke/news/feed/", True),
    ("https://www.kenyans.co.ke/feeds/news", True),
    ("https://feeds.bbci.co.uk/news/world/africa/rss.xml", False),
)
KENYA = re.compile(r"\bkenyan?s?\b|nairobi|east africa", re.IGNORECASE)

Kind = Literal[
    "university",
    "strike",
    "transport",
    "power_water",
    "weather",
    "health",
    "holiday",
    "money",
    "security",
]
KINDS: tuple[str, ...] = (
    "university",
    "strike",
    "transport",
    "power_water",
    "weather",
    "health",
    "holiday",
    "money",
    "security",
)

# The words of each kind, for when the model is off: a floor, kept narrow (a footballer called a
# "striker" is not a strike, a road toll is not the university). A strike comes first: a
# lecturers' strike is about the university, but what it changes is whether there is class.
WORDS: dict[str, str] = {
    "strike": r"^(?!.*\b(drone|air|missile)\s+strikes?\b).*\b(strikes?|go-slow|boycott)\b",
    "university": (
        r"universit|\bcampus|\blecturers?\b|\buasu\b|\bstudents?\b|\bexams?\b|kuccps|\bhelb\b"
        r"|semester|chuka|\btvet\b|school fees"
    ),
    "transport": r"\bmatatus?\b|\bfuel\b|\bpetrol\b|\bdiesel\b|\bepra\b|\bfares?\b|\bntsa\b",
    "power_water": (
        r"\bkplc\b|kenya power|blackout|power outage|power cut|water rationing|water shortage"
    ),
    "weather": r"\bheavy rain|\bfloods?\b|\bkmd\b|met department|weather|drought|landslide",
    "health": r"ebola|cholera|outbreak|\bmpox\b|health alert",
    "holiday": r"public holiday|gazette[sd]? .*holiday|mashujaa|jamhuri|madaraka",
    "money": r"\btax(es)?\b|finance bill|m-pesa|mpesa|\bhelb\b|interest rates?|\bkra\b|\blevy\b",
    "security": r"curfew|security alert|terror|insecurity|bandit",
}


class Item(BaseModel):
    title: str
    kind: str
    link: str | None = None
    at: datetime | None = None


class Sorted(BaseModel):
    """The model's sorting: the numbers of the headlines that matter, and one kind each."""

    class Pick(BaseModel):
        number: int = Field(ge=1)
        kind: Kind

    picks: list[Pick] = Field(default_factory=list)


def parse(xml: str) -> list[tuple[str, str | None, datetime | None]]:
    """(title, link, published) for each item of an RSS feed; one that will not parse is none."""
    try:
        root = ET.fromstring(xml)
    except ET.ParseError:
        return []
    out = []
    for item in root.iter("item"):
        title = (item.findtext("title") or "").strip()
        if not title:
            continue
        link = (item.findtext("link") or "").strip() or None
        at = None
        if raw := item.findtext("pubDate"):
            try:
                at = parsedate_to_datetime(raw)
                if at.tzinfo is None:
                    at = at.replace(tzinfo=UTC)
            except (TypeError, ValueError):
                at = None
        out.append((re.sub(r"\s+", " ", title), link, at))
    return out


def kind_by_words(title: str) -> str | None:
    low = title.lower()
    for kind, pattern in WORDS.items():
        if re.search(pattern, low):
            return kind
    return None


async def fetch(client: httpx.AsyncClient) -> list[tuple[str, str | None, datetime | None]]:
    seen: set[str] = set()
    out = []
    for url, kenyan in FEEDS:
        try:
            r = await client.get(url, follow_redirects=True)
            r.raise_for_status()
        except httpx.HTTPError as exc:
            logger.info("world news: %s unreachable (%s)", url, exc)
            continue
        for title, link, at in parse(r.text):
            key = re.sub(r"[^a-z0-9]+", " ", title.lower()).strip()
            if key and key not in seen and (kenyan or KENYA.search(title)):
                seen.add(key)
                out.append((title, link, at))
    return out


PROMPT = (
    "These are today's Kenyan news headlines. Brian is a computer science student at Chuka "
    "University in Tharaka-Nithi County, Kenya. Pick the headlines that could change his day "
    "or plans (classes, exams, strikes, transport and fuel, power and water, weather, health "
    "alerts, holidays, money and fees, security) and give each one kind. Leave out politics, "
    "crime and celebrity news that change nothing for him.\n\n"
)


async def sort(
    session: AsyncSession, settings: Any, items: list[tuple[str, str | None, datetime | None]]
) -> list[Item]:
    """The model's picks; the words' when the model is off or fails."""
    from app.brain.model_config import brain_unavailable, build_brain

    by_words = [
        Item(title=t, kind=k, link=link, at=at)
        for t, link, at in items
        if (k := kind_by_words(t)) is not None
    ]
    try:
        off = await brain_unavailable(session, settings, ROLE)
    except RuntimeError as exc:  # no models configured at all
        off = str(exc)
    if not items or off is not None:
        return by_words
    listing = "\n".join(f"{i}. {t}" for i, (t, _, _) in enumerate(items[:40], start=1))
    try:
        brain = await build_brain(session, settings)
        out, _usage, _cost = await brain.reason_structured(
            [{"role": "user", "content": PROMPT + listing}], response_model=Sorted, role=ROLE
        )
    except Exception as exc:  # the model off, slow or wrong: the words decide
        logger.info("world news: the model could not sort (%s)", exc)
        return by_words
    picked: list[Item] = []
    for p in out.picks:
        if 1 <= p.number <= min(40, len(items)):
            t, link, at = items[p.number - 1]
            picked.append(Item(title=t, kind=p.kind, link=link, at=at))
    return picked


async def refresh(
    session: AsyncSession, settings: Any, user_id: str, now: datetime | None = None
) -> list[Item]:
    now = now or datetime.now(UTC)
    async with httpx.AsyncClient(
        timeout=12.0, headers={"User-Agent": "Mozilla/5.0 (Jarvis)"}
    ) as client:
        raw = await fetch(client)
    fresh = [x for x in raw if x[2] is None or now - x[2] <= timedelta(hours=KEEP_HOURS)]
    items = await sort(session, settings, fresh)
    await _put(
        session,
        user_id,
        KEY,
        {"fetched_at": now.isoformat(), "items": [i.model_dump(mode="json") for i in items]},
    )
    return items


class NewsOut(BaseModel):
    fetched_at: datetime | None = None
    items: list[Item] = Field(default_factory=list)


@router.get("/world/news", response_model=NewsOut)
async def world_news(
    user_id: str = Depends(get_current_user_id), session: AsyncSession = Depends(get_session)
) -> NewsOut:
    row = await _pref(session, user_id, KEY)
    value = row.value if row is not None and isinstance(row.value, dict) else {}
    cutoff = datetime.now(UTC) - timedelta(hours=KEEP_HOURS)
    items = []
    for raw in value.get("items", []):
        try:
            item = Item.model_validate(raw)
        except ValueError:
            continue
        if item.at is None or item.at >= cutoff:
            items.append(item)
    fetched = value.get("fetched_at")
    return NewsOut(
        fetched_at=datetime.fromisoformat(fetched) if isinstance(fetched, str) else None,
        items=items[:20],
    )
