"""Verify that configured model IDs actually exist at the provider.

Model IDs rot. Gemini shipped 3.5 → 3.8 inside four months and the entire 2.5
line is scheduled for shutdown around 16 Oct 2026. A role pointing at a retired
ID fails at the worst possible moment — mid-request, in a way that looks like a
bug in Jarvis.

This runs as a *readiness* check rather than a startup gate: the host is a
single desktop behind a home connection, and a transient DNS failure must not
stop the container from booting and serving deterministic (non-LLM) answers.
See `docs/adr/0004-model-id-verification.md`.
"""

from __future__ import annotations

import logging
from time import monotonic

import httpx

from app.brain.model_config import ModelSpec

logger = logging.getLogger(__name__)

_LIST_URL = "https://generativelanguage.googleapis.com/v1beta/models"
_CACHE_TTL_SECONDS = 900
_TIMEOUT_SECONDS = 5.0

# (expires_at, available model ids)
_cache: tuple[float, frozenset[str]] | None = None


def _bare(model_string: str) -> str:
    """Strip any provider prefix: ``vendor/some-model`` and ``models/some-model``
    both reduce to ``some-model``, which is what the list endpoint returns."""
    return model_string.rsplit("/", 1)[-1]


async def available_models(api_key: str) -> frozenset[str]:
    """Model IDs the provider currently serves. Cached; raises on failure."""
    global _cache
    now = monotonic()
    if _cache is not None and _cache[0] > now:
        return _cache[1]

    async with httpx.AsyncClient(timeout=_TIMEOUT_SECONDS) as client:
        response = await client.get(_LIST_URL, params={"key": api_key, "pageSize": 200})
        response.raise_for_status()
        payload = response.json()

    names = frozenset(_bare(entry["name"]) for entry in payload.get("models", []))
    _cache = (now + _CACHE_TTL_SECONDS, names)
    return names


async def verify_model_ids(models: dict[str, ModelSpec], api_key: str | None) -> tuple[bool, str]:
    """Check every configured role against the provider's live model list.

    Returns ``(ok, detail)``. The detail names the offending role, the dead ID,
    and enough valid IDs to fix it without leaving the logs.
    """
    if not api_key:
        return False, "no API key configured"
    if not models:
        return False, "models table is empty; run migrations"

    try:
        available = await available_models(api_key)
    except Exception as exc:  # network, auth, or a provider-side change
        return False, f"could not list provider models: {type(exc).__name__}: {exc}"

    missing = {
        role: spec.model_string
        for role, spec in models.items()
        if _bare(spec.model_string) not in available
    }
    if missing:
        broken = ", ".join(f"{role}={model!r}" for role, model in sorted(missing.items()))
        # Suggest ids from the same family as whatever is configured, so the
        # hint stays useful after a provider swap. No vendor literal here —
        # model strings live in the models table (see test_no_model_literals).
        families = {_bare(spec.model_string).split("-", 1)[0] for spec in models.values()}
        related = sorted(m for m in available if m.split("-", 1)[0] in families)
        valid = ", ".join(related[:12] or sorted(available)[:12])
        return False, f"unknown model id(s): {broken}. Valid ids include: {valid}"

    return True, f"{len(models)} role(s) verified"


def reset_cache() -> None:
    """Drop the memoised model list. For tests and for a forced re-check."""
    global _cache
    _cache = None
