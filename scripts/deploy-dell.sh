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

# The compose file has no `${VAR:?}` guards on these: Compose validates every
# service's substitutions before it looks at which services were asked for, so
# a guard on `server` also broke `up -d db` for local development. This is
# where the Dell is refused a deploy without them instead — before anything is
# pulled or rebuilt. Same precedence as Compose: the shell first, then the file.
for var in JARVIS_JWT_SECRET EMBEDDING_MODEL; do
    if [[ -z "${!var:-}" ]] && ! grep -Eq "^${var}=[^[:space:]]" server/.env; then
        echo "!!  ${var} is not set in server/.env (or the environment)." >&2
        exit 1
    fi
done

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
# The image has no repository inside it, so the version has to be handed in
# from here or the server reports a config default for ever.
export JARVIS_DEPLOY_VERSION="$(git describe --tags --always --dirty 2>/dev/null || git rev-parse --short HEAD)"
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
    "${COMPOSE[@]}" logs --tail 40 server >&2 || true
    exit 1
fi

# Migrations run inside the container so they use the same image and the same
# database URL the app will use — not whatever happens to be on the host.
echo "==> Applying migrations"
# --no-sync: the image's environment is complete; a plain `uv run` would first
# download the dev group it was built without.
"${COMPOSE[@]}" exec -T server uv run --no-sync alembic upgrade head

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

# Phase 7B built `deployments` so Jarvis can answer "what are you running, and
# what would you roll back to". Nothing was writing rows, so /self/state
# reported the config default 0.1.0 and no deployment at all — Jarvis could not
# say what he was, which is the same complaint that started this.
#
# Recorded from the host, which is the only place that knows the SHA: the image
# deliberately carries no repository.
echo "==> Recording the deployment"
DEPLOY_SHA="$(git rev-parse HEAD)"
DEPLOY_VERSION="$(git describe --tags --always --dirty 2>/dev/null || git rev-parse --short HEAD)"
# The column holds 32 characters; "android-latest-339-g20e1de6-dirty" is 33 and the record failed (2026-10-09).
DEPLOY_VERSION="${DEPLOY_VERSION:0:32}"
PREVIOUS_SHA="$(git rev-parse HEAD~1 2>/dev/null || true)"
TOKEN="$(cd server && uv run python -c 'from app.auth.jwt import mint_token; from app.config import get_settings; print(mint_token(get_settings()))' 2>/dev/null || true)"
if [[ -n "$TOKEN" ]]; then
    curl -fsS -X POST http://localhost:8000/self/deployments \
        -H "Authorization: Bearer $TOKEN" \
        -H "Content-Type: application/json" \
        -d "{\"git_sha\":\"$DEPLOY_SHA\",\"app_version\":\"$DEPLOY_VERSION\",\"health\":\"healthy\",\"rollback_target\":\"$PREVIOUS_SHA\"}" \
        >/dev/null || echo "..  could not record the deployment; the deploy is still good." >&2
else
    echo "..  could not mint a token to record the deployment; the deploy is still good." >&2
fi

echo
echo "==> Deployed $(git rev-parse --short HEAD)"
echo "    Check the phone: Settings shows the server version, and Study/Today"
echo "    will stop reporting a stale server once this build is serving."
