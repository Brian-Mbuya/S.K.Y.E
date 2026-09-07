# 0002. Local PostgreSQL + pgvector, not managed Supabase

Date: 2026-09-07
Status: accepted

## Context

`ROADMAP.md` §3.4 lists Supabase vs local Postgres as "a real fork, decide it in
Phase 1". The Phase 0 audit found it already decided and already implemented:
local `pgvector/pgvector:pg16` in Docker Compose, a self-issued single-user
HS256 JWT via PyJWT, and no Supabase SDK anywhere in the tree.

The deployment story is one desktop, Docker Compose, Tailscale, one user, no
public ingress (CGNAT assumed). Managed Supabase buys Auth, Storage and backups;
it costs an external dependency, an internet requirement for local development,
and money past the free tier.

## Decision

**Local PostgreSQL 16 + pgvector in Compose** for development and v1.

- Auth: backend-issued single-user JWT (HS256, PyJWT). Every table keeps
  `user_id` and the FastAPI dependency shape (`get_current_user_id`) stays
  swappable.
- Object storage: to be decided in Phase 4 alongside the ingestion rewrite, when
  there is something to store. Not decided here, and not stubbed in advance.
- Backups are ours: nightly `pg_dump -Fc`, 7 daily + 4 weekly, with a restore
  actually performed into a scratch environment before release (Phase 9 gate).

Migrate to a managed provider only if reachability from outside the tailnet
becomes a requirement. It is not one.

## Consequences

- Offline development works. No account, no egress, no bill.
- Backup correctness is our problem, which is why the restore is a release gate
  rather than a checkbox.
- PyJWT rather than python-jose: jose is effectively unmaintained (last release
  2021) with algorithm-confusion CVEs.

## Evidence

Phase 0 audit: zero Supabase code paths; 12 Alembic migrations and 23 tables
already live on local Postgres; `docker_jarvis_pgdata` volume intact; the
nightly `pg_dump` service already running in `docker/docker-compose.yml`.
One user, one tailnet, no external reachability requirement.
