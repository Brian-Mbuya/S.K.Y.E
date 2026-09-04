"""Embedding interface.

Default is a deterministic hash-based stub (zero external dependencies):
embeddings are written now but not *queried* until M7, so a real model is
unnecessary yet. A real Ollama ``embeddinggemma`` implementation is available and
opt-in via config.
"""

from __future__ import annotations

import hashlib
import logging
import struct
from typing import TYPE_CHECKING, Protocol

import httpx

if TYPE_CHECKING:
    from app.config import Settings

logger = logging.getLogger(__name__)

EMBEDDING_DIM = 768


class Embedder(Protocol):
    dim: int
    model_version: str

    async def embed(self, text: str) -> list[float]: ...


class HashEmbedder:
    """Deterministic pseudo-embeddings from a hash — stable for a given text but
    not semantically meaningful. Adequate until real retrieval (M7)."""

    dim = EMBEDDING_DIM
    model_version = "hash-v1"

    async def embed(self, text: str) -> list[float]:
        out: list[float] = []
        counter = 0
        while len(out) < self.dim:
            digest = hashlib.sha256(f"{counter}:{text}".encode()).digest()
            for i in range(0, len(digest), 4):
                if len(out) >= self.dim:
                    break
                (value,) = struct.unpack(">I", digest[i : i + 4])
                out.append((value / 0xFFFFFFFF) * 2.0 - 1.0)
            counter += 1
        return out


class OllamaEmbedder:
    """Real embeddings via a local Ollama server. Opt-in."""

    dim = EMBEDDING_DIM

    def __init__(self, base_url: str, model: str) -> None:
        self._url = base_url.rstrip("/")
        self._model = model
        self.model_version = model

    async def embed(self, text: str) -> list[float]:
        async with httpx.AsyncClient(timeout=30.0) as client:
            response = await client.post(
                f"{self._url}/api/embeddings", json={"model": self._model, "prompt": text}
            )
            response.raise_for_status()
            data = response.json()
        return [float(x) for x in data["embedding"]]


def get_embedder(settings: Settings) -> Embedder:
    if settings.embedding_provider == "ollama":
        return OllamaEmbedder(settings.ollama_base_url, settings.embedding_model)
    return HashEmbedder()


async def safe_embed(embedder: Embedder, text: str) -> list[float] | None:
    """Embed, but never let an embedding failure lose the row it belongs to."""
    try:
        return await embedder.embed(text)
    except Exception as exc:  # embedding is best-effort
        logger.warning("embedding failed, storing without vector: %s", exc)
        return None
