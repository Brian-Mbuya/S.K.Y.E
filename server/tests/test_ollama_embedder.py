"""The local embedder keeps the hosted one's contract: batched, and sized.

Vectors go into fixed ``vector(768)`` columns. A wrong-sized vector fails at
the insert — after ``safe_embed`` has already decided the embedding succeeded —
so the check has to happen here, on the way in.
"""

import json

import httpx
import pytest

from app.memory import embeddings
from app.memory.embeddings import EMBEDDING_DIM, OllamaEmbedder, embed_batch


def _serve(monkeypatch: pytest.MonkeyPatch, handler) -> list[httpx.Request]:
    """Route the embedder's HTTP through a fake Ollama and record the requests."""
    seen: list[httpx.Request] = []

    def respond(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        return handler(request)

    real = httpx.AsyncClient

    def client(**kwargs):
        kwargs["transport"] = httpx.MockTransport(respond)
        return real(**kwargs)

    monkeypatch.setattr(embeddings.httpx, "AsyncClient", client)
    return seen


async def test_a_batch_is_one_request_and_keeps_its_order(monkeypatch) -> None:
    def ok(request: httpx.Request) -> httpx.Response:
        texts = json.loads(request.content)["input"]
        # Distinct vectors per text so the order can be checked.
        return httpx.Response(
            200, json={"embeddings": [[float(i)] * EMBEDDING_DIM for i, _ in enumerate(texts)]}
        )

    seen = _serve(monkeypatch, ok)
    embedder = OllamaEmbedder("http://localhost:11434/", "some-embedder")

    vectors = await embedder.embed_many(["first", "second", "third"])

    assert len(seen) == 1
    assert seen[0].url.path == "/api/embed"
    assert [v[0] for v in vectors] == [0.0, 1.0, 2.0]
    assert embedder.model_version == "some-embedder"


async def test_a_wrong_sized_vector_is_refused_not_stored(monkeypatch) -> None:
    def short(_request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"embeddings": [[0.1] * 384]})

    _serve(monkeypatch, short)
    embedder = OllamaEmbedder("http://localhost:11434", "some-embedder")

    with pytest.raises(RuntimeError, match="384 dimensions, expected 768"):
        await embedder.embed("anything")


async def test_an_unset_model_is_refused_rather_than_guessed(monkeypatch) -> None:
    seen = _serve(monkeypatch, lambda _r: httpx.Response(500))
    with pytest.raises(RuntimeError, match="EMBEDDING_MODEL is not set"):
        await OllamaEmbedder("http://localhost:11434", "").embed("anything")
    assert seen == []


async def test_a_failed_batch_falls_back_per_item_and_never_loses_a_row(monkeypatch) -> None:
    """``embed_batch`` is the seam ingestion uses; a batch failure degrades to
    per-item calls, and a per-item failure yields ``None`` for that row only."""
    calls = {"n": 0}

    def flaky(request: httpx.Request) -> httpx.Response:
        calls["n"] += 1
        if calls["n"] == 1:  # the batch
            return httpx.Response(500)
        if calls["n"] == 3:  # the second item
            return httpx.Response(500)
        return httpx.Response(200, json={"embeddings": [[0.5] * EMBEDDING_DIM]})

    _serve(monkeypatch, flaky)
    embedder = OllamaEmbedder("http://localhost:11434", "some-embedder")

    vectors = await embed_batch(embedder, ["a", "b", "c"])

    assert [v is not None for v in vectors] == [True, False, True]
    assert calls["n"] == 4
