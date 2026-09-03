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

## Stack
Python 3.12, FastAPI, Pydantic v2, SQLAlchemy 2.0 (async), Alembic, Postgres
(Supabase) + pgvector, LiteLLM, FastMCP, APScheduler, pytest. Packaging/venv
via **uv**.
Android: Kotlin, Jetpack Compose, Room, WorkManager, Retrofit.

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
- **Supabase JWT: asymmetric verification via JWKS** (RS256/ES256), not the
  legacy HS256 shared secret. Backend holds only public keys and cannot mint
  tokens. HS256 remains available as a config-driven fallback, auto-selected
  from the token's `alg` header. See `server/app/auth/jwt.py`.
- **Layout:** server code lives in the `server/app/` package.

## Milestone status
- [x] **M0** — skeleton, auth (JWT), CI. `server/` only.
- [ ] M1 — brain via LiteLLM + /chat + throwaway web client.
- [ ] M2 — tool registry + policy engine (the architectural core).
- [ ] M3 — structured memory + notes/tasks + fact extraction.
- [ ] M4 — reminders end to end + Android (the payoff).
- [ ] M5 university · M6 gym · M7 hybrid retrieval · M8 home agent + local fallback.
