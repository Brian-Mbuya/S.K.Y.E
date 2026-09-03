"""Jarvis FastAPI application — M0.

The root route serves the small M0 control surface. The API remains intentionally
limited to a public health check and an authenticated identity echo.
"""

from pathlib import Path

from fastapi import Depends, FastAPI
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles

from app.auth.jwt import get_current_user_id
from app.config import Settings, get_settings

_STATIC_DIR = Path(__file__).parent / "static"

app = FastAPI(title="Jarvis", version=get_settings().app_version)
app.mount("/static", StaticFiles(directory=_STATIC_DIR), name="static")


@app.get("/", include_in_schema=False, response_class=FileResponse)
async def interface() -> FileResponse:
    return FileResponse(_STATIC_DIR / "index.html")


@app.get("/health")
async def health(settings: Settings = Depends(get_settings)) -> dict[str, str]:
    return {"status": "ok", "version": settings.app_version}


@app.get("/me")
async def me(user_id: str = Depends(get_current_user_id)) -> dict[str, str]:
    return {"user_id": user_id}
