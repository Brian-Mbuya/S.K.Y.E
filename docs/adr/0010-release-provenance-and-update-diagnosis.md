# ADR 0010 — Release provenance, update diagnosis, and a durable-lane self-test

Status: accepted (2026-09-09)

## Context

Three separate mechanisms all reported success while the thing they described
had not happened.

1. **"Green in CI" was mistaken for "delivered."** The execution-lane work
   (ADR 0009, migration `0027_command_jobs`) sat on a feature branch. `main`
   never had it, so the OTA workflow — which only runs on `main` — never built
   an APK containing it, the update directory never advanced past version code
   `100022`, and the phone correctly reported "up to date". Every individual
   component was working; nothing connected them, and nothing said so.

2. **The app threw away the server's diagnosis.** `/app/update/check` has
   distinguished `current` / `update_available` / `server_behind` since it was
   written. The Android DTO parsed neither `status` nor anything else beyond
   `available`, and rendered every non-update as "Jarvis is up to date." A dead
   release pipeline and a healthy one produced the same sentence.

3. **The backend could not say what it was.** `APP_VERSION` was a literal in
   `docker-compose.yml`, so `/healthz` and `/self/state` reported `0.1.0` for
   every build ever deployed, and the `deployments` table Phase 7B added had
   never received a row.

There was also no way to *test* the durable lane from the phone. No production
tool is reliably slow, so "work outlives its request" was backed by unit tests
and nothing the owner could watch happen on the device.

## Decision

**Provenance travels with the artifact.** The OTA workflow stamps `channel`,
`git_sha` and `run_number` into `version.json`. `channel` is `main` only when
the build came from `refs/heads/main`; any other ref is labelled with its own
name. The server passes these through, and the app refuses to install anything
whose channel is present and not `main` — *even when its version code is
higher*. Provenance beats arithmetic, because a feature-branch artifact and a
release are otherwise byte-identical in shape.

A **blank** channel is unknown provenance, not wrong provenance. Every release
published before this ADR omits the field, and reading missing evidence as
evidence of a problem would have made every phone refuse every existing build
the day it shipped.

**The update check ends in a named outcome, never a mood.**
`UpdateDiagnosis` is plain Kotlin — no Android types — and returns one of
`UPDATE_AVAILABLE`, `CURRENT`, `SERVER_BEHIND`, `WRONG_CHANNEL`,
`CHECK_FAILED`, `STALE_CACHE`, `NEVER_CHECKED`. Only `CURRENT` means "nothing to
do". The governing rule: **an answer that could not be obtained, or that is too
old to trust, is never rendered as good news.** A cached answer older than 24
hours becomes `STALE_CACHE`, so a cache can no longer hide a newer build
indefinitely — which is the precise shape of the original failure.

The decision lives outside Android because the decision is what was wrong. It
should not need a device to prove, and it is now gated by
`testDebugUnitTest` in CI — previously the Android job only compiled the app,
which proved nothing about whether it could tell a stalled pipeline from a
healthy one.

**Settings shows what was compared, not just the verdict:** installed version
and code, available version and code, channel, backend version, last successful
check, and which expected tools the server does not serve. A wrong answer should
be arguable from the screen without reading a log.

**The version the server reports is handed in at deploy time.**
`JARVIS_DEPLOY_VERSION` comes from `git describe` in `scripts/deploy-dell.sh`;
the image deliberately carries no repository. The same script writes a
`deployments` row with a rollback target.

**The durable lane gets a self-test, not a fake capability.**
`run_execution_selftest` declares 600s of expected work, which forces the
orchestrator to escalate it to a durable job before it runs, then sleeps in
stages and returns a fixed marker. It is:

* **hidden and refused.** `diagnostics_enabled` is false by default; the tool is
  filtered out of the spec list the model sees *and* refuses if called anyway.
  A capability that is only hidden is not disabled.
* **owner-scoped by construction.** It is a registered tool reached through the
  same authenticated chat endpoint as everything else. There is no unauthenticated
  sleep endpoint.
* **registered `retry_safe=False`,** despite having nothing to repeat. Retry-safe
  tools skip the side-effect ledger entirely, so opting out is what makes the
  self-test exercise `job_side_effects` — the record that makes "already done"
  survive a crash. A self-test that skipped the ledger would prove nothing about
  it.

**Durable progress commits.** `record_progress` only flushed, and a flush is
invisible to the request answering `GET /jobs` on another connection until the
job ends — so a two-minute job looked queued for two minutes and then finished.
`ToolContext.report_progress` is supplied by the worker only, and commits.

## Consequences

* An artifact built from a branch can never be installed as a release, and the
  refusal names the branch.
* "Up to date" now means one thing. Six other conditions have their own names.
* The phone can prove the durable lane end to end without a production tool
  being slow, and without any side effect to clean up.
* `diagnostics_enabled` must be switched on deliberately, per host. It is a
  development aid; leaving it on in a state anyone else could reach would
  expose a way to occupy the job worker with sleeping.

## Rejected

* **Trusting the version code alone.** It is monotonic per workflow, not per
  ref, so a dispatch run on a branch produces a plausible, higher code.
* **An unauthenticated `/debug/sleep` endpoint.** Simpler to hit with curl, and
  a permanent unauthenticated way to occupy the worker.
* **Making the self-test `retry_safe=True`.** Honest about the tool (it has no
  effects) and useless as a test (it would skip the mechanism under test).
