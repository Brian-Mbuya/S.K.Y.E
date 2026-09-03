# Jarvis — Working Agreement

## What this is
A personal assistant for one user (Brian). The LLM is the reasoning layer only.
Deterministic software owns storage, retrieval, scheduling, notifications, and
permissions. If a feature can be done without the LLM, it must be.

## Non-negotiables
1. Never put an LLM in the reminder firing path.
2. Never let the LLM see or influence permission decisions. Policy is enforced
   in Python before dispatch.
3. Structured queries use SQL tools. Semantic search is only for fuzzy free text.
4. Secrets come from environment variables. Never hardcode, never commit.
5. Every tool declares a risk tier. Every dispatch writes an audit row.
6. Backend writes that originate from the client must be idempotent on event_id.
7. The Dell is the only host — treat it as unreliable (power/network cuts).
   Anything time-critical (reminders) must have an on-device fallback; never
   assume the server is up.

## Stack
Python 3.12, FastAPI, Pydantic v2, SQLAlchemy 2.0 (async), Alembic, **local
Postgres + pgvector**, LiteLLM, FastMCP, APScheduler, pytest. Auth: self-issued
HS256 JWT via **PyJWT** (single user). Packaging/venv via **uv**.
Android: Kotlin, Jetpack Compose, Room, WorkManager, Retrofit.

## Hosting
Primary host is a **Dell OptiPlex**, not a cloud provider. Everything runs in
**Docker Compose** on the Dell (FastAPI, background worker, Postgres/pgvector,
later Ollama) — `docker-compose.yml` is the real deployment, not just a dev
convenience. Remote access is **Tailscale** (Dell + phone on one tailnet);
assume CGNAT, so no port-forwarding, DDNS, or public ingress. In development the
Android app targets the Dell's LAN IP via a **runtime-configurable** base URL
(app setting, not a build constant). Render and Supabase are **not used**.
See `docs/architecture.md`.

## Permission tiers
READ (auto) | WRITE (auto + audit) | SENSITIVE (requires confirmation)
| RESTRICTED (blocked unless unlocked in config)
Rule of Two: if a turn ingested untrusted content, cap that turn at READ.

## How to work with me
- Small, reviewable steps. One milestone per session.
- Propose the file layout and wait for my OK before writing lots of code.
- Write tests for policy enforcement and anything touching money, deletion, or
  external communication.
- Do not create abstractions for milestones we haven't reached.
- Do not add dependencies without saying why in one line.
- When done, stop and summarise what to review. Do not continue to the next
  milestone.

## Anti-goals
No microservices. No Kubernetes. No graph database. No LangChain. No reranker
until an eval justifies it. No local LLM until M8.

## Decisions log
Deviations/refinements from JARVIS_PLAN_V2.md, recorded so future sessions don't
re-litigate them:
- **Packaging: uv** (not pip/requirements.txt) — lockfile, fast, now standard.
- **Auth: self-issued single-user JWT** (HS256 via PyJWT), signed with
  `JARVIS_JWT_SECRET`, one `JARVIS_USER_ID` from config, long expiry. Supabase
  Auth is dropped. The FastAPI dependency shape (`get_current_user_id`) stays
  identical so the mechanism remains swappable; every table keeps `user_id`.
  (Supersedes the earlier M0 Supabase-JWKS decision — that code is scheduled for
  rework.) PyJWT is used rather than python-jose, which is effectively
  unmaintained (last release 2021, algorithm-confusion CVEs) and already a dep.
- **Hosting: Dell + Docker Compose + Tailscale.** Local Postgres. Render and
  Supabase dropped. See `docs/architecture.md`.
- **Backups: nightly `pg_dump -Fc`** to a local dir, 7 daily + 4 weekly retained,
  one-command restore (tested against a throwaway DB, documented in README).
- **Layout:** server code lives in the `server/app/` package. Brain lives at
  `app/brain/` (not `server/brain/`) so it's mypy-checked; the system prompt is
  at `app/prompts/system.md` so it ships in the Docker image (`shared/` isn't
  copied into the container). Tools/permissions likewise under `app/tools/`,
  `app/permissions/`.
- **Tool registry: thin Pydantic** (not FastMCP). `@jarvis_tool` derives the
  JSON schema + arg validator from type hints via Pydantic; the executor sits
  between the LLM and every tool to enforce policy + audit. FastMCP is deferred
  to M8, where an MCP *server* is the actual deliverable; the decorated
  functions port there with a thin adapter.
- **Evals: promptfoo, opt-in.** `server/evals/` + a `workflow_dispatch`-only CI
  job (needs `GEMINI_API_KEY` secret; costs money). Kept off the push gate so CI
  stays green and free.
- **Embeddings (M3):** pgvector `Vector(768)` on Postgres, JSON variant on
  SQLite (so tests stay hermetic); `tsv`/HNSW are Postgres-only, in the migration
  not the ORM (queried in M7). Default embedder is a deterministic hash stub;
  real Ollama `embeddinggemma` is opt-in (`EMBEDDING_PROVIDER=ollama`). Embedding
  is best-effort (`safe_embed`) — a failure never loses the row.
- **Extraction (M3):** runs in a FastAPI `BackgroundTask` after each turn (one
  extra flash-lite call), gated by `JARVIS_MEMORY_EXTRACTION` (default on). No
  Celery/queue. Retrieval of memories into chat context is deferred to M7.
- **Scheduling (M4a):** the `reminders` table is the source of truth; one
  APScheduler `AsyncIOScheduler` interval job scans due rows (not one persisted
  job per reminder). Reconcile-on-boot fires recent / skips stale. Idempotency
  by the `reminder_fires` unique constraint. RRULE math is done in the user's tz
  (DST-correct). **No LLM in the firing path.** FCM HTTP v1 sender no-ops when
  unconfigured, so reminders fire without Firebase (just no push).

## Milestone status
- [x] **M0** — skeleton, self-JWT auth, CI. `server/` only.
- [x] **M1** — brain (LiteLLM) + `POST /chat` + throwaway web client (`GET /chat`).
- [x] **M2** — tool registry + policy engine + 3 tools + executor + audit + tool loop.
- [x] **M3** — structured memory (pgvector), DB-backed history, fact extraction, 7 tools.
- [~] **M4a + M4c** — reminders (APScheduler + FCM) + SENSITIVE confirmation loop (server-side). Only **M4b (Android app)** remains.
- [ ] M5 university · M6 gym · M7 hybrid retrieval · M8 home agent + local fallback.
