"""What Skye is doing right now, on the phone, the Dell and the P4 (19 Oct, Brian's pack, brief 05).

``GET /learning/overview`` gathers, read-only, what the console shows in its Status panel: the
phone's last snapshot and how old it is (its build, battery, place, outbox, watch); the Dell's
revision and when the P4's next read window is; the P4's own verdict (``GET /learning/p4``, which
never loads a model); each of his recent days as a job with a precise state and its reason
(DONE, QUEUED for the next window, WAITING on the guardian or Ollama, FAILED with its error);
the week's reading; the teacher's counts. Message words never leave this endpoint: the teacher
part is counts and kinds only. Nothing here decides or changes anything.
"""

from __future__ import annotations

from datetime import UTC, datetime
from typing import Annotated, Any

from fastapi import APIRouter, Depends
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.config import Settings, get_settings
from app.db import get_session
from app.learning import p4 as p4_status
from app.models import DayDigest, PhoneReading, Preference

router = APIRouter(prefix="/learning", tags=["learning"])

PHONE_STALE_S = 2 * 60 * 60
MAX_TRIES = 3


def _iso(at: datetime | None) -> str | None:
    if at is None:
        return None
    return (at if at.tzinfo else at.replace(tzinfo=UTC)).isoformat()


def _aware(at: datetime) -> datetime:
    return at if at.tzinfo else at.replace(tzinfo=UTC)


def job_state(
    processed_at: datetime | None,
    attempts: int,
    error: str | None,
    verdict: str,
    next_read: datetime | None,
) -> tuple[str, str]:
    """One day's digest as a job: its state and the reason, in words."""
    if processed_at is not None:
        return "DONE", "read by the P4"
    if attempts >= MAX_TRIES:
        return "FAILED", f"gave up after {attempts} tries" + (f": {error}" if error else "")
    if verdict in ("no-guardian", "guardian-stale"):
        return "WAITING", "the P4's guardian is not running; kept until it is"
    if verdict == "ollama-down":
        return "WAITING", "the P4's model server is down; kept until it is up"
    if error:
        return "FAILED", f"{error}; retry {attempts + 1}/{MAX_TRIES} at the next window"
    when = f" at {next_read.strftime('%H:%M')} UTC" if next_read else ""
    return "QUEUED", f"waits for the P4's next read window{when}"


def _next_read() -> datetime | None:
    """When the reflection tick runs next, if the scheduler is up in this process."""
    try:
        from app.scheduling import scheduler

        s = scheduler._scheduler
        job = s.get_job("reflect_tick") if s is not None else None
        at = job.next_run_time if job is not None else None
        return _aware(at) if at is not None else None
    except Exception:  # an observability read never fails the page
        return None


@router.get("/overview")
async def overview(
    user_id: Annotated[str, Depends(get_current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
    settings: Annotated[Settings, Depends(get_settings)],
) -> dict[str, Any]:
    now = datetime.now(UTC)
    p4 = await p4_status.p4(user_id, session, settings)
    next_read = _next_read()

    pref = (
        await session.execute(
            select(Preference).where(Preference.user_id == user_id, Preference.key == "phone.brain")
        )
    ).scalar_one_or_none()
    phone: dict[str, Any] = {"seen": False}
    if pref is not None and isinstance(pref.value, dict):
        snap = pref.value.get("snapshot") or {}
        debug = snap.get("debug") or {}
        received = pref.value.get("received_at")
        age = None
        try:
            age = int((now - _aware(datetime.fromisoformat(str(received)))).total_seconds())
        except ValueError:
            pass
        phone = {
            "seen": True,
            "received_at": received,
            "age_s": age,
            "stale": age is None or age > PHONE_STALE_S,
            "app": debug.get("app"),
            "battery": snap.get("battery"),
            "charging": snap.get("charging"),
            "place": snap.get("currentPlace"),
            "state": snap.get("currentState"),
            "outbox_pending": debug.get("outboxPending"),
            "watch_linked": debug.get("watchLinked"),
        }

    days = (
        (
            await session.execute(
                select(DayDigest)
                .where(DayDigest.user_id == user_id)
                .order_by(DayDigest.day.desc())
                .limit(10)
            )
        )
        .scalars()
        .all()
    )
    jobs = []
    for d in days:
        state, why = job_state(d.processed_at, d.attempts, d.error, p4["verdict"], next_read)
        jobs.append(
            {
                "id": d.digest_id,
                "day": d.day.isoformat(),
                "state": state,
                "why": why,
                "received_at": _iso(d.received_at),
                "processed_at": _iso(d.processed_at),
                "attempts": d.attempts,
                "model": d.model,
            }
        )

    async def count(*where: Any) -> int:
        q = select(func.count()).select_from(PhoneReading).where(PhoneReading.user_id == user_id)
        return int((await session.execute(q.where(*where))).scalar() or 0)

    teacher = {
        "readings": await count(),
        "checked": await count(PhoneReading.checked_at.is_not(None)),
        "lessons": await count(PhoneReading.lesson.is_(True)),
        "waiting": await count(PhoneReading.checked_at.is_(None), PhoneReading.attempts < 2),
    }
    return {
        "at": now.isoformat(),
        "dell": {"revision": settings.app_version, "next_read": _iso(next_read)},
        "phone": phone,
        "p4": p4,
        "jobs": jobs,
        "teacher": teacher,
    }
