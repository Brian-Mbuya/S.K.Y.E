# 0003. Embedding dimension 768, and the hash stub is never production

Date: 2026-09-07
Status: accepted

## Context

Vector columns are `Vector(768)` on Postgres with a JSON variant on SQLite so
tests stay hermetic. The dimension is fixed at index creation — changing it is a
migration and a full re-embed, not a config edit.

Phase 0 found `EMBEDDING_PROVIDER=hash` in the running configuration. That
embedder produces deterministic pseudo-vectors from a SHA-256 hash. It was a
reasonable M3 fixture — embeddings were written but never queried — but it is
now wired into a retrieval path. Pseudo-embeddings retrieve arbitrary neighbours
with full confidence, which is the exact failure mode the spec forbids (N5).

## Decision

1. **Dimension is 768** and stays there for v1. A change is a migration with an
   A/B re-embed, never an in-place edit.
2. Every embedding row records `embedding_model` + `embedding_version` + the raw
   source text, so a re-embed is a batch job rather than a disaster.
3. **The hash stub may never serve retrieval.** `/readyz` reports
   `embeddings.ok = false` whenever the configured provider is the stub, and the
   service reports `degraded`. Retrieval endpoints must refuse it outright once
   Phase 5 lands.
4. The concrete embedding model is chosen in Phase 5, from a measurement:
   benchmark throughput on this host against a real 200-page PDF. If ingestion
   exceeds ~10 minutes, use a hosted embedding API instead of self-hosting.

## Consequences

- Retrieval built before Phase 5 will visibly report itself as not ready, which
  is the point.
- Committing to 768 now constrains the Phase 5 model choice to 768-dim models,
  or forces a re-embed migration. Accepted: a re-embed of one student's corpus
  is hours, not days.

## Evidence

`server/app/memory/embeddings.py`: `HashEmbedder.embed` returns floats derived
from `hashlib.sha256` — stable per input, semantically meaningless.
`server/app/models.py`: `_EMBEDDING = Vector(768).with_variant(JSON(), "sqlite")`.
Phase 5 benchmark numbers will be appended here when they exist.
