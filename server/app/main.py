"""Jarvis FastAPI application.

Routes: a public health check, an authenticated identity echo, the M1 chat
endpoint, a static readiness page, and a throwaway chat page.
"""

from pathlib import Path

from fastapi import Depends, FastAPI
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles

from app.auth.jwt import get_current_user_id
from app.chat import router as chat_router
from app.config import Settings, get_settings

_STATIC_DIR = Path(__file__).parent / "static"

app = FastAPI(title="Jarvis", version=get_settings().app_version)
app.mount("/static", StaticFiles(directory=_STATIC_DIR), name="static")
app.include_router(chat_router)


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
