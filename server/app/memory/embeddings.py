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


class GeminiEmbedder:
    """Hosted embeddings through the same provider the rest of Jarvis uses.

    ADR 0003 said to choose from a measurement rather than in advance. The
    measurement (see docs/adr/0003-embeddings.md) is that this host has no GPU
    and rasterising plus embedding a real past paper on its CPU is slower than
    the round trip to a hosted model — so the hosted one wins on this machine.

    Output dimensionality is requested explicitly so it matches the fixed
    ``vector(768)`` columns; a silent dimension change would corrupt the index.
    """

    dim = EMBEDDING_DIM

    def __init__(self, model: str, api_key: str | None) -> None:
        self._model = model
        self._api_key = api_key
        self.model_version = model

    async def embed(self, text: str) -> list[float]:
        return (await self.embed_many([text]))[0]

    async def embed_many(self, texts: list[str]) -> list[list[float]]:
        """Batch, because ingesting a document embeds every chunk it produced."""
        if not texts:
            return []
        if not self._api_key:
            raise RuntimeError("no API key configured for embeddings")
        if not self._model:
            raise RuntimeError("EMBEDDING_MODEL is not set; refusing to guess a model id")

        url = (
            "https://generativelanguage.googleapis.com/v1beta/"
            f"models/{self._model}:batchEmbedContents"
        )
        payload = {
            "requests": [
                {
                    "model": f"models/{self._model}",
                    "content": {"parts": [{"text": text[:8000]}]},
                    "outputDimensionality": self.dim,
                }
                for text in texts
            ]
        }
        async with httpx.AsyncClient(timeout=60.0) as client:
            response = await client.post(url, params={"key": self._api_key}, json=payload)
            response.raise_for_status()
            data = response.json()
        vectors = [[float(x) for x in item["values"]] for item in data["embeddings"]]
        for vector in vectors:
            if len(vector) != self.dim:
                raise RuntimeError(
                    f"embedding model returned {len(vector)} dimensions, expected {self.dim}"
                )
        return vectors


class OllamaEmbedder:
    """Real embeddings via a local Ollama server. Opt-in.

    Same contract as the hosted embedder: batched, and the dimension is checked
    on the way in. A vector of the wrong size would otherwise only fail at the
    insert, past the point where ``safe_embed`` can keep the row.
    """

    dim = EMBEDDING_DIM

    def __init__(self, base_url: str, model: str) -> None:
        self._url = base_url.rstrip("/")
        self._model = model
        self.model_version = model

    async def embed(self, text: str) -> list[float]:
        return (await self.embed_many([text]))[0]

    async def embed_many(self, texts: list[str]) -> list[list[float]]:
        """One request per batch: a document's chunks go through together."""
        if not texts:
            return []
        if not self._model:
            raise RuntimeError("EMBEDDING_MODEL is not set; refusing to guess a model id")

        async with httpx.AsyncClient(timeout=120.0) as client:
            response = await client.post(
                f"{self._url}/api/embed",
                json={"model": self._model, "input": [text[:8000] for text in texts]},
            )
            response.raise_for_status()
            data = response.json()
        vectors = [[float(x) for x in item] for item in data["embeddings"]]
        for vector in vectors:
            if len(vector) != self.dim:
                raise RuntimeError(
                    f"embedding model returned {len(vector)} dimensions, expected {self.dim}"
                )
        return vectors


def get_embedder(settings: Settings) -> Embedder:
    if settings.embedding_provider == "gemini":
        return GeminiEmbedder(settings.embedding_model, settings.gemini_api_key)
    if settings.embedding_provider == "ollama":
        return OllamaEmbedder(settings.ollama_base_url, settings.embedding_model)
    return HashEmbedder()


def is_stub(embedder: Embedder) -> bool:
    """Whether this embedder produces meaningless vectors.

    Retrieval served on hash embeddings returns arbitrary neighbours with full
    confidence, which is precisely the failure the citation rule exists to
    prevent. Callers refuse rather than serve it.
    """
    return isinstance(embedder, HashEmbedder)


async def embed_batch(embedder: Embedder, texts: list[str]) -> list[list[float] | None]:
    """Embed many texts, using a batch call where the embedder offers one."""
    batched = getattr(embedder, "embed_many", None)
    if batched is not None:
        try:
            return list(await batched(texts))
        except Exception as exc:
            logger.warning("batch embedding failed, falling back per item: %s", exc)
    return [await safe_embed(embedder, text) for text in texts]


async def safe_embed(embedder: Embedder, text: str) -> list[float] | None:
    """Embed, but never let an embedding failure lose the row it belongs to."""
    try:
        return await embedder.embed(text)
    except Exception as exc:  # embedding is best-effort
        logger.warning("embedding failed, storing without vector: %s", exc)
        return None
