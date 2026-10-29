"""The messages that mattered today, and what one tap should capture."""

from __future__ import annotations

from datetime import UTC, date, datetime, time, timedelta
from typing import Annotated, Any
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.config import Settings, get_settings
from app.db import get_session
from app.memory.recall import user_timezone
from app.messages import learned, plans
from app.messages.triage import MESSAGING_PACKAGES, triage
from app.messages.understand import UnderstandIn, budget, understand
from app.models import ContextEvent, Course

router = APIRouter(prefix="/messages", tags=["messages"])

UserId = Annotated[str, Depends(get_current_user_id)]
Db = Annotated[AsyncSession, Depends(get_session)]


@router.get("/important")
async def important(
    user_id: UserId,
    session: Db,
    day: date | None = None,
    limit: int = 12,
) -> list[dict[str, Any]]:
    """Today's messages that a rule found worth a line, best first.

    Read from the ``notifications`` events the phone forwarded. Each row says
    which rules matched, so the screen can show why, and carries the line one
    tap types into the capture bar — a deadline in the parser's own words.
    """
    zone = ZoneInfo(await user_timezone(session, user_id))
    target = day or datetime.now(UTC).astimezone(zone).date()
    start = datetime.combine(target, time.min, tzinfo=zone).astimezone(UTC)
    end = start + timedelta(days=1)
    units = {
        row.code.upper()
        for row in (await session.execute(select(Course).where(Course.user_id == user_id)))
        .scalars()
        .all()
    }
    rows = (
        (
            await session.execute(
                select(ContextEvent)
                .where(
                    ContextEvent.user_id == user_id,
                    ContextEvent.source == "notifications",
                    ContextEvent.occurred_at >= start,
                    ContextEvent.occurred_at < end,
                )
                .order_by(ContextEvent.occurred_at.desc())
            )
        )
        .scalars()
        .all()
    )
    out: list[dict[str, Any]] = []
    seen: set[str] = set()
    for row in rows:
        features = row.features or {}
        package = str(features.get("package") or "")
        if package not in MESSAGING_PACKAGES:
            continue
        title = str(features.get("title") or "")
        text = str(features.get("text") or "")
        result = triage(package, title, text, known_units=units)
        if not result.important:
            continue
        key = f"{result.sender}|{text[:80]}"
        if key in seen:  # the same message re-posted as the conversation grows
            continue
        seen.add(key)
        out.append(
            {
                "id": row.event_id,
                "at": row.occurred_at.astimezone(zone).isoformat(),
                "app": package,
                "sender": result.sender,
                "group": result.group,
                "text": text[:240],
                "score": result.score,
                "reasons": result.reasons,
                "unit": result.unit,
                "kind": result.kind,
                "when": result.when,
                "suggested_capture": result.suggested_capture,
            }
        )
    out.sort(key=lambda item: (-item["score"], item["at"]))
    return out[: max(1, min(limit, 50))]


@router.post("/understand")
async def understand_message(
    body: UnderstandIn,
    user_id: UserId,
    session: Db,
    settings: Annotated[Settings, Depends(get_settings)],
) -> dict[str, Any]:
    """One message the phone's rules could not place, read by the model.

    Budgeted and cached (see app.messages.understand); the answer is a
    checked reading the phone turns into a proposal, never an action.
    """
    return await understand(session, settings, user_id, body)


@router.post("/plan")
async def plan_in_chat(
    body: plans.PlanIn,
    user_id: UserId,
    session: Db,
    settings: Annotated[Settings, Depends(get_settings)],
) -> dict[str, Any]:
    """A one-to-one chat's last lines, read for a plan he agreed (2026-10-27); vouched first."""
    return await plans.read_plan(session, settings, body)


@router.get("/understand/budget")
async def understand_budget(user_id: UserId, session: Db) -> dict[str, Any]:
    """What the message reader has spent today and in total."""
    return await budget(session, user_id)


@router.post("/labels")
async def labels(user_id: UserId, session: Db, body: list[learned.LabelIn]) -> dict[str, int]:
    """His answers to the Dell's readings (Accept / Ignore on their cards): what it reads with next.

    Idempotent on the message id; at most 200 at a time.
    """
    kept = await learned.store(session, user_id, body[:200])
    return {"received": min(len(body), 200), "kept": kept}
