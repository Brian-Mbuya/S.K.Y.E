"""APScheduler wiring: in-process interval jobs.

Two of them, and they are not the same kind of thing. The reminder tick scans a
table the user filled in and fires what is due — no judgement, no suppression,
no LLM anywhere in that path. The proactive tick decides whether Jarvis has
anything worth saying unprompted, and is off unless explicitly enabled.

They are separate jobs on purpose: a proactive evaluation that throws must never
be able to stop a reminder from firing.
"""

from __future__ import annotations

import logging

from apscheduler.schedulers.asyncio import AsyncIOScheduler
from apscheduler.triggers.interval import IntervalTrigger

from app.config import Settings
from app.db import SessionLocal
from app.execution.runner import run_once as run_jobs_once
from app.learning.tick import run_once
from app.notifications.fcm import get_fcm_sender
from app.scheduling.service import run_due

logger = logging.getLogger(__name__)

_scheduler: AsyncIOScheduler | None = None


async def _tick(settings: Settings, *, reconcile: bool = False) -> None:
    try:
        fcm = get_fcm_sender(settings)
        async with SessionLocal() as session:
            fired = await run_due(
                session,
                fcm,
                reconcile=reconcile,
                missed_window_minutes=settings.missed_fire_window_minutes,
            )
        if fired:
            logger.info("scheduler fired %d reminder(s)", fired)
    except Exception as exc:  # a scheduler failure must never crash the process
        logger.warning("scheduler tick failed: %s", exc)


async def _proactive_tick(settings: Settings) -> None:
    """One proactive evaluation. Usually decides nothing, and logs that it did."""
    try:
        fcm = get_fcm_sender(settings)
        async with SessionLocal() as session:
            decision = await run_once(session, fcm, settings.jarvis_user_id)
            await session.commit()
        if decision["speaks"]:
            logger.info(
                "proactive: %s delivered to %d device(s)",
                decision["action"],
                decision["delivered_to"],
            )
    except Exception as exc:  # never let a nudge failure disturb the reminder job
        logger.warning("proactive tick failed: %s", exc)


async def _job_tick(settings: Settings) -> None:
    """One pass over `command_jobs` (ADR 0009).

    A third scheduler job, for the same reason the proactive tick is a second
    one: work queued here can be slow, wrong or stuck, and none of that may ever
    delay a reminder (N9).
    """
    try:
        outcome = await run_jobs_once(settings)
        if outcome.get("ran"):
            logger.info(
                "command job %s finished tick in state %s", outcome["ran"], outcome.get("state")
            )
    except Exception as exc:  # a job failure is data, not a reason to crash
        logger.warning("command job tick failed: %s", exc)


async def start_scheduler(settings: Settings) -> None:
    global _scheduler
    if _scheduler is not None:
        return
    await _tick(settings, reconcile=True)  # reconcile anything missed while down
    scheduler = AsyncIOScheduler(timezone="UTC")
    scheduler.add_job(
        _tick,
        IntervalTrigger(seconds=settings.scheduler_interval_seconds),
        args=[settings],
        id="reminder_tick",
        replace_existing=True,
        max_instances=1,
    )
    if settings.proactive_enabled:
        scheduler.add_job(
            _proactive_tick,
            IntervalTrigger(seconds=settings.proactive_interval_seconds),
            args=[settings],
            id="proactive_tick",
            replace_existing=True,
            max_instances=1,
        )
    if settings.job_worker_enabled:
        scheduler.add_job(
            _job_tick,
            IntervalTrigger(seconds=settings.job_worker_interval_seconds),
            args=[settings],
            id="command_job_tick",
            replace_existing=True,
            max_instances=1,
        )
    scheduler.start()
    _scheduler = scheduler
    logger.info(
        "scheduler started (reminders every %ds, proactive %s, command jobs %s)",
        settings.scheduler_interval_seconds,
        f"every {settings.proactive_interval_seconds}s" if settings.proactive_enabled else "off",
        f"every {settings.job_worker_interval_seconds}s" if settings.job_worker_enabled else "off",
    )


async def stop_scheduler() -> None:
    global _scheduler
    if _scheduler is not None:
        _scheduler.shutdown(wait=False)
        _scheduler = None
