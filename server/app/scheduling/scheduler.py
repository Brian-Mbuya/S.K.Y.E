"""APScheduler wiring: in-process interval jobs.

Several of them, and they are not the same kind of thing. The reminder tick
scans a table the user filled in and fires what is due — no judgement, no
suppression, no LLM anywhere in that path. The proactive tick decides whether
Jarvis has anything worth saying unprompted, and is off unless explicitly
enabled. The retention tick deletes context events past the expiry that was
fixed when they were written.

They are separate jobs on purpose: a proactive evaluation that throws, or a
purge that finds the table locked, must never be able to stop a reminder from
firing.
"""

from __future__ import annotations

from typing import Any

import asyncio
import logging
from datetime import UTC, datetime, timedelta
from zoneinfo import ZoneInfo

from apscheduler.schedulers.asyncio import AsyncIOScheduler
from apscheduler.triggers.cron import CronTrigger
from apscheduler.triggers.interval import IntervalTrigger

from app.brain.model_config import brain_unavailable, build_brain
from app.briefing.service import write_brief
from app.config import Settings
from app.context.service import purge_expired
from app.db import SessionLocal
from app.execution.runner import run_once as run_jobs_once
from app.films.slate import LOVED
from app.learning import mobility, portrait, reflect, selfexam, teacher, weekly
from app.learning.policy import PolicyConfig
from app.learning.tick import run_once
from app.notifications.fcm import get_fcm_sender
from app.scheduling.service import run_due

logger = logging.getLogger(__name__)

_scheduler: AsyncIOScheduler | None = None



def _logged(name: str, fn: Any) -> Any:
    """A background job, written to the P4 log with its time and outcome ([app.p4log], 2026-12-01)."""
    from app import p4log

    async def run(*args: Any, **kwargs: Any) -> Any:
        async with p4log.job(name):
            return await fn(*args, **kwargs)

    run.__name__ = getattr(fn, "__name__", name)
    return run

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
        policy = PolicyConfig(holdout_rate=settings.proactive_holdout_rate)
        async with SessionLocal() as session:
            decision = await run_once(session, fcm, settings.jarvis_user_id, policy=policy)
            await session.commit()
        if decision["speaks"]:
            logger.info(
                "proactive: %s delivered to %d device(s)",
                decision["action"],
                decision["delivered_to"],
            )
        elif decision.get("withheld_action"):
            logger.info("proactive: withheld %s (holdout)", decision["withheld_action"])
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


async def _retention_tick(settings: Settings) -> None:
    """Delete context events whose retention has run out.

    Retention is fixed on every event at write time (7D), and until this job
    existed nothing enforced it: `purge_expired` ran only when someone called
    the endpoint. A retention nobody enforces is a promise nobody kept, and the
    events in question are the most personal rows in the database.
    """
    try:
        async with SessionLocal() as session:
            purged = await purge_expired(session, settings.jarvis_user_id)
            await session.commit()
        if purged:
            logger.info("retention: purged %d expired context event(s)", purged)
    except Exception as exc:  # a failed purge is retried next interval, never fatal
        logger.warning("retention tick failed: %s", exc)


async def _mobility_tick(settings: Settings) -> None:
    """One row of the departure dataset, and the outcomes that are now knowable.

    Shadow only. Nothing here can reach the user, so it does not need the
    proactive flag — but it is still its own job, because a query over the
    place log must never be in the reminder tick's way.
    """
    try:
        async with SessionLocal() as session:
            outcome = await mobility.tick(session, settings.jarvis_user_id)
            await session.commit()
        if outcome["resolved"] or outcome["predicted"]:
            logger.info(
                "mobility: resolved %d departure outcome(s), predicted %s",
                outcome["resolved"],
                outcome["predicted"],
            )
    except Exception as exc:  # a shadow that fails is a shadow that logs and waits
        logger.warning("mobility tick failed: %s", exc)


# One reading at a time: the six-hourly tick and Sunday evening's run the same job.
_reflect_lock = asyncio.Lock()


async def _world_tick(settings: Settings) -> None:
    """The news that could change his day, every three hours (2026-10-20). Its own job: a feed or a
    model that is down never holds up anything else."""
    from app import world_news

    try:
        async with SessionLocal() as session:
            items = await world_news.refresh(session, settings, settings.jarvis_user_id)
            await session.commit()
        logger.info("world news: kept %d headline(s)", len(items))
    except Exception as exc:
        logger.warning("world news tick failed: %s", exc)


async def _films_catalog_tick(settings: Settings) -> None:
    """IMDb's ratings, weekly, and its titles, monthly (2026-11-04). A tick, not a Sunday cron, so a
    week the Dell was off
    is caught up as soon as it is on. No model here."""
    from app.films import catalog

    try:
        async with SessionLocal() as session:
            await catalog.refresh(session, settings.jarvis_user_id)
    except Exception as exc:  # the file or the network down: next tick
        logger.warning("films catalog tick failed: %s", exc)


async def _films_judge_tick(settings: Settings) -> None:
    """The P4 reads a few plots, at night, between the day readings (2026-11-04). Its own job: a hot
    card or a dead wiki
    holds up nothing else, and a passive P4 cools for the rest of the half hour."""
    from app.films import judge

    if _reflect_lock.locked() or datetime.now(ZoneInfo("Africa/Nairobi")).hour >= 8:
        return

    def cool() -> bool:
        return reflect.heat_ok(reflect.read_status(settings.p4_status_path), datetime.now(UTC))[0]

    try:
        if not cool():
            return
        async with SessionLocal() as session:
            done = await judge.tick(
                session, settings, settings.jarvis_user_id, also=set(LOVED), cool=cool
            )
        if done:
            logger.info("films: the P4 read %d plot(s)", done)
    except Exception as exc:
        logger.warning("films judge tick failed: %s", exc)


async def _trial_tick(settings: Settings) -> None:
    """The one-week trial (2026-10-21): yesterday scored with every model, old, new and shadow.
    Heavy maths, so it runs in a thread and never holds up anything else."""
    from app.learning import trial

    try:
        async with SessionLocal() as session:
            done = await trial.run(session, settings.jarvis_user_id)
            await session.commit()
        if done:
            logger.info("trial: scored %s", ", ".join(done))
    except Exception as exc:
        logger.warning("trial tick failed: %s", exc)


async def _reflect_tick(settings: Settings) -> None:
    """His queued days, read by the P4 (Brief v2, milestone 1): on start and every six hours.

    Its own job: a P4 that is hot, off or slow must never hold up a reminder.
    """
    if _reflect_lock.locked():
        return
    async with _reflect_lock:
        await _reflect_run(settings)


async def _reflect_run(settings: Settings) -> None:
    try:
        done = await reflect.run_backlog(
            SessionLocal,
            settings,
            settings.jarvis_user_id,
            status=lambda: reflect.read_status(settings.p4_status_path),
        )
        if done:
            logger.info("reflection: read %d day(s): %s", len(done), ", ".join(done))
        # Then the week, once it is Sunday evening (milestone 3): its days are read first.
        week = await weekly.run_week(
            SessionLocal,
            settings,
            settings.jarvis_user_id,
            status=lambda: reflect.read_status(settings.p4_status_path),
        )
        if week:
            logger.info("reflection: week %s read", week)
        # Then the teacher (15 Oct): the phone model's readings checked while the card is cool.
        ok, why = reflect.heat_ok(
            reflect.read_status(settings.p4_status_path), datetime.now(UTC), limit=reflect.RUN_MAX_C
        )
        if ok:
            async with SessionLocal() as session:
                # His verdicts first, so tonight's readings are made with them; then her marks.
                await selfexam.run(
                    session,
                    settings,
                    settings.jarvis_user_id,
                    cool=lambda: reflect.heat_ok(
                        reflect.read_status(settings.p4_status_path),
                        datetime.now(UTC),
                        limit=reflect.RUN_MAX_C,
                    )[0],
                )
                await teacher.teach(session, settings, settings.jarvis_user_id)
                await portrait.read_group_dates(session, settings, settings.jarvis_user_id)
        else:
            logger.info("teacher waits: %s", why)
    except Exception as exc:  # a failed run leaves its days for the next one
        logger.warning("reflection tick failed: %s", exc)


async def _brief_tick(settings: Settings) -> None:
    """Write today's brief once it is past five and it has not been written.

    The only model call left that nobody waits on. It is a tick rather than a
    05:00 cron so a morning the Dell was off is caught up as soon as it is on.
    """
    try:
        async with SessionLocal() as session:
            brain = None
            if await brain_unavailable(session, settings, "cheap") is None:
                brain = await build_brain(session, settings)
            row = await write_brief(session, settings.jarvis_user_id, brain=brain)
            await session.commit()
        if row is not None:
            logger.info("brief: wrote %s (%s)", row.brief_date, row.model)
    except Exception as exc:  # the morning must not depend on this
        logger.warning("brief tick failed: %s", exc)


async def _warm_tick(settings: Settings) -> None:
    """The talking model kept loaded on the P4: his first question is not the one that loads it."""
    from app.brain.warm import warm

    try:
        async with SessionLocal() as session:
            did = await warm(session, settings)
        if did.startswith("loaded"):
            logger.info("warm: %s", did)
    except Exception as exc:  # Ollama down or starting: the next tick tries again
        logger.info("warm tick: %s", type(exc).__name__)


def nudge_reflection(delay_s: int = 120) -> None:
    """A day just arrived: read the backlog in two minutes rather than at the next six-hourly run.

    The Dell is on only some of the time; a day the phone delivers just after start would
    otherwise wait six hours. Several deliveries in a row move the run once.
    """
    job = _scheduler.get_job("reflect_tick") if _scheduler is not None else None
    if job is None:
        return
    at = datetime.now(UTC) + timedelta(seconds=delay_s)
    if job.next_run_time is None or job.next_run_time > at:
        job.modify(next_run_time=at)


async def start_scheduler(settings: Settings) -> None:
    global _scheduler
    if _scheduler is not None:
        return
    await _tick(settings, reconcile=True)  # reconcile anything missed while down
    # And enforce retention immediately: the Dell loses power and comes back,
    # and an interval that only fires after six hours of uptime may never fire.
    await _retention_tick(settings)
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
            _logged("proactive", _proactive_tick),
            IntervalTrigger(seconds=settings.proactive_interval_seconds),
            args=[settings],
            id="proactive_tick",
            replace_existing=True,
            max_instances=1,
        )
    if settings.job_worker_enabled:
        scheduler.add_job(
            _logged("job", _job_tick),
            IntervalTrigger(seconds=settings.job_worker_interval_seconds),
            args=[settings],
            id="command_job_tick",
            replace_existing=True,
            max_instances=1,
        )
    # Not optional and not behind a flag: it is the enforcement half of a
    # consent the user already gave.
    scheduler.add_job(
        _logged("retention", _retention_tick),
        IntervalTrigger(seconds=settings.retention_interval_seconds),
        args=[settings],
        id="retention_tick",
        replace_existing=True,
        max_instances=1,
    )
    scheduler.add_job(
        _logged("mobility", _mobility_tick),
        IntervalTrigger(seconds=settings.mobility_interval_seconds),
        args=[settings],
        id="mobility_tick",
        replace_existing=True,
        max_instances=1,
    )
    # His queued days for the P4: a minute after start (the guardian brings Ollama up first),
    # then every six hours while the Dell is on (Brief v2, settled decision 1).
    scheduler.add_job(
        _logged("reflect", _reflect_tick),
        IntervalTrigger(hours=settings.reflect_interval_hours),
        args=[settings],
        id="reflect_tick",
        replace_existing=True,
        max_instances=1,
        next_run_time=datetime.now(UTC) + timedelta(seconds=60),
    )
    # And Sunday evening, his time, for the week (his answer, 14 Oct): the same tick, so the
    # week's days are read first and the heat check holds.
    scheduler.add_job(
        _logged("reflect", _reflect_tick),
        CronTrigger(day_of_week="sun", hour=19, minute=5, timezone="Africa/Nairobi"),
        args=[settings],
        id="reflect_week",
        replace_existing=True,
        max_instances=1,
    )
    scheduler.add_job(
        _logged("world", _world_tick),
        IntervalTrigger(hours=3),
        args=[settings],
        id="world_tick",
        replace_existing=True,
        max_instances=1,
        next_run_time=datetime.now(UTC) + timedelta(seconds=150),
    )
    scheduler.add_job(
        _logged("films_catalog", _films_catalog_tick),
        IntervalTrigger(hours=6),
        args=[settings],
        id="films_catalog_tick",
        replace_existing=True,
        max_instances=1,
        next_run_time=datetime.now(UTC) + timedelta(seconds=300),
    )
    scheduler.add_job(
        _logged("films_judge", _films_judge_tick),
        IntervalTrigger(minutes=30),
        args=[settings],
        id="films_judge_tick",
        replace_existing=True,
        max_instances=1,
    )
    scheduler.add_job(
        _logged("trial", _trial_tick),
        CronTrigger(hour=3, minute=30, timezone="Africa/Nairobi"),
        args=[settings],
        id="trial_tick",
        replace_existing=True,
        max_instances=1,
        next_run_time=datetime.now(UTC) + timedelta(seconds=240),
    )
    scheduler.add_job(
        _logged("warm", _warm_tick),
        IntervalTrigger(minutes=10),
        args=[settings],
        id="warm_tick",
        replace_existing=True,
        max_instances=1,
        next_run_time=datetime.now(UTC) + timedelta(seconds=30),
    )
    # The morning brief is not scheduled (v5): it was a model writing prose
    # over study data no screen shows any more, and the 1.7B once invented
    # deadlines from nothing. ``_brief_tick`` stays importable, dormant.
    scheduler.start()
    _scheduler = scheduler
    logger.info(
        "scheduler started (reminders every %ds, proactive %s, command jobs %s, retention %ds)",
        settings.scheduler_interval_seconds,
        f"every {settings.proactive_interval_seconds}s" if settings.proactive_enabled else "off",
        f"every {settings.job_worker_interval_seconds}s" if settings.job_worker_enabled else "off",
        settings.retention_interval_seconds,
    )


async def stop_scheduler() -> None:
    global _scheduler
    if _scheduler is not None:
        _scheduler.shutdown(wait=False)
        _scheduler = None
