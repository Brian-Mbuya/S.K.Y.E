# Phase 0 — Audit

**Date:** 2026-09-07
**Repo:** `C:\Users\Brian\code\jarvis` (`origin` = github.com/Brian-Mbuya/jarvis, branch `main`, 50 commits)
**Scope:** what exists before Jarvis School work starts. No application code was written.

---

## Host facts

| Fact | Value |
|---|---|
| MagicDNS hostname (desktop) | **`desktop-qprbui9.tail126952.ts.net`** — already the Android default base URL, over `https://` |
| Tailnet | `tail126952.ts.net`; desktop `100.99.84.63` online, `tecno-spark-10-pro` and `brian-hp-elitebook-820-g3` offline at audit time |
| Docker | `docker-db-1` (pgvector/pg16), `docker-server-1`, `docker-backup-1` — **all Exited ~27 h ago**. Volume `docker_jarvis_pgdata` intact |
| Test suite | `uv run pytest -q` → **165 passed** in 20 s |
| CI | `.github/workflows/ci.yml`: ruff check + ruff format + mypy + pytest. **No Android job.** Also `android-ota.yml`, `evals.yml` |
| Tracked code | 178 files; server 9,890 Python LOC (105 files), Android 22 Kotlin files |
| Migrations | 12 Alembic revisions, single head, 23 tables |
| API surface | 35 routes |

## Secrets

`git log -S` across all history for `AIza`, `sk-`, `BEGIN RSA`, `BEGIN PRIVATE`: **zero hits**. The only `JWT_SECRET=` hit is an empty `SUPABASE_JWT_SECRET=` placeholder in `.env.example` at commit `9997e51`; the only `service_account` hit is the `google.oauth2` import in the FCM sender.

**Nothing needs rotating.** `.gitignore` correctly excludes `.env*`, `.signing/`, `*.jks`, `google-services.json`.

Live secrets on disk (untracked, expected): `server/.env` holds `GEMINI_API_KEY`, `JARVIS_JWT_SECRET`, `FCM_CREDENTIALS_JSON`. `.signing/release-key.jks` is the app's signing identity and exists **only on this machine** — it is not backed up anywhere. Losing it means the phone can never take another update of the same app.

## Model strings

No 2.5-series model is pinned anywhere; roadmap §3.3 is not a live problem here. Strings live in a `models` DB table keyed by role (`default` / `cheap` / `extraction` / `multimodal_ocr`), seeded in migration `0005`, with `tests/test_no_model_literals.py` failing the build if a literal appears in `app/`. Current seed: `gemini/gemini-3.8-flash` and `gemini/gemini-3.1-flash-lite`. Calls go through `BrainProvider` → Instructor → LiteLLM.

Gaps: no startup verification that the IDs resolve against the live models endpoint; `server/.env` still carries dead `JARVIS_DEFAULT_MODEL` / `JARVIS_LOCAL_FALLBACK` vars that config no longer reads.

## Supabase / Render

Already dropped. No SDK, no config, no client — only prose in `CLAUDE.md`, `README.md`, `docs/architecture.md` recording the decision, plus a test asserting the string "Supabase" is absent from the web interface. Auth is a self-issued single-user HS256 JWT (PyJWT). **Roadmap §3.4 is therefore already decided in favour of local Postgres + pgvector; it only needs writing up as ADR 0002.**

---

## Verdict table

| Component | Location | Evidence | Verdict | Reason |
|---|---|---|---|---|
| Tailscale setup | host | `desktop-qprbui9.tail126952.ts.net` resolving, phone on tailnet, HTTPS base URL already in app | **KEEP** | Working, stable, exactly what the roadmap specifies |
| Docker Compose stack | `docker/docker-compose.yml` | db + server + nightly `pg_dump` backup, health checks, `restart: unless-stopped`, secrets via env | **KEEP** | Meets the Phase 1 spec already. Add a `worker` and object storage |
| Root `Dockerfile` | `/Dockerfile` | Render-era duplicate of `docker/Dockerfile` | **DELETE** | Render is not used; two images that drift is a trap |
| Auth (single-user JWT) | `server/app/auth/jwt.py` | PyJWT HS256, `get_current_user_id` dependency, `user_id` on every table | **KEEP** | Satisfies N1 and the Phase 1 auth requirement |
| Brain / model config | `server/app/brain/`, migration `0005` | Role-keyed DB table, literal-ban test, Instructor-validated output | **KEEP** | Stricter than the roadmap asks for. Add live model-ID verification at startup |
| Academic core | `server/app/academics/` | `courses`, `timetable_events`, `assessments`, `topics`; per-event IANA tz; next-class/overview endpoints; 3 test files | **KEEP** | This is Phase 2, already built and tested |
| Tool registry + policy engine | `server/app/tools/`, `app/permissions/policy.py` | READ/WRITE/SENSITIVE/RESTRICTED tiers, audit rows, approve/reject endpoints | **KEEP** | Directly implements N3's confirmation requirement |
| Reminder scheduling (server) | `server/app/scheduling/` | APScheduler interval scan, no LLM in the fire path, missed-fire reconcile | **KEEP** | Correct server half |
| Notification delivery | `server/app/notifications/fcm.py` + Android | FCM HTTP v1 push only. Manifest has **no** `POST_NOTIFICATIONS`, no channels, no `AlarmManager`, no `BOOT_COMPLETED` receiver, no WorkManager sync | **REWRITE** | **Violates N9.** With the Dell off — which it is right now — the phone fires nothing. The entire Phase 3 QA matrix fails today |
| Document ingestion | `server/app/ingest/` | Upload → sha256 dedupe → PyMuPDF native text → Gemini multimodal OCR fallback → per-page rows with `ocr_engine`/`ocr_confidence`, background task | **REWRITE** | Good bones, three hard gaps: original bytes are **never persisted** (only extracted text), 40 MB files stream through FastAPI in memory instead of a signed URL, no Tesseract tier, no resumable `ingestion_job` |
| Retrieval / RAG | `server/app/retrieval/service.py` | Hybrid RRF over `notes` + `memories`, cosine computed in Python | **REWRITE** | **`document_pages` is not in the corpus and has no embedding column.** There is no chunk table and no citation payload — N5 is unimplemented |
| Embeddings | `server/app/memory/embeddings.py` | `EMBEDDING_PROVIDER=hash` in `server/.env` and as the Compose default | **REWRITE** | Production is running deterministic **fake** embeddings. The Ollama path is opt-in and unused. Dim 768 is hardcoded in `models.py` with no ADR |
| Question extraction + attempts | `server/app/questions/`, `app/study/` | Strict-schema extraction, `verified_by_user` gate, F1 eval, attempts, Elo topic ratings | **KEEP** | Most of Phase 6, with the integrity gate the roadmap wants |
| FSRS reviews | `server/app/study/fsrs.py`, `review_states` | `fsrs>=4` pinned, tests present | **KEEP** | Phase 8 substantially done. Needs an immutable `review_log` and golden tests against upstream |
| Study planner | `server/app/study/blocker.py` | Greedy time-blocker over due FSRS reviews only | **REWRITE** | Not a planner. No priority scoring, no free-window computation from the timetable, no constraint tests — Phase 7 is unbuilt |
| Android app | `android/` | 22 Kotlin files: Chat, Today, Study, Tasks, Settings; Room used only for an outbox; runtime-configurable base URL | **REWRITE** | No notification infrastructure at all; `usesCleartextTraffic="true"`; offline reads not cached; no Android CI job |
| Android location tracking | manifest `ACCESS_FINE_LOCATION`, `app/phone_context.py` | "always-on real-time location" (commit `a654d02`) | **DELETE** | Roadmap §8 out of scope, and the largest privacy surface in the app |
| Self-hosted OTA updater | `android/updates/`, `app/app_updates.py`, `scripts/*.ps1`, `android-ota.yml`, `REQUEST_INSTALL_PACKAGES` | GitHub → Dell → phone APK sideload pipeline | **UNKNOWN** | Genuinely useful for a one-user app with no Play listing, but it is four moving parts plus an install-packages permission. Decide deliberately rather than inheriting it |
| Web chat interface | `server/app/static/` | 4 files, throwaway M1 client | **DELETE** | The phone is the client |
| `home-agent/` | `home-agent/README.md` | README only, no code | **DELETE** | Placeholder for v4 Windows control — §8 out of scope |
| `android.6a9ea81f/` | repo root, untracked | Empty `.artifacts` scaffold | **DELETE** | Stray tooling residue |
| Docs | `CLAUDE.md`, `README.md`, `docs/architecture.md`, `docs/permissions.md` | 156 + 134 + 118 + 26 lines, accurate to the code | **KEEP** | Reshape into the roadmap's ADR format rather than discarding |

**Totals:** KEEP 9 · REWRITE 7 · DELETE 6 · UNKNOWN 1

---

## Exit gate

- [x] `docs/AUDIT.md` written, with a verdict per component
- [x] MagicDNS hostname recorded: `desktop-qprbui9.tail126952.ts.net`
- [x] Secrets to rotate: **none** — git history is clean
- [x] Committed

## Decisions taken

1. **Repo strategy — evolve this repo.** No greenfield `jarvis-school`. The backend's KEEP set (academic core, auth, policy engine, model config, FSRS, tool registry) would cost 2–3 weeks to rebuild for no behavioural gain, and a rewrite would not touch the four things that are actually broken.
2. **OTA updater — deferred to Phase 1.** Left working and untouched until the Android rewrite starts.

## Still open for Phase 1

3. **Object storage** — a MinIO service in Compose, or a bind-mounted volume with the backend signing local URLs?
4. **`.signing/release-key.jks` backup** — it exists on exactly one machine today.
5. **`docs/JARVIS_SCHOOL_SPEC.md` does not exist.** The §1 kickoff contract requires reading it in full before any work; only `JARVIS_PLAN_V2.md` / `JARVIS_PLAN_V3.md` exist, in `~/Downloads`, and neither is the school brief.
