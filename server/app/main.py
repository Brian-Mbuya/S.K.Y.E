"""Jarvis FastAPI application.

Routes: liveness (`/healthz`), readiness (`/readyz`), an authenticated identity
echo, the chat endpoint, and the domain routers. The reminder scheduler runs in
the app lifespan.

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
from app.actions import router as actions_router
from app.app_updates import router as app_updates_router
from app.auth.jwt import get_current_user_id
from app.briefing.api import router as brief_router
from app.chat import router as chat_router
from app.config import Settings, get_settings
from app.console import router as console_router
from app.context.api import router as context_router
from app.conversations import router as conversations_router
from app.db import get_session
from app.devices import router as devices_router
from app.execution.api import router as jobs_router
from app.ingest.api import router as ingest_router
from app.ingest.review import router as document_review_router
from app.learning.api import router as learning_router
from app.notifications.api import router as reminders_router
from app.planner.api import router as planner_router
from app.questions.api import router as questions_router
from app.retrieval.api import router as retrieval_router
from app.retrieval.qa import router as qa_router
from app.scheduling.scheduler import start_scheduler, stop_scheduler
from app.self_knowledge.api import router as self_router
from app.self_knowledge.health import readiness
from app.study.api import router as study_router
from app.tasks_api import router as tasks_router

# Surface app INFO logs (scheduler fires, brain cost/latency, extraction) to stdout.
logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")


@asynccontextmanager
async def lifespan(_app: FastAPI) -> AsyncIterator[None]:
    settings = get_settings()
    if settings.scheduler_enabled:
        await start_scheduler(settings)
    try:
        yield
    finally:
        await stop_scheduler()


app = FastAPI(title="Jarvis", version=get_settings().app_version, lifespan=lifespan)
app.include_router(console_router)
app.include_router(brief_router)
app.include_router(academics_router)
app.include_router(academics_setup_router)
app.include_router(chat_router)
app.include_router(conversations_router)
app.include_router(devices_router)
app.include_router(reminders_router)
app.include_router(actions_router)
app.include_router(ingest_router)
app.include_router(document_review_router)
app.include_router(questions_router)
app.include_router(context_router)
app.include_router(learning_router)
app.include_router(planner_router)
app.include_router(self_router)
app.include_router(study_router)
app.include_router(retrieval_router)
app.include_router(qa_router)
app.include_router(tasks_router)
app.include_router(jobs_router)
app.include_router(app_updates_router)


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
