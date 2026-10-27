"""What the phone has learned, kept on the Dell too, so a reinstalled Skye starts where it was.

2026-10-27, Brian: "find a way to make Skye always learn so that when you just put it in the
phone it can run autonomously". The phone's learning (his stated week, his named places, budgets,
his answers to Skye's questions, the teacher's lessons, his verdicts on readings, the event log the
forecasts and offers learn from) lived only in Room and the phone's files, and the 10-26 reinstall
lost all of it. The phone now sends each part here once a day, and a fresh install with empty
stores asks for them back once.

The Dell keeps each part as the phone sent it, under a closed list of names; it reads none of it.
Message text and calendar titles are never in a part (the phone leaves them out).
"""

from __future__ import annotations

import json
from datetime import UTC, datetime
from typing import Annotated, Any

from fastapi import APIRouter, Body, Depends, HTTPException
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.models import Preference

router = APIRouter(prefix="/phone-memory", tags=["phone-memory"])

UserId = Annotated[str, Depends(get_current_user_id)]
Db = Annotated[AsyncSession, Depends(get_session)]

PREFIX = "phone_memory:"
PARTS = frozenset(
    {"sensors", "answers", "lessons", "events", "routine", "spots", "places", "budgets"}
)
MAX_BYTES = 4 * 1024 * 1024


def _key(name: str) -> str:
    if name not in PARTS:
        raise HTTPException(404, f"unknown part {name!r}; known: {sorted(PARTS)}")
    return PREFIX + name


@router.put("/{name}")
async def keep(
    name: str, user_id: UserId, session: Db, data: Annotated[Any, Body()]
) -> dict[str, Any]:
    key = _key(name)
    size = len(json.dumps(data, separators=(",", ":")))
    if size > MAX_BYTES:
        raise HTTPException(413, f"{name} is {size} bytes; the limit is {MAX_BYTES}")
    now = datetime.now(UTC).isoformat()
    value = {"saved_at": now, "data": data}
    row = (
        await session.execute(
            select(Preference).where(Preference.user_id == user_id, Preference.key == key)
        )
    ).scalar_one_or_none()
    if row is None:
        session.add(Preference(user_id=user_id, key=key, value=value))
    else:
        row.value = value
    await session.commit()
    return {"name": name, "saved_at": now, "bytes": size}


@router.get("")
async def everything(user_id: UserId, session: Db) -> dict[str, Any]:
    rows = (
        await session.execute(
            select(Preference).where(
                Preference.user_id == user_id, Preference.key.startswith(PREFIX)
            )
        )
    ).scalars()
    return {r.key.removeprefix(PREFIX): r.value for r in rows if isinstance(r.value, dict)}
