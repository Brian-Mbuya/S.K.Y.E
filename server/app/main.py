"""Jarvis FastAPI application.

Routes: a public health check, an authenticated identity echo, the chat
endpoint, device registration, a static readiness page, and a throwaway chat
page. The reminder scheduler runs in the app lifespan.
"""

import logging
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import Depends, FastAPI
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles

from app.academics.api import router as academics_router
from app.actions import router as actions_router
from app.app_updates import router as app_updates_router
from app.auth.jwt import get_current_user_id
from app.chat import router as chat_router
from app.config import Settings, get_settings
from app.devices import router as devices_router
from app.ingest.api import router as ingest_router
from app.questions.api import router as questions_router
from app.retrieval.api import router as retrieval_router
from app.scheduling.scheduler import start_scheduler, stop_scheduler
from app.study.api import router as study_router
from app.tasks_api import router as tasks_router

# Surface app INFO logs (scheduler fires, brain cost/latency, extraction) to stdout.
logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")

_STATIC_DIR = Path(__file__).parent / "static"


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
app.mount("/static", StaticFiles(directory=_STATIC_DIR), name="static")
app.include_router(academics_router)
app.include_router(chat_router)
app.include_router(devices_router)
app.include_router(actions_router)
app.include_router(ingest_router)
app.include_router(questions_router)
app.include_router(study_router)
app.include_router(retrieval_router)
app.include_router(tasks_router)
app.include_router(app_updates_router)


@app.get("/", include_in_schema=False, response_class=FileResponse)
async def interface() -> FileResponse:
    return FileResponse(_STATIC_DIR / "index.html")


@app.get("/chat", include_in_schema=False, response_class=FileResponse)
async def chat_page() -> FileResponse:
    return FileResponse(_STATIC_DIR / "chat.html")


@app.get("/health")
async def health(settings: Settings = Depends(get_settings)) -> dict[str, str]:
    return {"status": "ok", "version": settings.app_version}


@app.get("/me")
async def me(user_id: str = Depends(get_current_user_id)) -> dict[str, str]:
    return {"user_id": user_id}
