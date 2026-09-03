"""APScheduler wiring: one in-process interval job that scans the reminders
table. No LLM anywhere in the firing path.
"""

from __future__ import annotations

import logging

from apscheduler.schedulers.asyncio import AsyncIOScheduler
from apscheduler.triggers.interval import IntervalTrigger

from app.config import Settings
from app.db import SessionLocal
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
    scheduler.start()
    _scheduler = scheduler
    logger.info("scheduler started (every %ds)", settings.scheduler_interval_seconds)


async def stop_scheduler() -> None:
    global _scheduler
    if _scheduler is not None:
        _scheduler.shutdown(wait=False)
        _scheduler = None
