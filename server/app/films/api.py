"""The phone's door to the films: his list in, the slate out, his verdicts in. Only titles and
verdicts cross.
"""

from __future__ import annotations

import asyncio
from datetime import UTC, datetime
from typing import Annotated, Any, Literal

from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.films import catalog, slate
from app.films.judge import LIST_KEY
from app.messages.understand import _pref, _put
from app.models import FilmFeedback, FilmTitle

router = APIRouter(prefix="/films", tags=["films"])


class ListItem(BaseModel):
    text: str = Field(max_length=120)
    done: bool = False


class ListIn(BaseModel):
    items: list[ListItem] = Field(max_length=300)
    # His answers to "which one?": the line's words → the title he meant.
    chosen: dict[str, str] = Field(default_factory=dict)


class FeedbackIn(BaseModel):
    event_id: str = Field(max_length=64)
    imdb_id: str = Field(max_length=16)
    verdict: Literal["watching", "loved", "fine", "nope"]
    mood: str | None = Field(default=None, max_length=20)


def _line(m: catalog.Match) -> dict[str, Any]:
    r = m.row
    return {
        "text": m.text,
        "done": m.done,
        "status": m.status,
        "imdb_id": r.imdb_id if r else None,
        "title": r.title if r else None,
        "year": r.year if r else None,
        "kind": r.kind if r else None,
        "rating": r.rating if r else None,
        "choices": [{"imdb_id": c.imdb_id, "label": c.label()} for c in m.choices],
    }


@router.post("/list")
async def put_list(
    body: ListIn,
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> list[dict[str, Any]]:
    """His checklist, each line matched against the catalog; a line written twice counts as ticked
    if either is. Kept, and
    only new wording is matched again, because matching reads 60,000 titles."""
    lines: dict[str, ListItem] = {}
    for item in body.items:
        key = catalog.norm(item.text)
        if key:
            lines[key] = ListItem(
                text=item.text.strip(), done=item.done or (key in lines and lines[key].done)
            )
    pref = await _pref(session, user_id, LIST_KEY)
    old: dict[str, Any] = pref.value if pref is not None and isinstance(pref.value, dict) else {}
    answered = {catalog.norm(k): v for k, v in body.chosen.items()}
    chosen = {**old.get("chosen", {}), **answered}
    before = {catalog.norm(str(i["text"])): i for i in old.get("items", [])}
    out: list[dict[str, Any]] = []
    index: catalog.Index | None = None
    for key, item in lines.items():
        seen = before.get(key)
        if seen is not None and seen.get("status") != "unknown" and key not in answered:
            out.append({**seen, "done": item.done})
            continue
        if index is None:
            index = await catalog.index(session, user_id)
        out.append(
            _line(await asyncio.to_thread(index.match, item.text, item.done, chosen.get(key)))
        )
    await _put(session, user_id, LIST_KEY, {"items": out, "chosen": chosen})
    await session.commit()
    return out


@router.get("/slate")
async def get_slate(
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> dict[str, Any]:
    """The week's slate with his taste, for the phone to pick from offline; how far the search has
    got.
    """
    pref = await _pref(session, user_id, LIST_KEY)
    items = pref.value.get("items", []) if pref is not None and isinstance(pref.value, dict) else []
    on_list = {str(i["imdb_id"]) for i in items if i.get("imdb_id") and i.get("status") == "pass"}
    ticked = {str(i["imdb_id"]) for i in items if i.get("imdb_id") and i.get("done")}
    judged = (
        (
            await session.execute(
                select(FilmTitle).where(
                    FilmTitle.user_id == user_id, FilmTitle.judged_at.is_not(None)
                )
            )
        )
        .scalars()
        .all()
    )
    feedback_rows = (
        (await session.execute(select(FilmFeedback).where(FilmFeedback.user_id == user_id)))
        .scalars()
        .all()
    )
    traits_of = {r.imdb_id: dict(r.traits or {}) for r in judged}
    likes = slate.taste(feedback_rows, traits_of)
    watched = ticked | {f.imdb_id for f in feedback_rows}
    return {
        "week": datetime.now(UTC).strftime("%G-W%V"),
        "titles": slate.build(judged, likes, on_list=on_list, watched=watched),
        "taste": likes,
        "list": items,
        "watched": sorted(watched),
        "status": await catalog.counts(session, user_id),
    }


@router.post("/feedback", status_code=204)
async def feedback(
    body: FeedbackIn,
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> None:
    """What he said about a title. Idempotent on the phone's event id (the outbox may send it
    twice).
    """
    seen = (
        await session.execute(
            select(FilmFeedback).where(
                FilmFeedback.user_id == user_id, FilmFeedback.event_id == body.event_id
            )
        )
    ).scalar_one_or_none()
    if seen is not None:
        return
    session.add(
        FilmFeedback(
            user_id=user_id,
            event_id=body.event_id,
            imdb_id=body.imdb_id,
            verdict=body.verdict,
            mood=body.mood,
            at=datetime.now(UTC),
        )
    )
    await session.commit()
