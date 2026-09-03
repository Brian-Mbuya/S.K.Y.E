# Jarvis

A private personal assistant for one user. The LLM reasons; deterministic
software owns storage, retrieval, scheduling, notifications, and permissions.
See [`CLAUDE.md`](CLAUDE.md) for the working agreement and
[`docs/permissions.md`](docs/permissions.md) for the trust model.

**Status: M0** — FastAPI foundation, Supabase JWT verification, database
migrations, a quiet readiness interface, CI, and Render deployment configuration.
Only `server/` has real code. `android/`, `home-agent/`, and `shared/` are
placeholders for later milestones.

## Monorepo layout

```text
server/        FastAPI backend and web interface (Python 3.12, uv)
android/       Kotlin + Compose app        (M4b)
home-agent/    Dell LAN MCP server         (M8)
shared/        Cross-cutting assets (prompts, schemas)
docs/          Design + operational docs
docker/        Local Postgres + server image
.github/       CI (ruff, mypy, pytest)
render.yaml    Render Blueprint
```

## Prerequisites

- [uv](https://docs.astral.sh/uv/)
- A Supabase project
- Docker (optional for local Postgres)

## Local setup

```bash
cd server
uv sync --dev
```

Copy the environment template and fill in the server-only values:

```bash
cp ../.env.example .env
```

For Supabase, use the shared session pooler on port `5432` and percent-encode
special characters in the database password. The backend expects the
`postgresql+asyncpg://` driver prefix shown in `.env.example`.

## Run

```bash
cd server
uv run uvicorn app.main:app --reload
```

Open `http://127.0.0.1:8000/` for the interface.

- `GET /health` is the public readiness check.
- `GET /me` verifies a Supabase JWT and returns the authenticated user ID.

The recommended Auth path verifies asymmetric Supabase tokens against the
project's JWKS endpoint. `SUPABASE_JWT_SECRET` is only for legacy HS256 projects.

## Database migrations

```bash
cd server
uv run alembic upgrade head
uv run alembic revision -m "describe the change"
```

## Deploy to Render

The root `render.yaml` defines one Docker web service, binds to Render's runtime
port, and uses `/health` for deployment health checks. The container applies
pending migrations before starting the web server, which also works on Render's
free service plan. Create a Blueprint from the repository, then enter these
values when Render prompts for variables marked `sync: false`:

- `SUPABASE_URL`
- `DATABASE_URL`

Real values stay in local `server/.env` and Render's environment settings; they
are never committed to Git.

Only add `SUPABASE_JWT_SECRET` to Render if the project still uses legacy HS256
tokens. Modern asymmetric projects use the public JWKS path and need no shared
JWT secret.

## Quality gates

```bash
cd server
uv run ruff check .
uv run ruff format --check .
uv run mypy app
uv run pytest -q
```

CI runs all four on every push and pull request.
