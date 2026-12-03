"""Jarvis FastAPI application.

Routes: liveness (`/healthz`), readiness (`/readyz`), an authenticated identity
echo, and the domain routers. The reminder scheduler runs in the app lifespan.

v5 (docs/JARVIS_V5.md) mounts two sources of truth and nothing else:
commitments (timetable, deadlines, reminders, tasks) and signals (the context
bus and the rules over it). The study tower — chat, conversations, ingest,
questions, retrieval, the planner, FSRS, the morning brief and the
tool-approval loop — is not mounted. The modules stay
in the tree, dormant, so the tables and their migrations keep their history;
the routes are simply not served.

Liveness answers "is the process up". Readiness answers "can it actually serve"
— database, model config, and the configured model IDs. They are separate
because a dead Gemini key must not make Docker restart a container that is
still answering timetable questions correctly.
"""

import logging
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from typing import Any

from fastapi import Depends, FastAPI, Response, status
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.api import router as academics_router
from app.academics.setup import router as academics_setup_router
from app.app_updates import router as app_updates_router
from app.auth.jwt import get_current_user_id
from app.briefs import router as briefs_router
from app.config import Settings, get_settings
from app.console import router as console_router
from app.context.api import router as context_router
from app.db import get_session
from app.devices import router as devices_router
from app.films.api import router as films_router
from app.finance.api import router as finance_router
from app.knowledge_terms import router as knowledge_terms_router
from app.learning.api import router as learning_router
from app.learning.digests import router as digests_router
from app.learning.overview import router as overview_router
from app.learning.p4 import router as p4_router
from app.learning.records import router as records_router
from app.learning.taskmind import router as taskmind_router
from app.learning.teacher import router as teacher_router
from app.learning.trial import router as trial_router
from app.messages.api import router as messages_router
from app.notifications.api import router as reminders_router
from app.phone_memory import router as phone_memory_router
from app.scheduling.scheduler import start_scheduler, stop_scheduler
from app.self_knowledge.api import router as self_router
from app.self_knowledge.health import readiness
from app.talk import router as talk_router
from app.tasks_api import router as tasks_router
from app.world_news import router as world_router

# Surface app INFO logs (scheduler fires, brain cost/latency, extraction) to stdout.
logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")


@asynccontextmanager
async def lifespan(_app: FastAPI) -> AsyncIterator[None]:
    settings = get_settings()
    if settings.scheduler_enabled:
        # Every model call and background job, written down (app.p4log, 2026-12-01).
        from app import p4log

        p4log.install()
        await start_scheduler(settings)
    try:
        yield
    finally:
        await stop_scheduler()


app = FastAPI(title="Jarvis", version=get_settings().app_version, lifespan=lifespan)
app.include_router(console_router)
app.include_router(academics_router)
app.include_router(academics_setup_router)
app.include_router(devices_router)
app.include_router(reminders_router)
app.include_router(context_router)
app.include_router(learning_router)
app.include_router(finance_router)
app.include_router(messages_router)
app.include_router(self_router)
app.include_router(tasks_router)
app.include_router(app_updates_router)
app.include_router(talk_router)
app.include_router(digests_router)
app.include_router(records_router)
app.include_router(p4_router)
app.include_router(taskmind_router)
app.include_router(teacher_router)
app.include_router(overview_router)
app.include_router(world_router)
app.include_router(trial_router)
app.include_router(briefs_router)
app.include_router(phone_memory_router)
app.include_router(knowledge_terms_router)
app.include_router(films_router)


@app.get("/healthz")
async def healthz(settings: Settings = Depends(get_settings)) -> dict[str, str]:
    """Liveness. No dependencies — if this fails, the process is broken."""
    return {"status": "ok", "version": settings.app_version}


@app.get("/readyz")
async def readyz(
    response: Response,
    session: AsyncSession = Depends(get_session),
    settings: Settings = Depends(get_settings),
) -> dict[str, Any]:
    """Readiness: database, model config, and live model IDs.

    The checks themselves live in ``self_knowledge.health`` so this endpoint and
    the ``get_system_health`` tool cannot drift. A health answer from Jarvis
    that disagrees with the health endpoint would be worse than none.
    """
    report = await readiness(session, settings)
    if report["status"] == "unready":
        response.status_code = status.HTTP_503_SERVICE_UNAVAILABLE
    return report


@app.get("/me")
async def me(user_id: str = Depends(get_current_user_id)) -> dict[str, str]:
    return {"user_id": user_id}
