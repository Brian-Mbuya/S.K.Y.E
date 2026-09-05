"""Authenticated hybrid-search endpoint (also useful for debugging recall)."""

from __future__ import annotations

from fastapi import APIRouter, Depends, Query
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.config import Settings, get_settings
from app.db import get_session
from app.memory.embeddings import get_embedder
from app.retrieval.schemas import SearchResult
from app.retrieval.service import hybrid_search

router = APIRouter(tags=["retrieval"])


@router.get("/search", response_model=list[SearchResult])
async def search(
    q: str = Query(min_length=1),
    limit: int = 5,
    user_id: str = Depends(get_current_user_id),
    settings: Settings = Depends(get_settings),
    session: AsyncSession = Depends(get_session),
) -> list[SearchResult]:
    return await hybrid_search(
        session, user_id, q, embedder=get_embedder(settings), limit=max(1, min(limit, 25))
    )
