"""What the P4 is doing, and why not (15 Oct brief: "make P4 work observable and verifiable").

``GET /learning/p4`` answers in one read, from what the Dell itself holds: the deployed revision;
the model each role points at; whether Ollama answers and which model sits on the card; the
guardian's last word (temperature, fresh or stale, Ollama up); the backlog of his days (waiting,
read, failed with the last error); the last day read and when; the weekly reading; the records his
answers moved. It never loads a model (the P4 blue-screened on 15 Oct when a second one loaded)
and never waits long on Ollama. The phone's status card and Skye's dump can read it.
"""

from __future__ import annotations

import json
import urllib.request
from datetime import UTC, datetime
from typing import Annotated, Any

from fastapi import APIRouter, Depends
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.brain.model_config import load_models
from app.config import Settings, get_settings
from app.db import get_session
from app.learning.reflect import STATUS_FRESH_S, read_status
from app.models import DayDigest, KnowledgeRecord, WeekReflection

router = APIRouter(prefix="/learning", tags=["learning"])

ROLES = ("default", "extraction", "reflect", "cheap")


def _iso(at: datetime | None) -> str | None:
    if at is None:
        return None
    return (at if at.tzinfo else at.replace(tzinfo=UTC)).isoformat()


def ollama(base: str, timeout: float = 2.0) -> dict[str, Any]:
    """Ollama's own answer: up, its models, the one on the card. A short wait; never a load."""
    out: dict[str, Any] = {"up": False, "models": [], "loaded": []}
    try:
        with urllib.request.urlopen(base.rstrip("/") + "/api/tags", timeout=timeout) as r:
            out["models"] = [m.get("name") for m in json.load(r).get("models", [])]
        out["up"] = True
        with urllib.request.urlopen(base.rstrip("/") + "/api/ps", timeout=timeout) as r:
            out["loaded"] = [
                {"name": m.get("name"), "vram_gb": round((m.get("size_vram") or 0) / 1e9, 2)}
                for m in json.load(r).get("models", [])
            ]
    except (OSError, ValueError) as exc:
        out["error"] = type(exc).__name__
    return out


def verdict(guardian: dict[str, Any] | None, now: datetime, ollama_up: bool, waiting: int) -> str:
    """One word for the phone: why the P4 is or is not reading."""
    if guardian is None:
        return "no-guardian"
    try:
        at = datetime.fromisoformat(str(guardian.get("at")))
        at = at if at.tzinfo else at.replace(tzinfo=UTC)
        stale = (now - at).total_seconds() > STATUS_FRESH_S
    except ValueError:
        stale = True
    if stale:
        return "guardian-stale"
    if not ollama_up:
        return "ollama-down"
    if waiting:
        return "work-waiting"
    return "idle"


@router.get("/p4")
async def p4(
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
    settings: Annotated[Settings, Depends(get_settings)],
) -> dict[str, Any]:
    now = datetime.now(UTC)
    models = await load_models(session, settings)
    roles = {r: (models[r].model_string if r in models else None) for r in ROLES}
    guardian = read_status(settings.p4_status_path)
    ol = ollama(settings.ollama_base_url)

    async def count(*where: Any) -> int:
        return int(
            (
                await session.execute(
                    select(func.count())
                    .select_from(DayDigest)
                    .where(DayDigest.user_id == user_id, *where)
                )
            ).scalar()
            or 0
        )

    waiting = await count(DayDigest.processed_at.is_(None), DayDigest.attempts < 3)
    failed = await count(DayDigest.processed_at.is_(None), DayDigest.attempts >= 3)
    read = await count(DayDigest.processed_at.is_not(None))
    last = (
        await session.execute(
            select(DayDigest)
            .where(DayDigest.user_id == user_id, DayDigest.processed_at.is_not(None))
            .order_by(DayDigest.processed_at.desc())
            .limit(1)
        )
    ).scalar_one_or_none()
    erred = (
        await session.execute(
            select(DayDigest)
            .where(DayDigest.user_id == user_id, DayDigest.error.is_not(None))
            .order_by(DayDigest.received_at.desc())
            .limit(1)
        )
    ).scalar_one_or_none()
    week = (
        await session.execute(
            select(WeekReflection)
            .where(WeekReflection.user_id == user_id)
            .order_by(WeekReflection.week_start.desc())
            .limit(1)
        )
    ).scalar_one_or_none()
    records = dict(
        (s, int(n))
        for s, n in (
            await session.execute(
                select(KnowledgeRecord.status, func.count())
                .where(KnowledgeRecord.user_id == user_id)
                .group_by(KnowledgeRecord.status)
            )
        ).all()
    )
    return {
        "revision": settings.app_version,
        "at": now.isoformat(),
        "verdict": verdict(guardian, now, bool(ol["up"]), waiting),
        "roles": roles,
        "ollama": ol,
        "guardian": {
            "at": (guardian or {}).get("at"),
            "temperature_c": (guardian or {}).get("temperature_c"),
            "ollama_up": (guardian or {}).get("ollama_up"),
        },
        "days": {
            "waiting": waiting,
            "failed": failed,
            "read": read,
            "last_read_day": last.day.isoformat() if last else None,
            "last_read_at": _iso(last.processed_at) if last else None,
            "last_model": last.model if last else None,
            "last_error": (erred.error if erred else None),
        },
        "week": {
            "week_start": week.week_start.isoformat() if week else None,
            "read_at": _iso(week.processed_at) if week else None,
            "error": week.error if week else None,
        },
        "records": records,
    }
