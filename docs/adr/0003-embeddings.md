# 0003. Embedding dimension 768, and the hash stub is never production

Date: 2026-09-07
Status: accepted (updated 2026-09-08 with the Phase 5 decision)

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

---

## Update, 2026-09-08 — the model is chosen

Point 4 above said to choose from a measurement rather than in advance. The
measurement that decided it was not throughput on a 200-page PDF but the
absence of a GPU: this host is an i3-8100 with integrated graphics, so a
self-hosted embedding model runs on CPU, and embedding a real past paper that
way is slower than the round trip to a hosted model — while also competing for
the same cores as OCR rasterisation during ingestion.

**Decision: hosted embeddings via the existing provider**, set by
`EMBEDDING_MODEL` with **no default in code** (the model-literal guard rejected
the default, correctly — a model id in application code is exactly what the
role-based config exists to prevent).

- Output dimensionality is requested explicitly so it matches the fixed
  `vector(768)` columns. A silent dimension change would corrupt the index.
- Every chunk records the model and version, so switching models is a batch
  re-embed with an A/B, never an in-place rewrite mixing two vector spaces.
  `POST /documents/reindex?force=true` is that batch job.
- The hash stub is now actively refused by retrieval rather than merely
  reported: `search()` raises, and `/readyz` still shows it as not ready.

The 200-page benchmark remains worth running if ingestion ever feels slow; it
is no longer the thing blocking a decision. Observed on the real corpus:
11 documents, 53 chunks, indexed in a single request without timing out.
