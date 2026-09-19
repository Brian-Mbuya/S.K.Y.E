"""Model configuration: strings live in the `models` table, looked up by role.

No model-string literal appears in app/ code (a test enforces it). The seed
lives in the migration and in test fixtures only.
"""

from __future__ import annotations

from collections.abc import Mapping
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

    @property
    def self_hosted(self) -> bool:
        """The row names its own endpoint, so no hosted key is involved.

        ADR 0011 configures a local model by putting ``api_base`` in the row's
        params. That is the one fact separating "runs on this machine" from
        "runs at a provider that bills a key", so it is the one fact tested.
        """
        return bool(self.params.get("api_base"))


def resolve(models: Mapping[str, ModelSpec], role: str) -> ModelSpec:
    """The row for ``role``, or ``default`` when the role has none."""
    return models.get(role) or models["default"]


def unavailable_reason(
    models: Mapping[str, ModelSpec], settings: Settings, role: str = "default"
) -> str | None:
    """Why ``role`` cannot run right now, or ``None`` when it can.

    A hosted model needs the provider key; a self-hosted row does not. So a
    server with no key at all still reasons, as long as the roles it uses point
    at local endpoints — the key is evidence about *hosted* models only.
    """
    if settings.gemini_api_key or resolve(models, role).self_hosted:
        return None
    return (
        f"No GEMINI_API_KEY configured on the server and the {role!r} model is hosted. "
        "Set the key, or point the role at a local endpoint (ADR 0011)."
    )


async def brain_unavailable(
    session: AsyncSession, settings: Settings, role: str = "default"
) -> str | None:
    """``unavailable_reason`` against the live models table."""
    return unavailable_reason(await load_models(session), settings, role)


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
