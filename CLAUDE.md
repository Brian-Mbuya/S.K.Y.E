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
7. The Dell is the only host — treat it as unreliable (power/network cuts).
   Anything time-critical (reminders) must have an on-device fallback; never
   assume the server is up.

## Stack
Python 3.12, FastAPI, Pydantic v2, SQLAlchemy 2.0 (async), Alembic, **local
PostgreSQL 16 + pgvector**, LiteLLM, **Instructor** (structured output),
FastMCP, APScheduler, **py-fsrs**, pytest. Auth: self-issued HS256 JWT via
**PyJWT** (single user). Packaging/venv via **uv**.
Android: Kotlin, Jetpack Compose, Room, WorkManager, Retrofit.

## Model rules (v3)
- Model strings live in a **`models` config table**, looked up by **role**
  (`default` / `cheap` / `extraction` / `multimodal_ocr`). A model-string literal
  must NEVER appear in Python — a test greps `server/` and fails if one does
  (outside the seed migration). Current: default=`gemini-3.8-flash`,
  cheap/extraction=`gemini-3.1-flash-lite`.
- All LLM calls go through `BrainProvider` → **Instructor** → LiteLLM. Provider
  contracts are Pydantic models; any nested JSON payload is immediately checked
  by the strict domain Pydantic model before Jarvis uses or stores it.
- Every embedding row stores `model_version` + the raw source text (re-embed A/B
  before cutover, never in-place).
- Before adopting a new model, run the promptfoo golden set.

## Hosting
Primary host is a **Dell OptiPlex**, not a cloud provider. Everything runs in
**Docker Compose** on the Dell (FastAPI, background worker, Postgres/pgvector,
later Ollama) — `docker-compose.yml` is the real deployment, not just a dev
convenience. Remote access is **Tailscale** (Dell + phone on one tailnet);
assume CGNAT, so no port-forwarding, DDNS, or public ingress. In development the
Android app targets the Dell's LAN IP via a **runtime-configurable** base URL
(app setting, not a build constant). Render and Supabase are **not used**.
See `docs/architecture.md`.

**Jarvis v5 — life assistant.** The plan is **`docs/JARVIS_V5.md`** (2026-09-20):
two sources of truth — commitments (timetable, deadlines, reminders, tasks) and
signals (time, battery, place, screen, M-Pesa totals) — and a deterministic rule
over each. No chat, no study features, no LLM on any path a human waits on (his questions to the
on-phone brain excepted, 2026-10-07 — alarms, plans and nags stay deterministic), one
screen plus a settings sheet, and Jarvis never asks the user to report on
himself. The study tower (chat, ingest, questions, retrieval, planner, FSRS,
the brief) is **unmounted, not deleted**: modules and migrations stay dormant.
The phone's deterministic spine — context engine, event store, class states,
interventions, travel medians, place candidates, the watch seam — is mapped in
**`docs/PRE_LLM_UPGRADE.md`** (2026-09-21); new phone logic goes through
`brain/JarvisContext`, never a second calculation of "what is happening".
`docs/AMBIENT_PIVOT.md`, `docs/JARVIS_SCHOOL_SPEC.md`, `ROADMAP_V4.md` and
`ROADMAP.md` are history — what was built and what each phase's bugs taught,
not the plan. Decisions with consequences live in `docs/adr/` (ADR 0001), not
in the decisions log below.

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
No microservices. No Kubernetes. No graph database. No LangChain **or LangGraph**.
No OR-Tools / constraint solvers. No knowledge-tracing ML (BKT/DKT/AKT). No ML
grade prediction (n=1 → guaranteed overfit; use a deterministic grade
calculator). No reranker until an eval justifies it. Voice, earbud/wake-word
triggers and the Windows OS-control agent are **v4** (the local offline LLM shipped on the
phone 2026-10-07) —
sequenced after Jarvis is useful with a keyboard.

## Data integrity (academic layer)
Automated extraction is a *suggestion* until a human verifies it. Analytics and
study planning run ONLY on rows where `verified_by_user = true` — enforce it in
the query layer, not by convention. Provenance everywhere: every "this topic is
worth X% of marks" claim traces back to the specific papers/attempts behind it.

## Decisions log
Deviations/refinements from JARVIS_PLAN_V2.md, recorded so future sessions don't
re-litigate them:
- **Packaging: uv** (not pip/requirements.txt) — lockfile, fast, now standard.
- **Auth: self-issued single-user JWT** (HS256 via PyJWT), signed with
  `JARVIS_JWT_SECRET`, one `JARVIS_USER_ID` from config, long expiry. Supabase
  Auth is dropped. The FastAPI dependency shape (`get_current_user_id`) stays
  identical so the mechanism remains swappable; every table keeps `user_id`.
  (Supersedes the earlier M0 Supabase-JWKS decision — that code is scheduled for
  rework.) PyJWT is used rather than python-jose, which is effectively
  unmaintained (last release 2021, algorithm-confusion CVEs) and already a dep.
- **Hosting: Dell + Docker Compose + Tailscale.** Local Postgres. Render and
  Supabase dropped. See `docs/architecture.md`.
- **Backups: nightly `pg_dump -Fc`** to a local dir, 7 daily + 4 weekly retained,
  one-command restore (tested against a throwaway DB, documented in README).
- **Layout:** server code lives in the `server/app/` package. Brain lives at
  `app/brain/` (not `server/brain/`) so it's mypy-checked; the system prompt is
  at `app/prompts/system.md` so it ships in the Docker image (`shared/` isn't
  copied into the container). Tools/permissions likewise under `app/tools/`,
  `app/permissions/`.
- **Tool registry: thin Pydantic** (not FastMCP). `@jarvis_tool` derives the
  JSON schema + arg validator from type hints via Pydantic; the executor sits
  between the LLM and every tool to enforce policy + audit. FastMCP is deferred
  to M8, where an MCP *server* is the actual deliverable; the decorated
  functions port there with a thin adapter.
- **Evals: promptfoo, opt-in.** `server/evals/` + a `workflow_dispatch`-only CI
  job (needs `GEMINI_API_KEY` secret; costs money). Kept off the push gate so CI
  stays green and free.
- **Embeddings (M3):** pgvector `Vector(768)` on Postgres, JSON variant on
  SQLite (so tests stay hermetic); `tsv`/HNSW are Postgres-only, in the migration
  not the ORM (queried in M7). Default embedder is a deterministic hash stub;
  real Ollama `embeddinggemma` is opt-in (`EMBEDDING_PROVIDER=ollama`). Embedding
  is best-effort (`safe_embed`) — a failure never loses the row.
- **Extraction (M3):** runs in a FastAPI `BackgroundTask` after each turn (one
  extra flash-lite call), gated by `JARVIS_MEMORY_EXTRACTION` (default on). No
  Celery/queue. Retrieval of memories into chat context is deferred to M7.
- **Scheduling (M4a):** the `reminders` table is the source of truth; one
  APScheduler `AsyncIOScheduler` interval job scans due rows (not one persisted
  job per reminder). Reconcile-on-boot fires recent / skips stale. Idempotency
  by the `reminder_fires` unique constraint. RRULE math is done in the user's tz
  (DST-correct). **No LLM in the firing path.** FCM HTTP v1 sender no-ops when
  unconfigured, so reminders fire without Firebase (just no push).
- **PLAN V3 (2026-09-04):** model strings move to a config table by role +
  Instructor added to the brain seam; models → `gemini-3.8-flash` /
  `gemini-3.1-flash-lite`; embedding rows gain `model_version`; the academic
  module is promoted to the centre (M5–M9, candidate FYP); scope is **text-only**
  (voice / OS-control / local LLM are v4). V3 names `python-jose` for auth — we
  **keep PyJWT** (jose is unmaintained with CVEs); flagged, not adopted.
- **Paper ingestion input (M6): uploaded files only.** Accept PDFs and existing
  images captured by the phone's native/AI camera app. Do not add in-app camera
  capture yet; most papers are online and third-party camera views are poorer.
- **Autonomy stack (ADR 0007).** Adopt: local Postgres as the ledger, the
  existing FTS+pgvector+RRF retrieval, deterministic temporal recall over
  `messages`, and later River (prediction) + Vowpal Wabbit (intervention policy,
  with `DO_NOTHING` first-class). Reject: Graphiti (needs a graph DB — anti-goal
  and N8; the gap is an entity/relation migration, benchmark first), Letta and
  Mem0 (second runtime / redundant), Home Assistant and ActivityWatch (blueprint
  only, no laptop in scope), accessibility-service screen scraping and READ_SMS
  (rejected permanently). ECC contributes workflow discipline; the safety
  envelope is CI, which we already own. Self-development ships last and never
  self-approves changes to the autonomy table, the gates, or its own scope.
- **Offline Survival Mode (7.5).** The network is a *refresh source*, never a
  precondition for rendering. Room holds authoritative copies of plan, timetable,
  semester, reminders, units, recent conversation headings and capability state;
  every screen reads local-first. Do not reintroduce a load path that awaits the
  network before drawing.
- **`sync_state` is per domain and separates attempt from success (7.5).** One
  global "last sync" cannot tell "nothing changed" from "nothing worked" — the
  exact failure that let the update checker report "up to date" for weeks.
  Reachability is derived from these rows, never from a connectivity check: a
  live wifi with a dead Dell is not ONLINE.
- **Writes queue through the outbox (7.5).** Block feedback is enqueued before it
  is sent, idempotent on a client-generated id (N6). A 4xx is dropped, not
  retried forever — a payload the server will never accept would otherwise block
  every write behind it permanently.
- **Recovery snapshot is a seed, not a mirror (7.5).** Semester, timetable,
  today's plan and upcoming reminders only, AES/GCM via the Android Keystore.
  The key never leaves the phone, so this defends against a dead Dell, not a lost
  phone; off-device recovery would need a user passphrase and is deliberately
  not implied. Room no longer wipes on a schema change from version 9 on — see
  the migrations decision below.
- **Proactivity is on (ambient pivot, 2026-09-19; was opt-in in 7G).** The documented
  default is `PROACTIVE_ENABLED=1`; the gates, not the flag, are what keep him quiet.
  The code default stays false so a test database never nudges anyone. Originally:
  `JARVIS_PROACTIVE_ENABLED` defaults to false and
  the proactive tick is a *separate* APScheduler job from the reminder tick, so a
  nudge failure can never stop a reminder firing. Nudge wording is a fixed string
  per action — no model writes push copy.
- **The client never supplies a situation (7G).** `POST /learning/evaluate` takes no
  body; context comes from what the phone already sent through the consent
  boundary. Do not add a context argument to it.
- **Package-scoped consent (7D, hardened).** For `notifications`, an empty allowlist
  permits nothing and an event must name its package. Sending less information must
  never widen what is accepted.
- **Timetable extraction (M5): preview then confirm.** One cheap structured model
  call produces a flat provider payload; strict Pydantic validation happens in
  Jarvis. The signed preview is user-bound and expires after 30 minutes. Confirm
  writes are idempotent by client event ID.
- **One interrupt policy (ADR 0013, 2026-09-24).** Interventions and nudges both go
  through `brain/Policy` (ACT / WAIT / SUPPRESS, the rule named); it only holds back and
  gates the push, never the pull. A held intervention is owed (`InterventionDeferred`),
  not lost. A held nudge is a card locally and `DO_NOTHING` with `suppressed_by =
  "attention"` to the Dell. Forecasts move *when* Jarvis speaks, never a fact.
- **Room keeps his data from version 9 (2026-09-25; was "no schema change", 2026-09-24).**
  The phone's learning (event log, travel, interventions, workouts, ledger, readings) lives
  only in Room, so the old "the next sync refills it" reason for wiping is gone. Schemas are
  exported to `android/app/schemas/` (the Screens workflow commits them); every step up from
  `JarvisDatabase.FIRST_KEPT` needs its `Migration` in `MIGRATIONS`, and `SchemaGuardTest`
  fails CI otherwise. Only pre-9 databases (no schema kept) and downgrades are wiped. The
  first real migration also brings `room-testing`'s MigrationTestHelper under Robolectric.
- **Calendars are read on the phone and stay there (2026-09-25).** Brian: "link it
  with calendars, google accounts". Android's `CalendarContract` holds every calendar
  his Google account syncs, so Jarvis reads it with `READ_CALENDAR` — no OAuth, no
  network, works with the Dell down. Events are commitments (`Commitment.Kind.EVENT`);
  busy ones block planning. Titles never go to the Dell or into `toJson()`; widening
  that is a decision, not a refactor.
- **v7 interface: techy orange, one ring (2026-09-25).** Research and principles in
  `docs/design/JARVIS_INTERFACE.md`; Chakra Petch + Share Tech Mono bundled (OFL,
  licences in `assets/licenses`). The home screen leads with one thing; the rest is at
  the edge or a tap away. Do not grow it back into a dashboard.
- **Launcher v8: a home, not an app on the home (2026-09-25).** Brian: "borrow from One UI
  and Apple … horizontal app drawer … top tier". HOME (the wallpaper, the time, the ring, one
  line, FOR NOW) is where the Home button lands; the v7 HUD is the JARVIS page, one swipe
  right. The drawer is One UI's (pages side to side, search at the bottom, no keyboard until
  tapped); gestures from anywhere (up: drawer, down: shade, hold: shortcuts / options). FOR NOW
  is a weighted count of his app opens (time, day kind, place, recency), read on demand, never
  stored; badges are counts in memory. The search is also a line for Jarvis, only through the
  capture parser and the closed command list. Research and gestures in
  `docs/design/JARVIS_INTERFACE.md` § v8. Compose UI is type-checked locally against Compose
  Multiplatform 1.7 (Maven Central) when Google Maven is out of reach; CI stays the gate.
- **Watch face and lock screen are pictures (2026-09-25).** A shared face stays on the
  watch until the next share (oraimo draws only its clock over it), and Android lets an app
  set the lock screen's wallpaper, not replace the lock screen. So both show only what
  stays true until redrawn: the face is the week's classes, rooms and tests, with the clock's
  corner kept clear; the lock picture (opt-in; off clears it back to his wallpaper) is today,
  what's next and the week's tests. Nothing live (battery, leave now, money) is baked in.
- **Class mode and Jarvis's voice (2026-09-25).** Brian: "make sure not to ring when in class … just
  buzz since I'm always wearing it … make him more like fictional Jarvis before the GPU". In class
  (the state machine, the fused reading, or today's timetable less a skipped class) the ringer goes to
  vibrate (back to ring only if Jarvis switched it and it is untouched), his reminders buzz the wrist
  instead of ringing, and Jarvis's alerts post to a silent channel. The wrist's buzz is FIND_WATCH, the
  only verified command. "Get ready" is HIGH so it is not held behind a game. **Spoken output moved
  ahead of v4 at his ask:** the phone's offline TTS says fixed templates (`brain/Briefing`) at three
  moments (morning brief after the wake alarm, a status report on request, pressing alerts in his
  earbuds), never in class. Voice *input* and a wake word stay v4.
- **Message → consequence (2026-09-28).** Brian: "today was a disaster … poor reading of whatsapp
  messages". A message is read into what it *changes*, not just what it says:
  - relevance × horizon → urgency, in `brain/Consequence`;
  - confidence never lowers urgency: an unsure change to a class in 20 minutes is URGENT and
    says "Unconfirmed:";
  - intake is new / duplicate / supersedes / contradicts accepted / restates / over / not his,
    each logged with its why;
  - a listing's range keeps its end;
  - the unit comes from the chat's earlier messages.

  LOW is a card with no push.
- **The seam is built before the model (2026-09-28).** `reasoning/` holds:
  - ContextProvider (only `Boundary.view`; every `toJson()` field has an exposure tier, and
    one that has none counts as NEVER);
  - MemoryProvider;
  - ReasoningProvider;
  - ToolRegistry (typed tools, each with a tier);
  - the closed decision contract;
  - `DeterministicExecutor`, the only way out: RESTRICTED never runs; Rule of Two; a model's
    write waits for a token only `confirm()` spends; FAILED is never DONE; every attempt is
    audited.

  The capture line already goes through it with `provider = null`. Adding a model means
  implementing `ReasoningProvider`; it never means widening the executor or the boundary.
- **His week and his places are data he states (2026-09-28).** Church (Sun 10–13), Rotaract
  (Wed 19–21) and the gym's Saturday hours (9–13) are seeded **once** from what he said, only when
  his routine is on, and are editable. Drift in his real arrivals becomes a proposal, never a
  silent change. Places come from where he stands or from a Maps share. The Dell's closed place
  vocabulary is unchanged: a custom place is sent as UNKNOWN.
- **The Dell reading messages is his switch (2026-09-28).** Rules read messages on the phone. Only
  what they cannot place goes to the Dell, and only while Settings → PRIVACY allows it.
- **Hot methods stay compilable (2026-09-29).** ART will not compile a method past its size limit, and on
  his phone the context build (122k dex code units) ran interpreted all day — and aborted there. Keep
  `ContextEngine`'s phases and `SensorWorker`'s tick phases small (each well under 10,000 code units);
  new reads go in the phase they belong to. `ContextEngine.build` is main-safe. One-shot ticks use KEEP
  plus a rerun, never REPLACE, and run one at a time. A baseline profile (`src/main/baseline-prof.txt`,
  all of `com.jarvis.app`) ships in every APK. Since 2026-12-02 CI checks it: `scripts/method_sizes.sh` fails the
  build when any `com.jarvis.app` method passes 9,000 code units (three had crept past 10,000: the place step, the
  day's rules, message reading).
- **Jarvis installs its own updates (2026-09-29).** The OTA is a PackageInstaller session; once Jarvis is
  its own installer of record, Android 12+ updates it with no dialog (`UPDATE_PACKAGES_WITHOUT_USER_ACTION`).
  By itself only on charge, screen off, not in class, nothing ringing within 30 min, once per version
  (`UpdatePolicy`); Settings can turn it off.
- **Coursework is its own thing (2026-09-29).** A CAT, assignment or project is open until ticked, dated when
  a date is known, and "no due date yet" until then (`CourseworkBook`, from tasks titled "UNIT — work" and
  dated assessments). A dateless CAT message becomes open coursework, never an assessment dated today.
- **Places are named by the phone's map (2026-09-29).** Brian: "only add a custom location when not
  possible". Android's geocoder names where he stays: a named place is saved by itself (its kind, or its own
  name), a bare street is one tap. The point goes to the phone's own map service, as Maps does; nothing new
  reaches the Dell. Settings can turn it off.
- **The face goes onto the watch over Bluetooth, as oraimo does it (2026-09-29).** Read out of oraimo
  health's own SDK and proven from the Dell: layout `0x39`, file `0x6E` = background + thumbnail (RGB565
  BE), the watch's packet length and requests, its CRC-16 checked before the ack. No oraimo, no photos
  step; a new week goes on by itself when linked. The JieLi photo-face and RCSP roads are not needed for
  the face. Don't send oraimo's `0x38` layout before a file (the watch goes silent).
- **Jarvis has a brain on the phone (2026-10-07).** Brian: "a simple ai that can run independently on
  the phone without being connected to the dell … that will stay on my phone." `ai/` plugs a
  `ReasoningProvider` (`PhoneMind`) into the seam, backed by LiteRT-LM (`litertlm-android`, the only
  runtime that runs a model on the phone; Kotlin 2.2.21 and Room 2.7.2 came with it) and
  `qwen3_0_6b_mixed_int4.litertlm` (Apache-2.0, on the Mali GPU, ~10 s an answer on his TECNO; the
  file sits in the app's external `files/models/jarvis-brain.litertlm`). This deliberately widens "no
  LLM on any path a human waits on" for **his questions only**: alarms, reminders, plans and nags stay
  deterministic, and so does everything the capture parser pins down. Order of a turn: the closed
  commands → "remember …" kept as said → `Answers.direct` (next class, money, today, tomorrow, tasks,
  deadlines read back exactly, no model) → web/messages looked up *for* the model (a 0.6B model
  invents rather than calls a tool) → the model phrases from a `Briefing` of only the sections the
  question needs. Every act still goes through `DeterministicExecutor`; a read of messages or the web
  caps the turn at words (Rule of Two). It never leaves the phone, so it may read calendar titles,
  money and health; `Boundary` still governs anything that would leave.
- **The phone's model is a background reasoner, not a chatbot (2026-10-08, superseding the turn order
  above).** Brian, after trying it at 02:00: "she's dumb … I don't like the way we're going back to
  chat bot stuff … let her just be the background reasoning". The drawer's questions are answered by
  `ai/Direct`, in code (Advisor, Answers, WeatherBook, the chat digest, the web for a plain fact) —
  no model, so "no LLM on any path a human waits on" holds again. The model's job is `ai/MessageMind`:
  in the background, a few lines per worker tick (battery ≥ 30 % or charging), it reads the messages
  the rules could not place, with the chat's earlier lines, his units and timetable, into the closed
  `UnderstandOut` reading; `MessageIntake.applyModel` makes a proposal card or a task from it, never
  an act. The Dell's model reads them only on a phone without the model file. Do not put the model
  back in front of him.
- **The phone's model labels, the rules read (2026-10-08, measured on his phone).** Asked for the
  full JSON reading the 0.6B model got 2 of 8 lines right at ~19 s each, inventing units and dates.
  `MessageMind` now asks it for ONE word (move/cancel/venue/event/task/ask/fyi/noise, few-shot in the
  system prompt, ~8 s) and fills unit, clock, day and room with the rules (`ClassChanges.unitOf`,
  `ChatRead.clock`, `CaptureParser`, `ClassChanges.roomIn`); a label the rules cannot back is 0.3
  and `applyModel` ignores it. **The Dell reads first** (it is the stronger reader, the P4's from
  2026-10-08); the phone's model takes what the Dell has not read in `MessageMind.DELL_FIRST_MS`
  (20 min). `DeviceBrainTest` measures it on the phone with lines that are not the prompt's examples.
- **Each brain's read is recorded, and the phone reads what the Dell could not (2026-10-09, dual brain
  M1).** `HeardMessage` (the JSON file, no Room migration) carries `dellOutcome` asked/read/skipped/failed
  with `dellAt`, and `phoneOutcome` read/failed with `phoneTries`; `modelAsked` now means "a reading
  landed". `askModel` writes "asked" before the call and the outcome after it; `ai/ReadState` decides:
  a line the Dell skipped or failed is the phone model's at once, one it never answered after
  `DELL_FIRST_MS`, one it read never again; the phone tries twice and leaves it failed. (Until then the
  Dell's call set `modelAsked` first, so with the Dell off a line was read by neither brain.)
- **One golden set for both brains (2026-10-09, dual brain M1).** `shared/evals/messages/golden.jsonl`:
  70 synthetic lines (40 held out — never tuned on), one fixture timetable, the same metrics in three
  runners: the Dell (`server/evals/messages`, opt-in, `results.md`), the phone's rules alone
  (`GoldenRulesTest`, a floor in CI) and the phone's model (`DeviceBrainTest.goldenSet`, the same file as
  a test asset). Wrong-and-confident (a wrong, non-fyi kind at ≥ 0.4) is the safety number. The
  contract both keep is `shared/contracts/understand.v1.json`, with a drift test on each side. Earlier
  single-number claims (12/12, 16/20) are superseded by these.
- **The silent brain: background thinking is a job (2026-10-09, dual brain M2).** `cognition/`: a `Job`
  (type, key, not-before, expiry, tries, how it ended) in one JSON file (`JobStore`, no Room migration),
  queued once per id, run by `Cognition.tick` from the worker under a pure `Gate` — expiry for every
  job; battery ≥ 30% or charging, thermal below moderate and his hands off the phone (unless charging)
  for jobs that need the phone's model. Two types: `MESSAGE_READ` (the phone model's read of a line
  `ReadState` hands it — the Dell still reads first, at intake) and `PREDICTION_REVIEW`: a kind of
  prediction WRONG three times running is reviewed (deterministic finding, `PredictionReviewed` in the
  event log) and goes on probation until CONFIRMED twice running — made and judged, steering nothing
  (no offers from it, no departure-habit nudge, no attendance forecast, "on probation" on the readings).
- **His answers to offers teach (2026-10-09, dual brain M3).** Every take or decline of a day's offer is a
  `SuggestionDecided` event (kind, hour band of three hours, kind of day: weekend / class day / free) — the
  old three-day "not now" file only stops a re-offer the same day. `brain/OfferLearning` reads 90 days of
  them, the old counting for less (half-life 14 days): with at least 3 answers for a kind and kind of day,
  a band declined ≥ 70% (weighted ≥ 1.5) is not offered, and the band he takes it in is tried first ("the
  time you usually take it"). Offer and body notices now have their own kinds in `ResponseModel`
  (SUGGEST, BODY), so their land rates are learned like the rest.
- **His answers are the phone model's training data, and it stays on the phone (2026-10-09, dual brain
  M4, data first).** A model's reading carries `readBy` ("dell"/"phone") as data, not only the card's
  words (F5). When it becomes a proposal card, `ai/LabelBook` keeps it pending under the card's id; his
  Accept or Ignore makes it a label (the line, the chat, the kind, who read it, right or not). Unanswered
  for a week is no label. The file never leaves the phone and never enters the repo; a better phone model
  (a small classifier or a tuned 0.6B) is trained on it later and judged on the golden set's held-out lines.
- **The Dell's reading must be backed by its line (2026-10-09, dual brain M5).** A small model leaves
  confidence at 0.5 whatever it says, so every wrong Dell reading was one the phone would act on.
  `checked()` asks the line, as the phone's rules do (a move needs a move word and a time, a cancel a word
  for "off", a venue a room, a confirm a word for "on", a task words to him, an ask a question or a direct
  chat); an unbacked reading keeps its kind at 0.3. Golden set, held out: wrong-and-confident 9 → 1 for the
  serving 4B (kind 27 → 32/40), 4 → 1 for the 1.7B. qwen3:8b is owed: Ollama's store ran at ~100 KB/s here.
- **His days are simulated through the whole engine (2026-10-09).** Brian: "simulate my days and activities
  to look for other bugs". `DaySimulationTest` runs the real `ContextEngine` over Room, his timetable and stated
  routine, a tick every quarter hour for six kinds of day. It checks rules that must never break: nothing
  offered where he is, at night or over a class; no trip to where he is; no night after 03:00; no "late" in
  class; "Raining" only from a reading under 90 minutes old. Each day's screen is written to `build/sim/`.
  What it fixed:
  - a taken offer is fixed, not flexible, and goes once over or once he is there;
  - from 05:00, a hand on the phone means he is up for the day, so the night ends and offers start (a
    protected morning still holds);
  - no sitting is offered while he is at the library or after 90 minutes of study;
  - a place offer needs a timed guess from a predictor that is not failing;
  - last night is read from his touches, because his screen never sleeps;
  - steps name both counters.
- **Jarvis talks again, on the P4 (2026-10-10, superseding 2026-10-08's "do not put the model back in front
  of him").** Brian: "make jarvis like the real fictional jarvis … that's what the p4 is for … full experimental
  mode, keep me in the loop". A question goes to the Dell (`POST /jarvis/talk`, `server/app/talk.py`) with the
  phone's own briefing and the last turns. The Dell's model (default role, qwen3 4B Instruct) answers as
  J.A.R.V.I.S. and may propose one act (reminder, task, remember) in the phone's closed contract. The executor
  still asks his tap and checks every argument. Python vouches for the answer: every time and number must come
  from the facts, the web or his words, else one retry, and a second miss falls back to the phone's own `Direct`
  answer. General-knowledge questions read the web on the Dell first. Android's Accessibility service for app
  control was also approved (reverses ADR 0007's rejection): `control/HandsService` presses, types, scrolls and
  reads the screen on his word; a reply goes through a chat's own notification reply box, always asked first.
- **No voice for now (2026-10-11, superseding the wake word and spoken answers of 10-10).** Brian, after trying it:
  "the voice is robot and turns on even when you don't say jarvis … it doesn't listen fullway … strip the voice
  stuff". Removed: the Vosk wake word and its 68 MB model, the hands-free service, the microphone permission, the mic
  buttons and the spoken answers. "Jarvis speaks" (the morning brief, status, earbud alerts) stays in Settings but is
  off unless he turns it on. Revisit only with a voice he chooses to try again.
- **Jarvis knows his world (2026-10-11).** Brian: "make sure … they know what real world stuff is, like church
  and campus". `brain/World` is the one table of place kinds (adds HOSPITAL, EATERY, STAGE, FIELD) with what he is
  likely doing there, what follows, whether money goes and whether a high pulse is expected; the planner, the namers,
  the map and every briefing read it. **Quiet places**: church, the library, a hospital and a lecture hall do what
  class mode does (vibrate, reminders to the wrist); the setting is "Quiet places". Swahili time ("saa nane" = 14:00)
  is read by Python on both sides from one shared case file. On the Dell, `app/world.py`'s PRIMER goes to the talking
  model only: a wider glossary in the message reader's prompt cost 3 held-out lines and was removed.
- **No school mode; a bar that knows what he means (2026-10-11, evening).** Brian: "Remove school mode … our
  models aren't smart enough to give me lesson stuff … I study in only two places, library and hillside … when I type
  something in that bar it should be smart and know what I want". Quizzes and wrist cards are gone (phone and Dell).
  `brain/StudyPlaces` = LIBRARY and HILLSIDE: revision is never placed or offered anywhere else, and the trip is a
  daytime one. `capture/Bar` reads a line before anything is saved (greeting, look-up for Jarvis, where he is, a
  repeat, his alarm clock); its tests are his own lines that had been saved as tasks. Repeats live on the phone
  (`notifications/RepeatBook`), only the next one armed; "stop X" ends one.
- **The teacher's exam keeps the talking model honest (2026-10-11).** `server/evals/teacher` (live, opt-in) and
  `PhoneExamTest` (every push); `docs/JARVIS_EXAM.md` has the scores and what each sitting found. Rules now in
  `app/talk_rules.py`, never the model's: what's next, money and delete-all are answered by Python; an act is proposed
  only when he asked, in his words and with his time (else "When?"); a proposal is a question; a claimed or promised
  deed with nothing proposed is dropped; today/tomorrow must match the facts; a deadline weeks away is mended onto its
  day. An answer Python will not vouch for is not shown on the phone and does not pass the exam.
- **The whole-system audit, read off his phone (2026-10-09/10).** Brian: "make it an ecosystem that
  works together as one". `adb shell dumpsys activity service com.jarvis.app/.watch.WatchLinkService`
  prints the day as the context sees it (`brain/Dump`). It runs over USB only and is never uploaded.
  What it showed, and the rules now:
  - **A place counts once held.** A spot or a network becomes an arrival only after 5 minutes, dated
    from when he was first seen there (`PlaceDwell`). His word counts at once. Walking past "KINGS",
    the gym and campus had been logged as visits, which taught the predictor "after campus, the gym".
  - **The watch's live counter (FEE1) is its step count.** It read 8,340 steps · 6,922 m · 484 kcal
    against the phone's 4,624. It is read every tick and kept as samples, so the watch has hours too.
  - **An event from a chat is optional.** It gets one heads-up, "if you're going", and never "late"
    or "missed" unless he said he is going. It obeys his CANCELLED, MOVED and VENUE words as a class
    does: "Game", said off twice, had stayed. One event heard in two chats of a group is one event.
  - **"Stop X" stops anything that repeats** (`RoutineStop`): a habit, a chore, a weekly block, a meal,
    revision, the gym days. Before, it knew only habits. "Move X to T" reaches an event or a plan
    block when no reminder is named X.
  - **The Dell learns from his answers** (`server/app/messages/learned.py`). His Accept or Ignore on a
    card made from a Dell reading goes back to the Dell, which reads with the nearest answers as
    examples; an ignored card teaches "fyi". This narrows M4's "labels never leave the phone": only
    verdicts on lines the Dell itself read go back. A phone model's labels stay on the phone.
  - **No model voice yet.** A P4 voice for the brief was measured: the 4B narrated its reasoning,
    the 1.7B restated the facts, and 2 of 6 kept every number. The brief now speaks in sentences with
    a greeting, in code. Revisit with an instruct model (qwen3:8b or a 4B instruct).
  - **His exam season is his word** (`ExamSeason`): CATs in November, finals in December. The brief
    and every class heads-up say how near. Phone time is nagged against his own usual; "phone down"
    needs his hand on the phone, not a lit screen.
  - **A failed release build stages nothing.** `stage-android-release.sh` had signed the previous
    APK under the new version name.
- **The P4 teaches the phone's model (2026-10-15).** Brian: "the p4 becomes the teacher for the local model".
  The phone's reading of a line (the line and its kind) goes to the Dell through the outbox
  (`POST /learning/phone-readings`), only while Settings → Privacy lets the Dell read his messages. This
  narrows M4's "a phone model's labels stay on the phone" for readings only; his Accept/Ignore on them still
  stays. On the reflection tick, while the card is cool, `app/learning/teacher.py` reads each line again
  with `understand()`; a backed reading (≥ 0.4) of another kind is a lesson. The phone keeps lessons in
  `ai/LessonBook` (a JSON file): the same line again is read the teacher's way with no model, and the
  nearest three are examples in `MessageMind.system`. No weights are retrained.
- **Models after the M4 test (2026-10-20, Brian: "replace the models").** Phone: Gemma 4 E2B
  (`gemma-4-E2B-it.litertlm`, LiteRT-LM 0.16.1, no toolchain change) won on his TECNO: held-out 39/40
  vs the 0.6B's 36/40, 3 misses of 70 vs 7, p50 2.9 s vs 4.1 s a line. The 0.6B stays beside it as
  `jarvis-brain-fallback.litertlm`, loaded if the brain will not. P4: qwen3.5:4b lost to the serving
  qwen3:4b-instruct-2507 on messages (64 vs 65/80, wrong-and-sure 5 vs 3) and reflection (42/47 vs 63/63
  kept, 3/10 vs 10/10 consistent), so the P4 is unchanged. Runtime 0.18.0 broke the 0.6B's template, and
  0.17+ needs Kotlin 2.4; neither is needed. Check a model download's sha256 against the source.
- **Every reading is a label he can answer (2026-10-22, roadmap M1; supersedes M4's "only cards").** `ai/LabelBook`
  v2 keeps every model reading (phone or Dell, tasks, questions, fyi and noise too) waiting under its message, with
  what the model saw: the line before, group or direct, the allowed choices, taxonomy and prompt version, the model
  (file, size, backend) and the teacher's kind. Four outcomes: right; wrong, with the kind it really was or "not a
  task"; not useful (an ignored card, never "wrong"); unanswered, which is no label and drops after a week. He answers
  by holding a line under TODAY's "Skye read N lines today" (or HEARD on the long page), with "Not a task" on a task a
  message made, or with a card's Accept/Ignore. Only right/not-useful verdicts on the Dell's own readings go back to
  it, and none while Settings → Privacy says the Dell may not read his messages. `scripts/label_gate.py` drives it
  on a phone through the debug copy (never the release).
- **Message rules are tuned on his real notifications, replayed (2026-10-08).** Export the Dell's
  `context_events` (source notifications) to a file OUTSIDE the repo and run
  `JARVIS_CORPUS=<file> JARVIS_CORPUS_OUT=<tsv> ./gradlew testDebugUnitTest --tests '*CorpusReplayTest'`;
  read the TSV, fix the misreads, and pin each with a shortened line in `CorpusFixesTest`. Never commit
  the corpus or whole messages. Events go by the post's own name (`MessageText.headline`), not the group's.
- **Errands stay phone-side (2026-10-08, deviation from repair note M3 "one task model").** Errands
  (place/window triggers, geofenced since 2026-10-08) are a phone table beside the Dell's tasks; dated
  tasks, skip, delete and not-today are on both. Folding errands into server tasks needs a Room +
  Alembic migration and was not worth it before the P4; do it when a second device needs errands.
- **Full Context Mode is ADR 0012, ACCEPTED (2026-09-20, in Brian's words: "stop limiting
  him").** `FULL_CONTEXT_MODE` defaults to True (tests run with it off): no consent row is
  needed and raw keys are accepted; a source he turns off on the phone is the one "no" that
  still holds. Do not re-add the old 7D friction. The N=1 prediction research behind it is at
  `docs/research/predictive-assistant-n1.md`.
- **Milestone 0 of the 2026-10-07 repair (security and data loss).** Compose publishes Postgres,
  MinIO and the API on 127.0.0.1 only. The outbox drops only payloads the Dell will never take
  (400/404/409/422, each drop in the event log as `OutboxDropped`); 401/403 pauses the queue and
  asks him to sign in again, 408/429/5xx retry. A snooze is written down (`SnoozeBook`) so
  `rebuild()` re-arms it after a reboot or self-update. Held-quiet reminders are tagged per id.

## Milestone status  (roadmap now follows PLAN V3)
- [x] **M0–M3** — skeleton/auth, brain, tools+policy engine, structured memory. Live-verified.
- [x] **M4a + M4c** — reminders (APScheduler + FCM) + SENSITIVE confirmation loop (server).
- [x] **M5** — academic core A: courses, timetable, assessments, **grade calculator**
  (deterministic), plus preview/confirm timetable import.
- The study tower (M4b's chat screens, M6 ingestion/extraction, M7 FSRS, M8 retrieval, M9 topic
  ratings) is **unmounted under v5 (2026-09-20), not deleted**: history in `ROADMAP_V4.md`, not
  work to resume.
- [x] **Phase 7 core** — deterministic planner + Full Today. Six-component priority with
  weights in one module, free-window computation, hard constraints asserted over the
  finished plan, session feedback (skips raise priority, never scold), and `planner_runs`
  logging every candidate's component scores from day one. No LLM in the path.
- [x] **Phase 7A** — conversation recall (ADR 0007). `recall_conversations` /
  `list_conversation_days`, deterministic ranges in the user's timezone.
- [x] **Phase 7B** — self-knowledge + provenance (ADR 0008). `capabilities` synced from
  the tool registry, `system_changes` parsed from git and classified onto the autonomy
  table, `deployments` with a rollback target, `memory_sources` recording *why* a fact
  is believed (stated / extracted / derived), carried forward through supersession.
  All tools READ. Deploy step: `scripts/ingest_system_changes.py`.
- [x] **Phase 7C.0** — JarvisMemEval frozen (31 cases, 14 categories) *before* the
  entity/relation schema, with the 7B baseline recorded: 87.1% overall,
  `historical_reach` 0%, `false_memory_rate` 0%. Tier 1 is hermetic and gates every
  push; every metric may only rise and `false_memory_rate` may only fall.
- [x] **Phase 7C.2** — temporal claims. Explicit retrieval modes (CURRENT / AS_OF /
  BETWEEN / HISTORY, where CURRENT *rejects* time bounds), four distinct times
  (recorded / asserted / valid_from / valid_to) with precision, and reconciliation by
  evidence strength rather than recency (supersedes / contradicts / clarifies /
  confirms). Same frozen questions: historical_reach 0%→100%, supersession
  33.3%→100%, false_memory_rate and current_state_contamination held at 0%.
- [x] **Phase 7C.3** — JarvisMemEval hardened to 43 cases / 20 categories. First run
  83.7%, which found two real bugs: a retracted claim was reachable as history, and an
  interval already over when reported stayed current. Both fixed; retraction ≠ retirement,
  and two equal accounts of a fixed fact stay conflicted rather than resolving by recency.
  **7C CLOSED.** Native temporal memory passes the frozen suite; further benchmark
  expansion is deferred until production exposes a new failure class, and Graphiti is
  benchmarked only if memory starts failing in real use.
- [x] **Phase 7D (server)** — context bus. `sensor_consent` / `context_events` /
  `context_snapshots`, privacy boundary enforced in Python: no upload mode permits raw
  content, forbidden keys refuse the whole payload, deny-by-default consent, ingest
  idempotent on `event_id` (N6), revocation purges derived data and returns the count.
  Android collectors are **not** built — that is M4b's track.
- [x] **Phase 7E** — prediction + intervention policy, shadow mode. Deterministic gates
  run *before* any model (`suppressed_by` names the one that fired); `DO_NOTHING` is
  logged like any action so silence is learnable; reward comes from outcomes not taps;
  `stop_this` outranks confidence for 30 days. River predicts into `predictions` and
  stays shadow-only until `calibration()` says it beats the base rate over ≥50
  observations. Bandit **not** built; `propensity` recorded now so the log is usable later.
  Dependency added: `river` — online learning over one user's stream, pure Python, no service.
- [x] **Phase 7E.1** — the holdout. Of the nudges the gates approve, `PROACTIVE_HOLDOUT_RATE`
  (0.15) are withheld and logged with `withheld_action`, so adherence labels have a control
  group; propensity is now real (`rules-v2`). A withheld nudge occupies the cooldown slot it
  would have taken. `calibration()` has three named gates: ≥50 outcomes, Brier skill ≥0.10,
  reliability bins within ±0.10. See ROADMAP 7E.1.
- [x] **7D.1** — `retention_tick`: `purge_expired` now runs at startup and every 6 h. It had
  only ever run on request, so context events expired on paper and stayed on disk.
- [x] **P3 Stage 1, server half** — `app/learning/mobility.py`: next place as a printed
  transition table scored prequentially against the slot baseline (`ready` needs ≥30
  transitions and a ≥0.05 edge); departure as the `leave_within_15m` hazard through the
  shadow predictor, one row per 15-min `mobility_tick`, outcomes read from the place log or
  left open. Built against synthetic sequences; no collector exists yet. See ROADMAP.
- [x] **Phase 7F** — the self-development *envelope*. Typed change proposal validated
  before a worktree exists; the diff re-checked against the same rules; gate (ruff+mypy+
  pytest) in a redacted env with an allowlist; autonomy table where `self_dev` is NEVER
  and a red gate collapses everything to HUMAN; only docs/tests may self-merge and
  nothing self-deploys; every attempt recorded in `system_changes` including refusals.
  **No coding agent is wired in** — `run_attempt` takes the worker as a callable so the
  envelope is testable against a rogue one.
- [x] **Phase 7D** — context bus (ADR 0007). The phone sends *derived* features only;
  the boundary is Python, not a policy document. Deny by default, reject-raw-whole
  (never strip — stripping teaches the client that sending raw is fine), a closed
  place vocabulary, no consent mode that permits raw content, and revocation that
  purges and says how many rows it destroyed. Windowed gauges never sum.
- [x] **Phase 7E** — prediction, then intervention. Order is **gates → prediction →
  policy**: a model that never runs cannot talk anyone into being interrupted.
  `DO_NOTHING` is logged like any other action with the gate that produced it, so
  `silence_rate` is measurable. Reward comes from outcomes, not taps. River is
  shadow-only and has not earned calibration.
- [x] **Phase 7F** — self-development *envelope*, no worker wired in. The safety
  property is the gate (ruff/mypy/pytest in a redacted env; a timeout is a failure,
  an empty gate is not green), and the constitutional boundary is two independent
  mechanisms: `FORBIDDEN_PATHS` and `autonomy.decide` returning NEVER for `self_dev`.
  Jarvis may improve himself; never his authority to improve himself.
- [x] **Phase 7G** — the seam (`learning/candidates.py`) and the proactive tick.
  Deterministic rows in, candidate actions out; **stale context is not context**
  (`_fresh` is a hard gate, not a discount); `POST /learning/evaluate` takes no body
  so a client can ask Jarvis to think, never what to think. Proactivity is off by
  default. **PHASE 7 CLOSED** — 623 tests green, see ROADMAP 7G for the exit gate
  and the three security holes the review found.
- [x] **The loop (2026-09-24, phone)** — perceive → understand → predict → plan → act →
  observe → learn → replan, deterministic, no model: watch readings by measured time,
  attention + one interrupt policy + owed deliveries, every interruption's outcome learned,
  departure / arrival / attendance / gym forecasts that move the heads-up, next place v2,
  sessions + next activity, a prediction ledger, the watch as a node (link policy, buttons
  by moment, sampling, face), a bounded watchdog, a command language with the closed JSON
  form a model must use, memory by kind with decay, associations. Second pass: every
  surface reads the replanned day, usage windows cut from events (the old ones were
  whole-day buckets), revision observed/judged/learned and steering the plan (§5.5),
  spend in associations, FEE1 evidence capture, a watchdog over the senses and the ground
  (location, usage access, home screen, storage, database, Health Connect), "charge before you go",
  his calendars, the v7 techy-orange interface (rendered in CI: `docs/design/screens/`) and
  the Sunday weekly review, money forward (runway, Fuliza as a deadline) and the revision-gap
  heads-up before a CAT; then the launcher as a home (v8: HOME + the JARVIS page, One UI's
  paged drawer, gestures, shortcuts, badges, FOR NOW), the week as the watch face, and today on the lock
  screen; then class mode, "get ready" that lands, the wrist buzzing for every alert, and a voice.
  See `docs/INTELLIGENCE_SUBSTRATE.md` and ADR 0013.
- [x] **Pre-LLM hardening (2026-09-28, phone)**: the last deterministic pass before a model:
  - message → consequence, and the 28 Sep WhatsApp misreads fixed;
  - skip any class, and correct a wrong record;
  - his week's blocks, and his own places (from Maps too);
  - errands by place and window;
  - COSTS (sleep hours, classes, gym, revision, phone);
  - Room v10 with its first real migration;
  - the seam, privacy tiers, WHY, honest self-healing;
  - attendance judged in the ledger;
  - the surfaces and learning audit (`docs/HARDENING_AUDIT.md`);
  - 5 device tests.

- [x] **Device pass (2026-09-29, on his phone over USB)** — `docs/PHONE_SMOKE_TEST.md` § v10: the 00:23 crash
  (an uncompilable context build), the all-night CPU drain, four ANRs, triple GATT links, the stuck gym, a
  stale update check; coursework he can see; self-installing updates; places named by the phone's map; the
  week's face sent to the watch over Bluetooth by Jarvis itself (proven on his watch; JieLi auth ready for
  the desktop, `docs/JARVIS_ON_WATCH.md`). 5/5 device tests.
- [x] **On-phone brain (2026-10-07)** — `ai/`: a small model on the phone behind the seam (see the
  decisions log). The Android suite is ~575 JVM + Robolectric tests; CI is the count.
- **v4:** voice input, earbud triggers, Windows OS agent.

**V3 retrofit complete:** model strings are role-based DB config with a grep guard;
default is `gemini-3.8-flash`, cheap/extraction is `gemini-3.1-flash-lite`;
Instructor is in the brain seam; embedding rows record their model version.
