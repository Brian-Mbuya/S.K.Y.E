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
from sqlalchemy import text
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.api import router as academics_router
from app.academics.setup import router as academics_setup_router
from app.actions import router as actions_router
from app.app_updates import router as app_updates_router
from app.auth.jwt import get_current_user_id
from app.brain.model_check import verify_model_ids
from app.brain.model_config import load_models
from app.chat import router as chat_router
from app.config import Settings, get_settings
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

    Every check reports independently so a failure names itself. Only the
    database is fatal — without it nothing works. A model-config or provider
    problem degrades Jarvis to deterministic answers, which is still useful,
    so it is reported as ``degraded`` rather than taking the service down.
    """
    checks: dict[str, dict[str, Any]] = {}

    try:
        await session.execute(text("SELECT 1"))
        checks["database"] = {"ok": True}
    except Exception as exc:
        checks["database"] = {"ok": False, "detail": f"{type(exc).__name__}: {exc}"}

    models = {}
    try:
        models = await load_models(session)
        checks["model_config"] = {"ok": True, "roles": sorted(models)}
    except Exception as exc:
        checks["model_config"] = {"ok": False, "detail": str(exc)}

    ok, detail = await verify_model_ids(models, settings.gemini_api_key)
    checks["model_ids"] = {"ok": ok, "detail": detail}

    # The hash embedder is a development fixture. Serving retrieval on
    # pseudo-embeddings produces confident nonsense, so say so out loud.
    embedder_ok = settings.embedding_provider != "hash"
    checks["embeddings"] = {
        "ok": embedder_ok,
        "detail": (
            "hash stub — retrieval results are not semantically meaningful"
            if not embedder_ok
            else settings.embedding_provider
        ),
    }

    if not checks["database"]["ok"]:
        state = "unready"
        response.status_code = status.HTTP_503_SERVICE_UNAVAILABLE
    elif all(check["ok"] for check in checks.values()):
        state = "ready"
    else:
        state = "degraded"

    return {"status": state, "version": settings.app_version, "checks": checks}


@app.get("/me")
async def me(user_id: str = Depends(get_current_user_id)) -> dict[str, str]:
    return {"user_id": user_id}
