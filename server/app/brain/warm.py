"""Keep the talking model loaded on the P4 (2026-10-27).

The first question after the card had been idle failed: loading the 4B from the HDD takes 60-70 s,
the role's timeout is 60 s, and the phone waits only 20 s before it answers itself and leaves the
Dell alone for 15 minutes. So the Dell loads the default role's model itself, at start and whenever
Ollama comes back without it, and nobody waits on the load.
"""

from __future__ import annotations

import logging

import httpx
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.model_config import load_models, resolve
from app.config import Settings

logger = logging.getLogger(__name__)

ROLE = "default"


def ollama_name(model_string: str) -> str:
    """LiteLLM's "<provider>/<name>" is Ollama's "<name>"."""
    return model_string.split("/", 1)[1] if "/" in model_string else model_string


LOAD_SECONDS = 300.0


async def warm(session: AsyncSession, settings: Settings) -> str:
    """Load the default role's local model if Ollama does not have it loaded. Says what it did."""
    spec = resolve(await load_models(session, settings), ROLE)
    base = str(spec.params.get("api_base") or "")
    if not base:
        return "hosted: nothing to load"
    name = ollama_name(spec.model_string)
    async with httpx.AsyncClient(timeout=LOAD_SECONDS) as client:
        ps = await client.get(base.rstrip("/") + "/api/ps", timeout=5.0)
        loaded = ps.json().get("models", [])
        if any(m.get("name") == name or m.get("model") == name for m in loaded):
            return f"{name} already loaded"
        # An empty prompt loads the model and answers nothing; it stays for the server's keep-alive.
        await client.post(base.rstrip("/") + "/api/generate", json={"model": name, "prompt": ""})
    return f"loaded {name}"
