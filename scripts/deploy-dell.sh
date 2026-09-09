#!/usr/bin/env bash
#
# Bring the Dell up to what is on main.
#
# The phone updates itself over the air; the server never did. That asymmetry
# is how Jarvis ended up describing a Phase 5 toolset from a Phase 7 codebase:
# the app raced ahead of the backend it was talking to, and nothing said so.
# This is the missing half — one command, so "did I deploy?" stops being a
# question anyone has to remember to ask.
#
# Safe to re-run. Every step is idempotent, and it stops at the first failure
# rather than reporting success over a half-finished deploy.
#
#   ./scripts/deploy-dell.sh
#
set -euo pipefail

cd "$(dirname "$0")/.."
COMPOSE=(docker compose --env-file server/.env -f docker/docker-compose.yml)

echo "==> Current: $(git rev-parse --short HEAD) on $(git rev-parse --abbrev-ref HEAD)"

# A dirty tree means someone edited on the Dell. Stopping is right: a rebuild
# would either discard that work or bake it into a release nobody reviewed.
if [[ -n "$(git status --porcelain)" ]]; then
    echo "!!  Uncommitted changes on the Dell. Commit or stash them first." >&2
    git status --short >&2
    exit 1
fi

echo "==> Pulling main"
git fetch origin main
git checkout main
git pull --ff-only origin main
echo "==> Now at: $(git rev-parse --short HEAD)"

echo "==> Rebuilding and restarting"
"${COMPOSE[@]}" up -d --build

echo "==> Waiting for the API to answer"
for _ in $(seq 1 30); do
    if curl -fsS http://localhost:8000/healthz >/dev/null 2>&1; then
        break
    fi
    sleep 2
done
if ! curl -fsS http://localhost:8000/healthz >/dev/null 2>&1; then
    echo "!!  The API did not come up. Logs:" >&2
    "${COMPOSE[@]}" logs --tail 40 api >&2 || true
    exit 1
fi

# Migrations run inside the container so they use the same image and the same
# database URL the app will use — not whatever happens to be on the host.
echo "==> Applying migrations"
"${COMPOSE[@]}" exec -T server uv run alembic upgrade head

# Phase 7B: Jarvis knows what changed about himself only because this ran.
# This runs on the host because the server image deliberately has no Git repository.
# Skipping it does not break anything, so it must not stop the deploy.
echo "==> Recording what changed"
(
    cd server
    uv run python -m scripts.ingest_system_changes
) || {
    echo "..  system-change ingestion failed; the deploy is still good." >&2
}

echo
echo "==> Deployed $(git rev-parse --short HEAD)"
echo "    Check the phone: Settings shows the server version, and Study/Today"
echo "    will stop reporting a stale server once this build is serving."
