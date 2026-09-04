"""Model configuration: strings live in the `models` table, looked up by role.

No model-string literal appears in app/ code (a test enforces it). The seed
lives in the migration and in test fixtures only.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import TYPE_CHECKING, Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Model

if TYPE_CHECKING:
    from app.brain.provider import BrainProvider
    from app.config import Settings


@dataclass(frozen=True)
class ModelSpec:
    model_string: str
    params: dict[str, Any] = field(default_factory=dict)


async def load_models(session: AsyncSession) -> dict[str, ModelSpec]:
    rows = (await session.execute(select(Model))).scalars().all()
    specs = {row.role: ModelSpec(row.model_string, dict(row.params or {})) for row in rows}
    if "default" not in specs:
        raise RuntimeError("models table has no 'default' role; run migrations")
    return specs


async def build_brain(session: AsyncSession, settings: Settings) -> BrainProvider:
    # Local import avoids a module-load cycle (provider imports ModelSpec above).
    from app.brain.provider import BrainProvider

    return BrainProvider(models=await load_models(session), api_key=settings.gemini_api_key)
