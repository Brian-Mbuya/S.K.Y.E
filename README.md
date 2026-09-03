# Jarvis

A personal assistant for one user. The LLM reasons; deterministic software owns
storage, retrieval, scheduling, notifications, and permissions. See
[`CLAUDE.md`](CLAUDE.md) for the working agreement and
[`docs/permissions.md`](docs/permissions.md) for the trust model.

**Status: M0** — repository skeleton with an authenticated health check. Only
`server/` has real code. `android/`, `home-agent/`, and `shared/` are placeholders
for later milestones.

## Monorepo layout

```
server/        FastAPI backend (Python 3.12, uv)
android/       Kotlin + Compose app        (M4b)
home-agent/    Dell LAN MCP server         (M8)
shared/        Cross-cutting assets (prompts, schemas)
docs/          Design + operational docs
docker/        Local Postgres + server image
.github/       CI (ruff, mypy, pytest)
```

## Prerequisites

- [uv](https://docs.astral.sh/uv/) (`pipx install uv` or the official installer)
- Docker (for local Postgres) — optional but recommended
- A Supabase project (for real JWTs; not needed to run tests)

## Setup

```bash
cd server
uv sync --dev
```

Create your local env file (never committed):

```bash
cp ../.env.example .env
# then edit server/.env — set SUPABASE_URL and DATABASE_URL
```

### Auth model

The `/me` route verifies Supabase JWTs. The default and recommended path is
**asymmetric verification against your project's JWKS endpoint** (RS256/ES256):
the backend holds only public keys and can never mint tokens. Set `SUPABASE_URL`
and the JWKS URL is derived automatically. A legacy HS256 shared-secret path is
available by setting `SUPABASE_JWT_SECRET`; it is auto-selected from the token's
`alg` header.

## Run

Start local Postgres (optional for M0 — no tables yet, but wires up the stack):

```bash
docker compose -f docker/docker-compose.yml up -d
```

Run the API:

```bash
cd server
uv run uvicorn app.main:app --reload
```

- `GET /health` → `{"status":"ok","version":"..."}` (public)
- `GET /me` → `{"user_id":"..."}` (requires `Authorization: Bearer <jwt>`)

## Database migrations

Alembic is initialised with one empty baseline migration. No tables are created
in M0.

```bash
cd server
uv run alembic upgrade head      # applies the empty baseline
uv run alembic revision -m "..." # create a new migration (later milestones)
```

## Quality gates

```bash
cd server
uv run ruff check .
uv run ruff format --check .
uv run mypy app
uv run pytest -q
```

CI runs all four on every push and pull request.
