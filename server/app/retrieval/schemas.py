"""Schemas for hybrid retrieval."""

from __future__ import annotations

from pydantic import BaseModel


class SearchResult(BaseModel):
    id: str
    kind: str  # "note" | "memory"
    text: str
    score: float
