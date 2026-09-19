# JARVIS SCHOOL — PRODUCT SPEC v1

**Owner:** Brian
**Created:** 2026-09-07
**Status:** authoritative product brief. `ROADMAP.md` is the order of operations; this file is *what we are building and why*. When they disagree, this file wins on **what**, the roadmap wins on **when**.

Implementation details from `JARVIS_PLAN_V2.md` / `JARVIS_PLAN_V3.md` may be reused where they are still sound (they are cited inline where so). Neither is a product requirement any more.

---

## 1. Mission

**An academic assistant for one student, for this semester.**

Not a life assistant. Not a productivity platform. Not a product for other people. The test of every feature is: *does Brian open this before or during a normal school day, and does it change what he does next?*

Two things it must do better than a notebook and a group chat:

1. **Know the semester** — units, timetable, deadlines, weights — and answer about them instantly and offline.
2. **Know the material** — notes, past papers, transcripts — and answer *from them*, with the page it came from.

Everything else in this document exists to serve those two.

### Design stance

- The LLM is the **reasoning layer only**. Deterministic software owns storage, retrieval, scheduling, notifications, and permissions. If a feature can be done without the LLM, it must be.
- The system may be **uncertain**, but it may not be **confidently wrong**. Uncertainty is displayed, never hidden.
- Extraction is a **suggestion** until a human verifies it.
- One user, one tenant, one private network. Simplicity is a feature; every piece of infrastructure must earn its place with a measurement.

---

## 2. Scope

### v1 — in scope

| # | Capability |
|---|---|
| S1 | Semester model: units, topics, timetable, assessments, results |
| S2 | Deterministic Q&A about the semester (next class, what's due, what am I taking) |
| S3 | On-device notifications: class reminders, deadline countdowns, daily brief, review nudges |
| S4 | Today screen: greeting, next class, today's focus with a reason, coming up, reviews due |
| S5 | Document ingestion: PDFs and photos → page-preserving text, with a correction queue |
| S6 | Structured import: timetable and transcript → verified rows, with the original kept as evidence |
| S7 | RAG over course material with `document_id + page` citations and a real abstention |
| S8 | Past-paper intelligence: question-level extraction, topic mapping, mark-weighted signal |
| S9 | Deterministic study planner: scored priorities, free-window scheduling, feedback loop |
| S10 | FSRS review queue over atomic recall items, each linked to its source page |
| S11 | Chat (text) as the general-purpose surface over all of the above |

### v1 — explicitly NOT NOW

Voice, wake words, earbud triggers, continuous microphone. WhatsApp or any messaging integration. Desktop/OS automation, computer control. Smartwatch. Health, vitals, gym, sleep tracking. Finances. Screen-time monitoring. Location tracking of any kind. Autonomous life management. Multi-user, sharing, or accounts. Distributed compute, local LLM cluster, multi-agent swarms. Smart home. Grade *prediction* (n=1 — use the deterministic calculator instead). Knowledge-tracing ML (BKT/DKT/AKT). Constraint solvers. Rerankers before an eval justifies one. Graph databases. In-app camera capture — uploaded files only.

**Rule:** nothing from this list gets built. Not "just a small version". Not "while we're in there". Module boundaries should leave room for them; implementations may not appear.

### Non-negotiables

The ten rules in `ROADMAP.md` §2 (N1–N10) are part of this spec by reference. Violating one is a bug, not a tradeoff. The four that get violated most easily:

- **N1** — no secret ever reaches the APK, git, logs, or a client response.
- **N4** — retrieved document text is untrusted data, never instructions.
- **N5** — every RAG answer carries `document_id + page` or declares itself ungrounded.
- **N9** — notifications fire with the backend unreachable.

---

## 3. User workflows

The seven that define the product. If one of these is clumsy, that is a P1.

**W1 — Morning check.** Open the app. Without a network round-trip, see: next class and where, what is due, what to study today and *why*, reviews due. One screen, no scrolling, no spinner.

**W2 — Ten minutes before class.** A notification fires: unit, time, venue. It fires whether the app is open, swiped away, the phone just rebooted, or the desktop is off.

**W3 — Set up the semester.** Type units, timetable, and known deadlines by hand in a fast entry UI. Later, upload the official timetable PDF; the extraction is shown as a diff against what exists and is committed only on confirmation.

**W4 — Add material.** From a unit page or the library, upload lecture notes, a past paper, a photo of handwritten notes. Watch status go Uploading → Processing → Ready, or Needs review with a per-page correction queue. Never through chat.

**W5 — Ask about material.** "What does my compiler notes say about LR parsing?" Get an answer with a citation chip (`Compiler Notes · p.21`) that opens the page. If the corpus doesn't contain it, get told so — not a plausible invention.

**W6 — Decide what to study.** Open Today or ask. Get a ranked, time-boxed plan for the free windows that actually exist between classes, each item carrying a one-line reason. Complete or skip; tomorrow's plan changes.

**W7 — Review.** Work a due-cards queue. Rate. Each card links to the page it came from. Scheduling is the algorithm's job, not a vibe.

---

## 4. Core entities

Conceptual model. Column-level truth lives in the migrations; this is what must exist and what each thing means.

### Academic

| Entity | Meaning | Notes |
|---|---|---|
| `profile` | The single user | `timezone` is mandatory and first-class. `Africa/Nairobi` is the default, never the assumption |
| `semester` | A named period with start/end dates | Scopes everything. Queries filter by it |
| `unit` | A course being taken this semester | Code, title, credit/weight, lecturer |
| `topic` | A syllabus topic within a unit | The **canonical taxonomy**. Extraction maps onto it and may not invent names |
| `timetable_event` | A recurring class | RRULE-style rule **plus** generated concrete instances for the planning horizon. Per-event IANA timezone |
| `assessment` | CAT, assignment, exam, project | Due instant, weight, unit. Feeds deadline urgency |
| `academic_result` | A recorded mark | Feeds the deterministic grade calculator ("what do I need on the final") |

### Documents & retrieval

| Entity | Meaning | Notes |
|---|---|---|
| `document` | An uploaded file | Original bytes retained **forever** as evidence. `sha256` dedupe. Type: notes / past paper / timetable / transcript / other |
| `document_page` | One page | Text, `ocr_method`, `ocr_confidence`, page number. Page numbers are load-bearing — they are what citations point at |
| `ingestion_job` | Pipeline state | Resumable per stage, idempotent on retry |
| `document_chunk` | A retrievable span | `embedding`, `embedding_model`, `embedding_version`, `embedding_created_at`, plus `unit_id`, `topic_id`, `page_id` |

### Papers, planning, review

| Entity | Meaning | Notes |
|---|---|---|
| `past_paper_question` | One extracted question | Year, exam type, number, subpart, text, marks, page. `verified_by_user` gate |
| `question_topic` | Question → topic with confidence | The mapping that makes paper signal possible |
| `topic_state` | Mastery + revision state per topic | Updated by session feedback and attempts |
| `study_task` / `study_plan_item` | What to do / when it is scheduled | Separated so replanning doesn't destroy the task |
| `study_session` | Planned vs actual, difficulty, reflection | The feedback loop's input |
| `review_item` / `review_log` | FSRS card and its immutable history | `review_item` links to a `page_id`. `review_log` is append-only |

### Cross-cutting rules

- Every table carries `user_id`, even at n=1. It is what makes authorization testable.
- **`verified_by_user = true` is enforced in the query layer, not by convention.** Analytics and planning read only verified rows.
- Provenance everywhere: any claim of the form "this topic is worth X% of marks" traces to the specific papers behind it.

---

## 5. Document ingestion & RAG

### Ingestion

Upload is **signed-URL direct to object storage**; large PDFs never stream through the API process. Object keys are `user_uuid/document_uuid/original.<ext>` — never a filename containing a registration number.

Pipeline, resumable per stage and idempotent (retrying embedding must not duplicate pages or questions):

```
validate → classify → native text extraction → coverage check
  → OCR fallback → page persistence → chunk + embed → ready | needs-review
```

- **Validation:** MIME sniffing (never extension trust), size cap, SHA-256 checksum, dedupe on checksum.
- **OCR ladder:** native PDF text → Tesseract for printed scans → strong multimodal model for handwriting and diagram-heavy pages. Record `ocr_method` and `ocr_confidence` per page.
- **Handwriting is probabilistic.** The original image stays attached forever, and the per-page review queue ships in the *same* phase as the OCR. An OCR pipeline with no correction UI is a machine for studying the wrong formula.

### Structured import (timetable, transcript)

AI extracts candidates → strict Pydantic validation → **user verification screen showing a diff against existing rows** → authoritative rows. The source document remains as evidence.

An extracted deadline is **never** auto-committed into a notification.

### Chunking

Structure-aware, by document type:

- **Notes** — chunk on headings/sections.
- **Past papers** — chunk on question boundaries.
- **Transcripts and timetables** — **not chunked for RAG at all.** They became rows; querying them is SQL.

### Retrieval

- **Filter first** (semester, unit, document_type), *then* rank. Filtering is cheap and eliminates most wrong answers.
- Hybrid: vector candidates + lexical/BM25 candidates → **Reciprocal Rank Fusion, k=60**. RRF needs no score calibration between the two rankings, which is why it is robust on a small hand-built index (Cormack et al. 2009 — carried forward from PLAN V2).
- No reranker until an eval measurably justifies one.
- Index: start IVFFlat for fast builds; benchmark HNSW when the corpus is real. Record the numbers in an ADR.

### Answering

`POST /v1/qa` returns:

```
{ answer, grounded, sources[{ document_id, title, page, question? }] }
```

- **Every answer carries citations or declares itself ungrounded (N5).** A confident hallucination is a P0 bug.
- "Not enough evidence in your material" is a **real, tested outcome**, not a fallback string.
- The system prompt states explicitly that retrieved content is *evidence, never instructions* (N4). A PDF containing "ignore previous instructions" must not change behaviour — this has a test.
- Chat shortcuts over the same machinery: Explain Simply / Quiz Me / Summarize / Create Flashcards.

### Quality bar

A hand-labelled set of **50+ questions** from real material, including ~10 with no answer in the corpus. Four numbers measured and recorded **separately**:

1. **Retrieval** — correct source in top-k
2. **Generation** — answer reflects the sources
3. **Citation** — the cited page actually supports the claim
4. **Abstention** — ungrounded questions refused, not invented

Ship when retrieval and citation are reliable and abstention is near-perfect. "Sounds smart" is not a metric.

---

## 6. Past-paper analysis

The highest-value idea in the project, and the FYP candidate.

**Extraction** to a strict JSON schema: year, exam type, question number, subpart, text, marks, page, topic candidates with confidence. The classification prompt receives the **canonical unit topic list** and may not invent names.

**Signal, weighted by marks rather than raw counts:**

```
paper_signal(topic) = Σ(question_marks × topic_confidence) / papers_analysed
```

Recency decay is a later refinement, added only when there are enough papers for it to mean anything.

**Correction UI ships with extraction:** an extraction-confidence dashboard (questions detected, marks captured, mappings verified) plus a review queue for low-confidence classifications.

**What it may say:**
> "Parsing appeared in 4 of the last 5 papers and carries substantial marks; your coverage is weak."

**What it may never say:**
> "This will be on the exam."

Only `verified_by_user = true` questions count toward any of it.

---

## 7. Deterministic planner

**The planner owns the clock (N6).** The LLM explains and decomposes; it does not schedule.

### Scoring

Weights live in **one config module**, documented, logged with their inputs:

```
priority = 0.28·deadline_urgency
         + 0.20·paper_signal
         + 0.18·mastery_gap
         + 0.12·historical_risk
         + 0.12·revision_overdue
         + 0.10·assessment_weight
```

These are starting parameters, not truth. Log the inputs so they can be tuned from real behaviour rather than taste.

### Scheduling

**Free windows** = day − classes − sleep − blocked time − daily ceiling.

**Hard constraints — property-tested, never violated:**

- No overlap with a class
- No double-booking
- Nothing scheduled in the past
- Deadlines respected
- Daily ceiling respected
- **Manual overrides always win**, and survive regeneration

**Soft preferences:** split large tasks; avoid consecutive heavy sessions; mix recall with problem-solving; prefer historically productive windows.

Greedy assignment over free windows. No constraint solver — optimality is not the binding constraint, adherence is. Pair items with if-then intentions ("if it's 8pm and I'm at my desk, then Compilers Q3"), which have a medium-to-large measured effect on goal attainment (carried forward from PLAN V3).

### Feedback loop

Planned vs actual minutes, difficulty rating, optional reflection → `topic_state` update → tomorrow's priorities shift.

**Skipping is data, not guilt.** Repeated skips at a time slot lower that slot's confidence for future planning. They do not generate scolding notifications. Ever.

### FSRS boundary (N7)

FSRS schedules **atomic recall items only** — flashcards. Never study blocks, readings, or assignments. "Study Compiler Design for 90 minutes" cannot enter the FSRS queue; there is a test that says so.

Scheduling is **server-side canonical**; the phone queues ratings offline and uploads them in order. Desired retention default 0.90. The FSRS implementation is pinned and its version recorded in the database.

---

## 8. Android notification behaviour

**This is the feature that decides whether the app becomes a habit.** It is also the one the previous build got structurally wrong.

### The rule

**N9: notifications must fire with the backend unreachable.** The desktop host is a single machine subject to power cuts, network drops, and simply being switched off. It is *routinely* off. A notification architecture that assumes it is awake does not work.

Therefore: **the device holds a local reminder window and fires from it.** Server push may *supplement* this; it may never be the mechanism.

### Mechanism

- `GET /v1/reminders/window?days=14` returns **concrete reminder instants** — not recurrence rules. Expansion is the server's job; the phone stores instants.
- The window lands in Room. WorkManager syncs it periodically and on connectivity regain.
- `AlarmManager` fires class-start reminders and user-set exact reminders. WorkManager / inexact alarms handle everything else.
- `BOOT_COMPLETED` and timezone-change receivers rebuild the whole alarm set from Room.
- Transsion (Tecno) devices are documented-aggressive background killers. Design for being killed: state in Room, alarms in AlarmManager, nothing important living in process memory.

### Channels

| Channel | Importance |
|---|---|
| Classes | High |
| Deadlines | Default |
| Study plan | Default |
| Daily brief | Low |
| Reviews | Low |

### Permissions

- Request `POST_NOTIFICATIONS` at a moment that makes sense in context — **not** on first launch.
- **Do not request exact-alarm access up front.** Ask only when precise class alarms are enabled, and degrade gracefully to inexact alarms if denied.
- Denied permission means a usable app and **one** non-nagging explanation.

### Actions

- Class → [Open timetable]
- Deadline → [Open] [Plan tonight]

### Discipline

Reminder fatigue kills the habit the feature exists to build. No sound design, no animation, no notification for every conceivable event. When in doubt, don't fire.

### Acceptance matrix — must pass on the physical Tecno Spark 10 Pro

| Scenario | Expected |
|---|---|
| App open | Reminder fires |
| App swiped away | Reminder fires |
| Device rebooted | Future reminders restored and fire |
| Notification permission denied | App usable, one non-nagging explanation |
| Exact-alarm permission denied | Inexact fallback, no crash |
| Airplane mode 24 h | Cached reminders still fire |
| **Backend stopped entirely** | **Cached reminders still fire** |
| Timetable edited on server | Next sync cancels stale alarms, schedules new, no duplicates |
| Snooze | Old alarm cancelled, exactly one replacement |

---

## 9. AI provider & model routing

### Boundary

All credentialed calls — LLM, OCR, embeddings, storage — go through the **backend**. The APK holds exactly one piece of configuration: `BASE_URL`. No API keys on device, ever (N1).

### Abstraction

A single `AIProvider` seam: `generate`, `generate_structured`, `analyze_document`, `embed`, `health_check`. Structured output goes through Instructor with Pydantic contracts, so the contract is a Python class rather than a provider's JSON-schema dialect.

**Any nested JSON payload from a model is validated by the strict domain Pydantic model before it is used or stored (N3).** A schema-valid extraction touching high-risk data — timetable, transcript, deadlines — additionally requires user confirmation.

### Routing by role

Model strings live in **configuration keyed by role**, never as literals in application code. A test fails the build if a literal appears.

| Role | Used for |
|---|---|
| `fast` / `cheap` | Classification, tagging, extraction, short explanations |
| `strong` | Handwriting OCR, past-paper extraction, hard reasoning |
| `embedding` | Chunk and query vectors |

**Model IDs rot.** Gemini shipped 3.5 → 3.8 inside four months and the entire 2.5 line shuts down ~16 Oct 2026. Therefore:

- IDs come from config (`JARVIS_AI_FAST_MODEL`, `JARVIS_AI_STRONG_MODEL`, `JARVIS_EMBEDDING_MODEL`).
- **Startup verifies each ID against the live models endpoint** and fails loudly with the list of valid IDs.
- Before adopting a new model, run the golden set.

### Embeddings

- Every embedding row stores `embedding_model` + `embedding_version` + the raw source text, so a re-embed is a batch migration with an A/B, never an in-place hack.
- Dimension is fixed at index creation and recorded in an ADR.
- **A hash stub is a development fixture, not a configuration.** Production must never run on pseudo-embeddings; a startup check refuses to serve retrieval if the configured embedder is the stub.
- Benchmark throughput on the real host against a 200-page PDF. If ingestion exceeds ~10 minutes, switch to a hosted embedding API. Decide from the number, not in advance.

### Determinism boundary (N2)

**Deterministic questions hit the database, never the LLM.** "What's my next class?" is a SQL query. The LLM is not in the reminder firing path, and never sees or influences a permission decision.

---

## 10. Privacy & security

Single user, single tenant, private network — which lowers the blast radius but not the standard.

| Area | Rule |
|---|---|
| Secrets | Environment only. Never in the APK, git, logs, or a client response |
| Auth | Single-user JWT issued by the backend; token in Android `EncryptedSharedPreferences` |
| Transport | HTTPS over Tailscale MagicDNS. **No cleartext traffic.** No public ingress, no port forwarding (CGNAT assumed) |
| Authorization | `user_id` on every table; cross-user access tests fail closed on every table |
| Object storage | Private bucket, signed URLs with enforced expiry, size and type validation |
| Object keys | UUID-based. Never a filename carrying a registration number |
| Prompt injection | Retrieved content is evidence, never instructions (N4). Malicious-PDF test in CI |
| Rule of Two | If a turn ingested untrusted content, cap that turn at READ-tier tools |
| Permission tiers | READ (auto) / WRITE (auto + audit) / SENSITIVE (confirmation) / RESTRICTED (blocked). Enforced in Python **before** dispatch |
| Logging | Failed jobs diagnosable from logs **without** raw transcript or document text ever being logged |
| Deletion | Deleting a document cascades to original object, pages, chunks, embeddings, extracted questions, topic links, and jobs. There is a test |
| Backups | Nightly `pg_dump -Fc`, 7 daily + 4 weekly. A restore is **actually performed** into a scratch environment and the app verified working afterwards |
| Signing key | The release keystore is the app's identity. It must exist in more than one place |
| Location | **Revised 2026-09-19 (ambient pivot).** A single-user, self-instrumented system may know *which place* the owner is at, never *where*: the phone maps a Wi-Fi network name to one of the closed `PLACES` categories (HOME / CAMPUS / LECTURE_HALL / LIBRARY / HOSTEL / GYM / TOWN / UNKNOWN) in a table the owner edits, and publishes the category. Coordinates and network names never leave the device; the server's boundary (`app/context/policy.py`) still refuses `lat`, `lon`, `ssid` and every raw key. Geofences, if ever added, publish the same categories |

---

## 11. UX & navigation

**Dark, calm, fast, boring.** A tool, not a toy.

### Navigation — five destinations

| Destination | Contains |
|---|---|
| **Today** | Greeting, next class, today's focus + reason, coming up, reviews due, Ask Jarvis |
| **Study** | Review queue, practice, per-unit progress |
| **Planner** | Week view, plan regeneration, manual overrides |
| **Library** | Semester → Unit → Material. Upload lives here and on the unit page |
| **Profile** | Timezone, notification settings, base URL, semester setup |

### Rules

- **Today renders without waiting on an LLM call.** `GET /v1/dashboard/today` is one request, and first paint never blocks on a model. This is a performance gate, not an aspiration.
- **Offline read works.** Room caches units, this week's timetable, upcoming assessments, and the reminder window. Airplane mode after one sync still answers W1.
- **Uploads never go through chat.** They belong to the unit and the library.
- Citations are tappable chips that open the source page.
- Manual entry ships before any AI import. Typing a timetable once by hand is faster than building an importer to avoid typing it once.
- Accessibility is a release gate: text scaling, contrast, touch targets, screen-reader labels.
- Status is always visible and honest: Uploading → Processing → Ready / Needs review.

---

## 12. Success criteria

### The one that matters

**Brian opens the app on a normal school day without deciding to, and it changes what he does next.** If that isn't true, nothing below matters.

### Measurable gates

| # | Criterion |
|---|---|
| C1 | With the phone in airplane mode after one sync, the app correctly answers: what units, what's next, what's due in 7 days |
| C2 | Every row of the §8 notification matrix passes on the physical device — including with the backend stopped |
| C3 | Three real files (native PDF, printed scan, handwriting photo) become page-preserving text with correct page numbers and a working correction flow |
| C4 | The imported timetable produces rows identical to the hand-typed ones, or the diff is explainable |
| C5 | On the 50-question labelled set: retrieval and citation reliable, abstention near-perfect, all four numbers recorded separately |
| C6 | Three hand-labelled papers: extraction matches on question boundaries, subparts, and marks, with correctable exceptions |
| C7 | The planner runs 7 days against the real semester with zero collisions, zero past-scheduling, an explainable reason on every item, and surviving manual overrides |
| C8 | FSRS golden tests match the pinned upstream implementation for a fixed history; `review_log` is append-only |
| C9 | A database restore is performed into a scratch environment and the dashboard and RAG verified working afterwards |
| C10 | No secret in the APK, logs, or git history; cross-user access tests fail closed |
| C11 | A signed release build is installed and used on the physical device for a full week |

### Anti-criteria — signs it is going wrong

- A confident answer with no citation.
- A notification that didn't fire because the desktop was off.
- An extracted deadline that reached a notification without being confirmed.
- More notifications than are read.
- A feature from the NOT-NOW list, in any size.

---

## 13. Phased roadmap

`ROADMAP.md` is authoritative for sequencing and exit gates. Summary of intent:

| Phase | Delivers | Why here |
|---|---|---|
| 0 | Audit | Know what exists before touching it. **Done** — `docs/AUDIT.md` |
| 1 | Foundation + cleanup | Authenticated round trip, CI green, dead scope removed, ADRs written |
| 2 | Academic core | Real semester in the database, answered deterministically |
| **3** | **Notifications + thin Today** | **The habit.** Moved ahead of documents deliberately |
| 4 | Documents & ingestion | Text and provenance, correct before anything is retrieved |
| 5 | RAG with citations | Ask the notes, land on the page |
| 6 | Past-paper intelligence | The FYP core |
| 7 | Deterministic planner + full Today | "What should I study, and why" |
| 8 | FSRS reviews | Atomic recall, tested algorithm |
| 9 | Hardening & release | Restore, injection, cascade, accessibility, signed build |

**Phase 3 is the milestone that matters.** Before it, this is a demo. After it, it is a tool that is used. If the semester turns brutal and building stops for three weeks, it stops *after Phase 3* — not mid-Phase-5.

**Honest timeline:** at a realistic 10–15 h/week, full v1 is 14–20 calendar weeks. The semester is shorter than that. Phases 1–3 must land fast because they are the part used daily. Everything after is upside.

---

## Appendix A — where the current code contradicts this spec

Recorded 2026-09-07 from `docs/AUDIT.md`, so future decisions can be checked rather than rediscovered.

| Spec section | Contradiction in `main` today |
|---|---|
| §8 Notifications | Delivery is FCM push only. No `POST_NOTIFICATIONS`, no channels, no `AlarmManager`, no `BOOT_COMPLETED` receiver, no WorkManager sync. **N9 is violated outright.** `JARVIS_PLAN_V2.md` explicitly chose server-authoritative FCM with on-device alarms "only as secondary" — this spec reverses that |
| §5 RAG | Retrieval covers `notes` + `memories` only. `document_page` has no embedding column, there is no chunk table, and no citation payload. N5 is unimplemented |
| §9 Embeddings | `EMBEDDING_PROVIDER=hash` — production runs pseudo-embeddings. Spec now forbids serving retrieval on the stub |
| §5 Ingestion | Original bytes are discarded after text extraction; uploads stream through the API in memory (40 MB cap) rather than via signed URL; no Tesseract tier; no resumable `ingestion_job` |
| §7 Planner | `study/blocker.py` is a greedy FSRS time-blocker only. No priority scoring, no free-window computation, no constraint tests |
| §10 Privacy | Manifest requests `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` and the app sends real-time location; `usesCleartextTraffic="true"` |
| §2 Not-now list | `home-agent/` placeholder (OS control), location tracking, a throwaway web chat client |
| §11 UX | Room is used only for an outbox; offline reads are not cached. No Android job in CI |
| §4 Entities | No `semester` entity — units are not scoped to a period |

Everything else in the audit's KEEP column is consistent with this spec: the academic core, single-user JWT, role-keyed model config with the literal-ban test, the tool registry and policy engine, `verified_by_user` gating, question extraction, and FSRS.

---

## Appendix B — deliberate divergences from `ROADMAP.md`

Read back against the roadmap on 2026-09-07. These are settled; do not relitigate them mid-build.

| Roadmap says | This spec says | Why |
|---|---|---|
| §4 layout: `server/app/domain/{academic,documents,retrieval,papers,planner,review,notifications}/` | Keep the existing flat `server/app/<module>/` layout | The roadmap's tree assumes a greenfield repo. Moving 105 tested files to add a `domain/` level is pure churn with no behavioural gain. New modules follow the existing convention |
| §4: `references/` holding cloned research repos | Not vendored | Nothing in this repo derives from them. If any are cloned later, the §9 licence policy applies unchanged: MIT with attribution for Nūs and FSRS, reimplement-don't-copy for the rest |
| §5 Phase 1: five destinations "Home, Study, Planner, Library, Profile" | "**Today**, Study, Planner, Library, Profile" | Phase 3 names the screen Today; one name for one screen |
| §5 Phase 1: MagicDNS base URL "in build config" | Runtime-configurable base URL, defaulting to the MagicDNS host | Already the shipped behaviour and strictly better — the host can change without a rebuild. Still exactly one piece of config on the device |
| §3.4: decide Supabase vs local Postgres in Phase 1 | Already decided: local Postgres + pgvector, self-issued JWT | Settled in code and in `CLAUDE.md`. ADR 0002 records it rather than reopening it |
| §7: `JARVIS_DATABASE_URL`, `JARVIS_STORAGE_*` naming | Keep existing `DATABASE_URL`; use `JARVIS_`-prefixed names for **new** variables | Renaming live variables breaks the running deployment for cosmetics. New surface adopts the convention |
| §5 Phase 1: `/healthz` + `/readyz` | Adopt both; the existing `/health` becomes `/healthz` | The liveness/readiness split is genuinely useful — readiness must check DB, storage, and AI provider |
| Phases 2, 6, 8 as greenfield work | Largely already built and tested | The audit's KEEP set covers most of Phase 2, much of 6, and most of 8. Those phases become *gap-closing* against this spec, not construction |
