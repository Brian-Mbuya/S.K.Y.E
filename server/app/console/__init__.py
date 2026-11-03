"""The console: Jarvis's own screen on the machine that hosts him.

One static page, served by the same process as the API, that shows what the
phone shows and what the phone cannot — readiness, the roles and where they
run, what has been read from the papers, today's plan, the durable jobs, and a
chat pane. It is deliberately a *window onto the API*: every number on it comes
from an endpoint the phone could also call, and nothing is computed here.

The page is public because it contains nothing; it asks for the same bearer
token the phone holds and keeps it in the browser. No secret is served.
"""

from __future__ import annotations

from pathlib import Path

from fastapi import APIRouter
from fastapi.responses import HTMLResponse

from app.console.watch import router as watch_router

router = APIRouter(tags=["console"])
router.include_router(watch_router)

_PAGE = Path(__file__).parent / "index.html"
_SKYE = Path(__file__).parent / "skye.html"


@router.get("/", response_class=HTMLResponse, include_in_schema=False)
@router.get("/console", response_class=HTMLResponse, include_in_schema=False)
async def console() -> HTMLResponse:
    return HTMLResponse(_PAGE.read_text(encoding="utf-8"))


@router.get("/skye", response_class=HTMLResponse, include_in_schema=False)
async def skye() -> HTMLResponse:
    """The Dell's own window (2026-11-03): what the P4 did, his corrections, a line to Skye."""
    return HTMLResponse(_SKYE.read_text(encoding="utf-8"))
