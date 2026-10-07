# Jarvis

A private personal assistant for one user, self-hosted. The LLM reasons;
deterministic software owns storage, retrieval, scheduling, notifications, and
permissions. See [`CLAUDE.md`](CLAUDE.md) for the working agreement,
[`docs/architecture.md`](docs/architecture.md) for infrastructure decisions, and
[`docs/permissions.md`](docs/permissions.md) for the trust model.

**Status (2026-09-28): v9, the last deterministic pass before a model.** The phone decides
on its own, with no model on any path a human waits on. It has:
- one context of what is happening;
- WhatsApp read into consequences (what a message changes, how sure Jarvis is, how soon it
  matters);
- one interrupt policy that learns what lands;
- forecasts from his own log, each judged against what happened;
- his week (church, Rotaract, the gym's hours) and his own places, from Maps too;
- errands by place and by window;
- what his choices cost (sleep, classes, gym, revision, the phone);
- a watchdog that never calls an attempt a fix;
- a launcher that is his home screen.

The Dell (FastAPI + Postgres) is the record. It reads the messages the rules cannot place, and
he can turn that off. The plan is [`docs/JARVIS_V5.md`](docs/JARVIS_V5.md) and the loop is
[`docs/INTELLIGENCE_SUBSTRATE.md`](docs/INTELLIGENCE_SUBSTRATE.md). What this pass proved,
and how, is in [`docs/PRE_LLM_UPGRADE.md`](docs/PRE_LLM_UPGRADE.md) and
[`docs/HARDENING_AUDIT.md`](docs/HARDENING_AUDIT.md). It is proved on the JVM and in CI; the
device checklist is [`docs/PHONE_SMOKE_TEST.md`](docs/PHONE_SMOKE_TEST.md).

## Two pipelines

```text
SENSORS → LOCAL STORAGE → JARVIS CONTEXT → PREDICTION → RELEVANCE → ATTENTION POLICY
  → INTERVENTION → SURFACE → USER OUTCOME → LEARNING          deterministic, always on

LLM → REASONING → TOOL SELECTION → PROPOSAL / ACTION → DETERMINISTIC EXECUTOR
                                                              optional, replaceable
```

The first is the whole of Jarvis today. The second is a seam with no model in it yet
(`android/.../reasoning/`). A model reads the context only through the privacy boundary
(`Boundary.view`), answers only in the closed decision contract, and reaches the world only
through the executor. The executor holds the tiers, the Rule of Two, confirmation and the
audit. A model is a replaceable reasoning layer: it never decides a permission, and Jarvis
works the same with none. See [`docs/architecture.md`](docs/architecture.md).

## Monorepo layout

```text
server/        FastAPI backend + readiness page (Python 3.12, uv)
android/       Kotlin + Compose app: the launcher, the deterministic brain, the seam
home-agent/    Dell LAN MCP server         (v4, not created yet)
shared/        Cross-cutting assets (prompts, schemas)
docs/          Design + operational docs
docker/        Compose stack: server + Postgres/pgvector + backups
.github/       CI (ruff, mypy, pytest)
```

## Hosting

The primary host is a **Dell OptiPlex**, not a cloud provider. Everything runs in
Docker Compose on the Dell; remote access is via **Tailscale** (no public
ingress — CGNAT is assumed). There is no Render/Supabase involvement.

## Prerequisites

- [uv](https://docs.astral.sh/uv/)
- Docker (Docker Desktop on Windows/macOS, Docker Engine on the Dell)
- Tailscale (for phone ↔ Dell access; not needed for local dev)

## Setup

```bash
cd server
uv sync --dev
cp ../.env.example .env      # then edit server/.env
```

At minimum set **`JARVIS_JWT_SECRET`** (a long random string). Generate one:

```bash
python -c "import secrets; print(secrets.token_urlsafe(48))"
```

## Auth — issuing a device token

Auth is a self-issued HS256 JWT (via PyJWT); there is exactly one user. The
backend holds the secret and both signs and verifies. A device (your phone, or
`curl`) holds only the issued **token**, never the secret.

Mint a token (reads `JARVIS_JWT_SECRET` / `JARVIS_USER_ID` from `server/.env`):

```bash
cd server && uv run python -m scripts.mint_token
```

Send it as `Authorization: Bearer <token>`.

## Where the brain runs

Model strings live in the `models` table, by role, never in code. Two named
profiles are data in `server/scripts/model_profiles.json`; apply one and the
running server uses it on its next call — no restart:

```bash
cd server && uv run python -m scripts.model_profile hosted
```

puts every role on Gemini (needs `GEMINI_API_KEY`; fast, metered), and

```bash
cd server && uv run python -m scripts.model_profile local
```

puts the text roles on Ollama (free, slow on a CPU; OCR stays hosted because a
text model cannot read a photograph). With no argument it prints the table.

## Run

**Full stack (the real deployment):**

```bash
docker compose --env-file server/.env -f docker/docker-compose.yml up -d --build
```

The `server` container applies migrations then serves on `:8000`; `db` is
Postgres/pgvector; `storage` is MinIO (pulled from `quay.io`, not Docker Hub);
`backup` runs the nightly dump. `--env-file` supplies `JARVIS_JWT_SECRET` and
`EMBEDDING_MODEL` for the compose substitution. Neither is guarded in the
compose file itself (a guard there would also block the dev loop below): the
server refuses to boot with an empty `JARVIS_JWT_SECRET`, and the deploy script
refuses to run without either.

### Deploying an update

```bash
./scripts/deploy-dell.sh
```

Pull, rebuild, migrate, record the change. The phone updates itself over the
air and the server does not, so this is the half that has to be remembered —
and forgetting it is how the app ends up months ahead of the backend it talks
to, with Jarvis confidently describing an outdated toolset. Today now names the
mismatch when it sees one, but running this is what fixes it. It stops before
pulling or rebuilding anything if `JARVIS_JWT_SECRET` or `EMBEDDING_MODEL` is
missing from `server/.env` (or the shell environment).

**Host-run server (when the image cannot be built):** the compose stack is
the deployment, but an image build pulls ~120 MB through Docker's network
path, and on a slow link that is hours. Until then the same API runs on the
host as a logon task, on the loopback only, and Tailscale Serve is what the
phone reaches:

```bash
powershell -ExecutionPolicy Bypass -File scripts/install-jarvis-server.ps1
```

```bash
tailscale serve --bg 8000
```

The phone's base URL is then `https://<machine>.<tailnet>.ts.net` — no port,
no firewall rule, tailnet only. Log: `server/logs/server.log`. Remove the task
with `Unregister-ScheduledTask -TaskName "Jarvis server"`; stop serving with
`tailscale serve --https=443 off`.

**Bulk ingest:** a folder of papers goes in the way an upload would, in one go
— original kept, pages read, chunks indexed, questions read from the print —
linked to the unit each filename starts with:

```bash
cd server && uv run python -m scripts.ingest_folder "B:/past papers/cosc 434" --apply
```

Dry run without `--apply`; `--classify` adds the model's document-type guess
(minutes per file on a CPU).

**Dev loop (DB in Docker, app via uv for hot reload):**

```bash
docker compose -f docker/docker-compose.yml up -d db
cd server && uv run uvicorn app.main:app --reload
```

`db` alone needs no `--env-file` and no variables; the hot-reload server reads
`server/.env` itself.

- `GET /` → **the console**: Jarvis's own screen on the host. Readiness and
  where each role runs, today's plan, every past paper and what was read from
  it, durable jobs, capabilities, and a chat pane. One static page served by the
  API process, no build step; it asks once for the same device token the phone
  holds and keeps it in the browser. Open it on the Dell at `http://localhost:8000/`, or
  from the phone over the tailnet at `https://<dell>.<tailnet>.ts.net/`. Compose
  publishes 8000, Postgres and MinIO on 127.0.0.1 only (2026-10-07): nothing is
  reachable from the LAN; the tailnet comes in through `tailscale serve`.
- `GET /healthz` → `{"status":"ok","version":...}` (public liveness)
- `GET /readyz` → per-subsystem readiness: database, model config, model IDs, embeddings (public)
- `GET /me` → `{"user_id":...}` (requires a valid bearer token)
- `POST /academics/timetable/import/preview` → validate an AI-extracted preview
- `POST /academics/timetable/import/confirm` → idempotently save that preview

## Database migrations

```bash
cd server
uv run alembic upgrade head          # apply all schema migrations
uv run alembic revision -m "describe the change"
```

Requires `DATABASE_URL` and `JARVIS_JWT_SECRET` in `server/.env` (the Alembic env
loads app settings).

## Backups & restore drill

The `backup` service writes a nightly `pg_dump -Fc` to `docker/backups/`
(git-ignored), keeping **7 daily + 4 weekly**. To trigger one immediately:

```bash
docker compose -f docker/docker-compose.yml exec backup sh /usr/local/bin/backup.sh
```

**Test a restore** into a throwaway scratch DB (never the live one):

```bash
docker compose -f docker/docker-compose.yml run --rm \
  --entrypoint sh backup /usr/local/bin/restore.sh /backups/daily/<file>.dump
```

Do this at least once so the restore path is proven, not assumed. Copy
`docker/backups/` off the Dell periodically — a backup that only lives on the
machine it protects is not a backup.

## Quality gates

```bash
cd server
uv run ruff check .
uv run ruff format --check .
uv run mypy app
uv run pytest -q
```

CI runs all four on every push and pull request.

The phone:

```bash
cd android
./gradlew testDebugUnitTest          # JVM + Robolectric (the migration, the screens' logic)
./gradlew assembleDebugAndroidTest   # the device checks compile (CI runs this too)
./gradlew connectedDebugAndroidTest  # the device checks, on the phone over USB (debug app only)
```
