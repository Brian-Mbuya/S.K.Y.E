"""What a word in his world means, looked up when Skye meets it (2026-11-03).

Brian: "does the ai even know what rotaract is, does she even research stuff from the internet she doesn't know or are
you still spoon feeding her?". Until now the P4 read the web only for a general-knowledge question he asked it
(``talk.wants_web``); the names in his life (his clubs, his groups) were whatever the model happened to remember.

The phone sends the names it meets (his weekly blocks, his group chats' short names) as terms; the Dell looks each one up
once (Wikipedia's summary, else DuckDuckGo's abstract), keeps it with its source and an expiry, and gives it back. The
P4's talk prompt carries the known terms its question names ([known_lines]). Only the term leaves for the web: a line
that is not a name (too long, a number, an address) is refused, never trimmed into one.
"""

from __future__ import annotations

import logging
import re
from collections.abc import Awaitable, Callable
from datetime import UTC, datetime, timedelta

import httpx
from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.models import TermKnowledge

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/knowledge", tags=["knowledge"])

KEEP = timedelta(days=30)
# Nothing found is asked again sooner: a page may be written.
KEEP_MISS = timedelta(days=7)
MAX_TERMS = 10
USER_AGENT = "Skye/1 (personal assistant; https://github.com/Brian-Mbuya/jarvis)"

_NAME = re.compile(r"^[\w&'’.\- ]{2,40}$", re.UNICODE)
_LONG_NUMBER = re.compile(r"\d{5,}")

Fetch = Callable[[str], Awaitable[tuple[str, str] | None]]


def term_ok(term: str) -> bool:
    """A name, not a message: at most four words, no long number, no address."""
    t = term.strip()
    return bool(_NAME.match(t)) and len(t.split()) <= 4 and not _LONG_NUMBER.search(t) and "@" not in t


def clean(term: str) -> str:
    return re.sub(r"\s+", " ", term).strip()


async def fetch(term: str) -> tuple[str, str] | None:
    """(summary, source URL) from Wikipedia's summary, else DuckDuckGo's abstract; None when neither knows it."""
    try:
        async with httpx.AsyncClient(timeout=8.0, headers={"User-Agent": USER_AGENT}) as client:
            s = await client.get(
                "https://en.wikipedia.org/w/api.php",
                params={"action": "opensearch", "limit": 1, "namespace": 0, "format": "json", "search": term},
            )
            titles = s.json()[1] if s.status_code == 200 else []
            if titles:
                page = await client.get("https://en.wikipedia.org/api/rest_v1/page/summary/" + titles[0].replace(" ", "_"))
                if page.status_code == 200:
                    d = page.json()
                    extract = str(d.get("extract") or "").strip()
                    url = str(((d.get("content_urls") or {}).get("desktop") or {}).get("page") or "")
                    if extract:
                        return extract[:600], url[:300]
            r = await client.get("https://api.duckduckgo.com/", params={"q": term, "format": "json", "no_html": 1})
            if r.status_code == 200:
                d = r.json()
                text = str(d.get("AbstractText") or "").strip()
                if text:
                    return text[:600], str(d.get("AbstractURL") or "https://duckduckgo.com/")[:300]
    except (httpx.HTTPError, ValueError, IndexError) as exc:
        logger.info("term lookup failed for %r: %s", term, exc)
    return None


async def lookup(
    session: AsyncSession, user_id: str, terms: list[str], *, now: datetime | None = None, get: Fetch | None = None
) -> list[TermKnowledge]:
    """Each term known, from the store while fresh, else from the web (and kept). Refused terms are skipped."""
    moment = now or datetime.now(UTC)
    out: list[TermKnowledge] = []
    for raw in terms[:MAX_TERMS]:
        term = clean(raw)
        if not term_ok(term):
            continue
        row = (
            await session.execute(
                select(TermKnowledge).where(TermKnowledge.user_id == user_id, TermKnowledge.term == term)
            )
        ).scalar_one_or_none()
        if row is not None and _aware(row.expires_at) > moment:
            out.append(row)
            continue
        found = await (get or fetch)(term)
        if row is None:
            row = TermKnowledge(user_id=user_id, term=term)
            session.add(row)
        row.summary, row.source = found if found else ("", "")
        row.fetched_at = moment
        row.expires_at = moment + (KEEP if found else KEEP_MISS)
        out.append(row)
    await session.commit()
    return out


async def known_lines(session: AsyncSession, user_id: str, text: str, *, now: datetime | None = None) -> list[str]:
    """ "Rotaract: Rotaract is a Rotary-sponsored service club …" for each known, fresh term [text] names."""
    moment = now or datetime.now(UTC)
    rows = (
        await session.execute(select(TermKnowledge).where(TermKnowledge.user_id == user_id, TermKnowledge.summary != ""))
    ).scalars().all()
    low = text.lower()
    return [
        f"{r.term}: {r.summary.split(chr(10))[0][:240]}"
        for r in rows
        if _aware(r.expires_at) > moment and re.search(rf"\b{re.escape(r.term.lower())}\b", low)
    ][:5]


def _aware(t: datetime) -> datetime:
    return t if t.tzinfo else t.replace(tzinfo=UTC)


class TermsIn(BaseModel):
    terms: list[str] = Field(max_length=MAX_TERMS)


class TermOut(BaseModel):
    term: str
    summary: str
    source: str
    expires_at: datetime


@router.post("/terms", response_model=list[TermOut])
async def look_up_terms(
    body: TermsIn,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> list[TermOut]:
    rows = await lookup(session, user_id, body.terms)
    return [TermOut(term=r.term, summary=r.summary, source=r.source, expires_at=r.expires_at) for r in rows]
