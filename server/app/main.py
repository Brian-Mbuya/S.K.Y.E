"""Jarvis FastAPI application — M0.

Two routes only: a public health check and an authenticated identity echo.
No database access, no tools, no AI yet.
"""

from fastapi import Depends, FastAPI

from app.auth.jwt import get_current_user_id
from app.config import Settings, get_settings

app = FastAPI(title="Jarvis", version=get_settings().app_version)


@app.get("/health")
async def health(settings: Settings = Depends(get_settings)) -> dict[str, str]:
    return {"status": "ok", "version": settings.app_version}


@app.get("/me")
async def me(user_id: str = Depends(get_current_user_id)) -> dict[str, str]:
    return {"user_id": user_id}
