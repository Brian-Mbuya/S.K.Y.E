# 0004. Verify model IDs at readiness, not at startup

Date: 2026-09-07
Status: accepted

## Context

`ROADMAP.md` §3.3 and the spec §9 both require that configured model IDs be
checked against the provider's live model list, "and fails loudly with the list
of valid IDs". Model IDs rot fast — the 3.x line moved four times in as many
months and the entire 2.5 line is scheduled for shutdown around 16 Oct 2026.

The roadmap places this check at startup. That is wrong for this deployment.
The host is a single desktop on a home connection with `restart: unless-stopped`.
A startup gate turns a transient DNS failure, an expired key, or a provider
outage into a restart loop — and takes down the deterministic half of Jarvis
(timetable, deadlines, reminders) which needs no model at all.

## Decision

Verify model IDs in **`GET /readyz`**, not in the app lifespan.

- `/healthz` is liveness: dependency-free.
- `/readyz` checks database, model config, model IDs, and the embedding
  provider, and reports each independently.
- Only a database failure returns 503. Everything else returns 200 with
  `status: "degraded"` and a per-check detail naming what is broken.
- A failed model-ID check names the role, the dead ID, and up to twelve live IDs
  from the same family — enough to fix it without leaving the logs.
- The provider's model list is cached for 15 minutes with a 5-second timeout, so
  polling readiness cannot generate provider load or hang a health probe.

## Consequences

- The roadmap's "fails loudly" is satisfied by a readiness probe rather than a
  crash. Louder in practice: a crash-looping container's message scrolls away.
- Something must actually read `/readyz`. Compose health checks and the Phase 3
  app both will.
- The check is not enforced before the first LLM call of a cold start. Accepted —
  that call fails with a clear provider error anyway.

## Evidence

Phase 0: `docker-server-1` had been `Exited (137)` for 27 hours with the stack
down. Any startup gate would have been one more reason for it not to come back.
Implementation: `server/app/brain/model_check.py`, tests in
`server/tests/test_readiness.py`.
