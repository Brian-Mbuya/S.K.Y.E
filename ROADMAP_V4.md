# Jarvis — Roadmap V4

`ROADMAP.md` is the history: what was built, why, and what each phase's bugs
taught. **This file is the forward plan.** It supersedes the milestone ordering
in CLAUDE.md.

Three directions arrived at once — full device context, a UX/IA overhaul, and
Jarvis growing past school into a multi-domain assistant. They are all
reasonable. They are not all urgent, they collide with each other and with two
decisions already written down, and doing them in the order they were described
would produce a half-finished app on top of a backend nobody can trust.

So this orders them, says what has to be decided before any of it is written,
and keeps the outstanding academic milestones (M6–M9) in view rather than
letting a gym module quietly displace a final-year project.

---

## 0. Where things actually stand

**Shipped and working:** Phases 0–7 server-side (planner, temporal memory,
context bus, learning policy, provenance, self-development envelope), plus the
7.5 UI pass — Today rebuilt around the planner, three tabs, Offline Survival
Mode, the Jarvis overlay with screen context, and Study home.

**Deployed.** The Dell runs `e28cef66` as of 2026-09-09: `/readyz` ready, 58
live tools, `get_study_plan` present, 111 commits of system history ingested.
Phase 7 is now on the machine Brian actually talks to, not only in the
repository.

The deploy script I wrote blind needed three fixes to get there — wrong service
name, missing venv, and system-change ingestion attempted inside an image that
deliberately carries no git repository (PRs #5, #6). A fourth was still in the
failure path afterwards, printing logs for a service that does not exist, which
is exactly where a wrong name costs the most.

**Outstanding from V3:**

| | | Status |
|---|---|---|
| M4b | Android app, offline-first | Partial — the offline half is done, sensors are not |
| M6 | Ingestion → OCR → extraction → correction → F1 eval | **The FYP core.** Partly built |
| M7 | FSRS review queue + time-blocker | Done 2026-09-19 — queue existed; the blocker now plans due reviews |
| M8 | Hybrid retrieval (RRF) over notes + past papers | Done 2026-09-19 — the indexes choose the candidates; naming a file ranks it first |
| M9 | Topic ratings, gated on ≥100 verified attempts | Not started; server already enforces the gate |

**What does not exist that people assume does:**

- Jarvis has **no sensor access at all.** 7D built the context bus server-side;
  the Android collectors were never written. Every "does he know my phone"
  answer is currently no.
- 7E's learning policy is real and sits on an **empty table** — it has never had
  data to learn from.
- Topic-level **exam frequency** ("this topic is 22% of the paper") is computed
  inside the planner and has no HTTP endpoint. Personal performance
  (`weak-questions`, `analytics/summary`) does have one.

---

## 1. Decide before writing code

Two of the three new directions reverse decisions that are already written down
and enforced by passing tests. Reversing them is Brian's call — it is his phone
and his data — but it should happen as an explicit ADR, not as a diff that
quietly contradicts the tests still asserting the old rule.

### D1 — Full Context Mode vs. ADR 0007 and the 7D boundary

ADR 0007 rejected **accessibility-service screen scraping** and **READ_SMS**
"permanently, not deferred". The 7D privacy boundary refuses raw content at the
door: `FORBIDDEN_KEY_PARTS` blocks `lat`, `lon`, `text`, `body`, `sms`; there is
**no upload mode that permits raw content**, deliberately, so that no future
call site can select one.

Full Context Mode asks for exactly those things: raw coordinates, notification
bodies, accessibility node text.

This is not a refusal — a single-user assistant on its owner's own device is a
different threat model from a product. But three things are worth deciding
consciously rather than discovering later:

1. **The boundary code is tested.** Inverting the behaviour without rewriting
   `app/context/policy.py` and its tests leaves the suite as the only surviving
   statement of intent, disagreeing with the running system. Either the tests
   change with the decision, or the decision is not real.
2. **Notification bodies and screen text contain other people's words.** Brian's
   location is Brian's. A WhatsApp message body is someone else's, stored on
   Brian's server, and later readable by a model. That is a real distinction and
   it deserves one sentence of decision, not silence.
3. **AccessibilityService is the one with the sharpest edges** — battery,
   Play-Store policy if this is ever distributed, and the largest blast radius
   if a tool call goes wrong. It is also the *least* necessary for the questions
   in the brief: "where am I", "what app", "how long on my phone", "did I go to
   the gym" are all answerable from location + UsageStats + notifications
   without reading the screen.

**Recommendation:** write **ADR 0009 — Full Context Mode**, adopt raw location,
UsageStats and notification metadata now, and defer AccessibilityService to its
own decision once the rest is delivering value. Keep `FULL_CONTEXT_MODE` as a
real server-side flag so the boundary still exists in code and can be turned
back down.

### D2 — Autonomy tiers

The brief asks for low-risk writes to execute without confirmation. This mostly
already matches the permission model: READ is automatic, WRITE is automatic with
an audit row, SENSITIVE requires confirmation. The change needed is **not** the
tier machinery — it is that some tools are classified more conservatively than
they need to be for a single user.

**Recommendation:** re-tier individual tools (create task, log workout, snooze
reminder, set preference → WRITE), and leave the tier system itself alone. The
hard boundary in §9 of the brief — delete files, send messages to other people,
money, credentials, device wipe — maps onto SENSITIVE/RESTRICTED as they exist.

### D3 — Does Gym come before the FYP?

M6 is the final-year project and has a deadline. Gym does not. The domain
refactor that Gym needs is genuinely valuable and should happen — but P4 below
is a week of work that produces no thesis.

**Recommendation:** P0–P2 first regardless (they are days, not weeks, and the
app is untrustworthy without them), then **M6 to completion**, then Gym. If that
ordering is wrong because motivation matters more than sequencing right now,
that is a legitimate answer — but it should be chosen, not drifted into.

---

## 2. The phases

### P0 — Trust and speed (days) 🔴

Nothing else matters while the app is slow and its numbers are wrong. A
personal assistant that shows 8 units when there are 7, and completes a task
because a thumb landed on a card, is one the user stops believing.

**P0.1 — Fast path.** 20+ seconds for "what's my next class?" is the single
worst thing about Jarvis today. Route deterministic questions to a tool call
without an agentic loop: intent router → direct tool → answer. Do not run
memory retrieval, capability scans or self-development inspection for a question
that is a database lookup. *Targets: cached local < 500 ms, single tool call
< 2 s, simple model answer < 3–5 s.* Profile first — publish where the 20 s
actually goes before optimising a guess.

**P0.1b — Adaptive execution lanes.** ✅ *(shipped — ADR 0009)*

Built as described below, with one change worth naming: **the lane is chosen
from evidence, never predicted.** Only the fast lane is decided up front, by the
existing conservative router. Everything else *starts* interactive and escalates
when something measurable says it must — the tool the model actually selected
declares it cannot finish in the remaining budget, or the budget ran out. A
classifier guessing "this looks like a long one" would have been a second, worse
model deciding without evidence.

`command_jobs` + `job_side_effects` (migration 0027), `app/execution/`
{lanes, jobs, runner, api}, a third scheduler job draining the table, and 30
tests — one per acceptance property, plus an end-to-end run that escalates,
crashes mid-job, is reclaimed by lease expiry, replays the write it had already
done rather than repeating it, and delivers into the original conversation.

*Known limit, stated rather than hidden:* nothing the model can call today is
minutes-long, so in production the lane fires on budget exhaustion (multi-round
turns), which is the measured failure. The genuinely long work — ingestion, OCR,
practice-paper generation — reaches Jarvis through HTTP endpoints rather than
tools. When one of those becomes a tool it declares `expected_seconds` and routes
to the durable lane on its first call.

---

*Original specification, kept for the record:*

The danger in P0.1 is that "make it fast" quietly becomes "make it shallow":
lower reasoning everywhere, shorten every timeout, force everything through the
router. That trades one bad assistant for another. Speed for lookups must not
cost capability on hard work.

Four lanes, chosen per request:

| Lane | For | Behaviour |
|---|---|---|
| **Fast deterministic** | exact low-risk lookups | skip retrieval, deterministic rendering, target < 500 ms |
| **Standard interactive** | ordinary questions, a few tools | normal context + model path, within the interactive budget |
| **Durable long-running** | research, multi-document analysis, bulk work, long tool chains | persist a job *before* material work; acknowledge truthfully; execute outside the request; checkpoint; resume; deliver back into the conversation |
| **Approval-required** | risky or consequential | persist the plan, request approval, resume *that job* rather than reconstructing intent from chat history |

**Choosing the lane must not cost a model call.** P0.1's router already handles
the obvious deterministic cases. For everything else the first planning decision
returns an execution policy alongside its plan, or the lane comes from cheap
metadata on the selected tools.

**Tool registry gains execution metadata:** typical duration, maximum
synchronous duration, `can_run_in_background`, `checkpointable`, retry policy,
idempotency requirement — alongside the risk tier it already carries.

**The deadline becomes visible to the orchestrator.** It must know how much
synchronous time is left and convert to a durable job *before* the client gives
up. "I did not complete that message in time — retry" is the failure this
exists to delete.

**Job state machine:** `QUEUED → PLANNING → RUNNING → WAITING_FOR_APPROVAL →
RETRYING → COMPLETED | FAILED`, persisting the originating conversation, the
chosen lane, the plan and current step, completed tool calls, idempotency keys,
checkpoints, retry count, progress summary, and the final output or an
actionable failure reason.

**Bounded retries with per-tool timeouts, and a retry must never repeat a
completed side effect** — the idempotency keys are what make that true rather
than hoped for. On failure Jarvis names the step that failed and keeps enough
state to continue, instead of asking the user to start again.

**Instrument:** lane and why it was chosen, estimated vs actual duration, queue
time, retrieval and context time, model time per call, tool time per tool, time
to first acknowledgement, completion time, background transitions, retries and
timeout cause, and whether a resume actually succeeded.

**Acceptance:** "what's my next class?" stays fast · a normal multi-tool
question stays interactive · a deliberately slow multi-step task becomes a
durable job *before* the deadline · the user gets a quick truthful
acknowledgement rather than a timeout · the job survives a server restart and
continues from its checkpoint · completed side effects are not repeated after a
retry · approval-required work resumes after approval · the final answer lands
in the original conversation · compound requests are never mistaken for
lookups · **high-effort work keeps its reasoning quality rather than being
degraded for speed**.

**Never claim work has started unless a durable job row exists.** This is the
same rule as everywhere else in Jarvis: saying it happened is not evidence it
happened.

**Reuse P0.1c's channel, do not build a second one.** `app/progress.py` already
carries per-stage lines to the phone. A durable job's steps belong on the same
board keyed by the job id — with one difference that matters: a job outlives the
request, so its progress must be persisted with the job row rather than held in
memory. The in-memory board is right for a turn and wrong for a job.

**P0.1c — Show the work.** ✅ *(shipped)* "Jarvis is thinking" said the same
thing about a 300 ms lookup and a twenty-second six-tool turn, so the user could
not tell working from hung. Each stage now announces itself **as it begins**:
`app/progress.py` holds a bounded in-memory board per in-flight turn, published
from `TurnTrace.enter` (the one place every stage transition already goes
through, so the two cannot drift), plus a line per tool written *before* the
tool runs. `GET /chat/progress/{turn_id}` serves it, owner-scoped, and the phone
polls it while it waits — Chat shows the trail, the overlay shows the current
line. Fixed strings and real tool names only; no model writes progress copy.
An unknown id returns an empty board rather than 404 (the first poll races the
POST), and a poll failure is swallowed: the answer never depends on the display.
Board lives with the process — `TurnTrace` still writes the durable record.

*Still owed with P0.1b:* the after-the-fact summary (what ran, how long) on the
finished message, and step-level progress inside a durable job.

**P0.2 — Task completion.** ✅ *(shipped)* An explicit 44 dp checkbox completes;
the card body expands the task's detail instead of destroying the row. Undo runs
for six seconds and restores the task **at its original index** — and reaches the
server (`POST /tasks/{id}/reopen`, plus a `reopen_task` tool), because an undo
that only repainted the screen would be corrected into a lie by the next sync.

**P0.3 — Reminder count.** ✅ *(shipped)* `ReminderDao.pendingToday(from, endOfDay)`
counts what is still to fire today. The recurrence expansion stays where it
belongs — arming alarms offline — instead of being read as a number.

**P0.4 — Fixture data.** ✅ *(shipped, server side)* Extended the existing
`app/retrieval/scope.py` rather than inventing a parallel flag: `FIXTURE_SEMESTER`
plus `course_filter(scope)`, applied in the unit list, the dashboard, setup and
the planner's candidates. Structural, so a rename cannot defeat it. A Developer
Mode toggle to *show* fixtures is not built — nothing needs it yet.

**P0.5 — Back navigation.** ✅ *(shipped)* There was no back handling at all —
system back left the app from two screens deep. The root detail is a stack now,
and Study registers its own `BackHandler` below it (the last handler composed
wins), so back inside a unit lands on Study and back from a paper's questions
lands on the unit it was opened from.

**P0.6 — Setup moves into Settings.** ✅ *(shipped)* Off Study's top bar, into
Settings under "Semester".

**Exit:** counts agree across screens, no accidental completion, simple
questions answer in seconds, no synthetic rows in real lists — **and** a
deliberately long task becomes a durable job instead of a timeout. The latency
work is not done until both ends are covered.

**Status: both ends are covered.** ✅ Fast path (P0.1) and durable execution
(P0.1b) have both shipped and are tested; P0.1c makes the wait legible. What
remains unverified is the *device* half — the phone has not run against a Dell
carrying this code, because deployment is a Dell-side step (`scripts/deploy-dell.sh`)
and cannot be done from a build container.

---

### P1 — Today as a real command centre (days)

Today currently says "nothing scheduled" while showing a task below it. The arc
should summarise the **day**, not the timetable: next class, reviews due, tasks,
workout, next reminder, free minutes, urgent deadlines.

Also: stop making the user press "Build today's plan". Auto-build on first view
of a day that has no plan; keep an explicit "Rebuild" for when they want it. An
assistant that waits to be told to plan is doing the user's job backwards.

**Depends on:** P4's domain-neutral aggregation if Gym is to appear here. Build
the aggregator seam now, with Academic as its only provider, so Gym plugs in
rather than being special-cased later.

---

### P2 — Study finished (days)

Continues the 7.5 pass, which stopped after Study home.

- **Unit detail** as the real workspace: Overview · Materials · Practice ·
  Performance · Ask. This is where Library actually belongs — a global Library
  becomes secondary, for cross-unit search and bulk cleanup only.
- **Materials grouped by type** with status (processing / ready / failed) and a
  safe delete: overflow menu → archive → trash → restore. No instant destruction
  of an upload.
- **Generated practice papers become first-class saved artifacts** — unit,
  created date, questions, mark total, source materials, answer key, attempt
  history. Regenerating a fresh paper every time is not productivity.
- **Unit-scoped multi-select upload** (system picker, PDFs + images, no in-app
  camera per the standing decision). `addMaterialToSelectedUnit` already sends
  `course_id`; this is picker + honest status, not new plumbing.
- **The loop made visible:** upload → extract → verify → topic → study →
  practice → attempt → mark → weak areas → review.

**Server gap to close here:** a topic-weighting endpoint. `_paper_shares()`
computes exam frequency inside the planner and nothing can read it. Without it,
"what comes up most" cannot be answered honestly, and "what am I weak on"
(which *does* have an endpoint) must never be relabelled as if it were the same
thing.

---

### P3 — Device context (weeks) — *needs D1*

The work that makes Jarvis actually know the phone. Server-side machinery for
this already exists and has never had a producer.

**P3.1 — Location.** Foreground/background permission, raw lat/lon/accuracy/
speed with derived place labels kept alongside, not instead of. Batched upload,
not per-fix.

**P3.2 — Usage.** `UsageStatsManager`: foreground app, session durations, screen
on/off, unlocks, daily screen time. Sequences, not just current state.

**P3.3 — Notifications.** `NotificationListenerService`, persisted history,
retrieval tools (`get_recent_notifications`, `search_notifications`) — never the
whole database into a prompt.

**P3.4 — Activity timeline.** One `activity_events` table across sources
(usage, location, notification, chat, task, reminder, workout, system) so "what
was I doing yesterday?" is a query, not a conversational recollection. Tools:
`get_recent_activity`, `what_was_i_doing`, `summarize_day`.

**P3.5 — Health adapter.** `HealthDataProvider` abstraction with Health Connect
first. If Oraimo exposes nothing, it returns unavailable — cleanly, never
fabricated.

**Deferred to its own decision:** AccessibilityService (D1.3).

**This is also what finally feeds 7E.** The gates, the policy and River have
been waiting for a producer since Phase 7.

**Order within P3, from the N=1 research** (`docs/research/predictive-
assistant-n1.md`, cross-checked 2026-09-15). The prediction targets come online
on very different timelines, and the order below is the one where each stage
produces something usable before the next needs it.

*Stage 0 — collect, don't model (weeks 0–2).* P3.1–P3.3 collectors in the
battery-sustainable regime: geofences around HOME/CAMPUS/LIBRARY/HOSTEL/GYM
seeded from the timetable, Activity Recognition transitions, UsageStats events,
NotificationListener, coarse periodic location only for discovering a place
without a geofence. Batched hourly uploads via WorkManager on charging +
unmetered. Measure battery on the actual Tecno Spark 10 Pro against a
<10–15%/day target; if over, cut location sampling before anything else.
Nothing learned is trusted until there are ~10 clean behavioural days.

*Stage 1 — next-place and departure (weeks 2–5).* Order-1, then order-2,
time-of-day-conditioned transition counts over the place sequence with the
timetable as prior — a table, not a library. Must beat the
"most-frequent-place-for-this-slot" baseline before it is allowed to inform a
candidate. Departure time as a discrete-time hazard (`leave_within_15m` per
slot) through the existing River pipeline, in shadow, judged by the three
calibration gates. **Server half shipped 2026-09-15** (`app/learning/
mobility.py`, `mobility_tick`, `GET /learning/mobility`; see ROADMAP "P3
Stage 1") against synthetic sequences. Order-2 and the timetable prior on the
table wait for real data to show the order-1 table failing.

*Stage 2 — interruptibility (weeks 4–8).* Unlocks, app-switch rate,
notification latency, activity transitions → a shadow model; promoted to a
gate on *when* a surviving nudge is delivered, never on whether. Routine
mining stays unsupervised counts surfaced as confirmable rules; the LLM
phrases them and does nothing else.

*Stage 3 — adherence, last (weeks 6–12+).* Only after the automatic labeller
(place + app + screen fusion, spot-checked by a rare confirmation) exists.
The holdout is already in place (7E.1), so the labels it produces have a
control group from the first nudge.

**Thresholds that change the plan, written down now so they are not argued
later:**

- Next-place cannot beat the trivial baseline after 5 weeks → stop; the
  baseline *is* the model.
- Adherence never clears the calibration gate after 12 weeks → it stays a
  passive dashboard, not a nudger. That is an acceptable outcome.
- Any precision complaint about a nudge → lower `max_per_day` and raise
  `min_confidence` the same day. A missed nudge is cheap; an annoying one
  compounds.

---

### P4 — Domains, and Gym as the proof (weeks)

Jarvis stops being a school app.

**P4.1 — Domain-neutral audit.** Find and fix the places where the code assumes
Today means school: task, reminder, file, activity. Add `domain` (ACADEMIC /
GYM / SYSTEM / …) where it is missing.

**P4.2 — Domain registry.** A `DomainDefinition` contributing Today cards,
tools, navigation, summaries. Deliberately small — one user, no plugin
framework.

**P4.3 — Today aggregation** across domains, replacing the academic-specific
assembly.

**P4.4 — Gym models:** program → phase → workout template → exercise → session →
set. **Structured entities, not the program stored as prose for a model to
re-read.** Seed the 10-week PPL.

**P4.5 — `get_today_workout()`** on the fast path from P0.1.

**P4.6 — Today gym card**, then the session logging UI: tap, tap, weight/reps,
tap. Offline-first — the gym has bad signal and a lost set is unacceptable.

**P4.7 — Rest timer** surviving backgrounding.

**P4.8 — Deterministic progression.** Double progression in code, not model
judgement. The LLM may comment; it may not decide the next load.

**P4.9 — Recovery check-in** influencing recommendations, with the pain
boundary explicit: sharp pain, altered gait, radiating pain, numbness → stop or
modify, never "train through it".

**P4.10 — Task/reminder integration** reusing the existing engines. One
canonical session record; the task derives from it. No second alarm system.

**Acceptance:** Wednesday, Today shows "Legs + Core — Week 4"; tap → session
with prescribed sets and last week's numbers; log; rest timer; finish; task
completes; tomorrow "what did I do yesterday?" includes it; next Wednesday's
load comes from what was actually lifted. **No chat required.**

---

### P5 — Jarvis self-awareness (days)

`get_jarvis_version`, `get_recent_updates`, `get_system_health`,
`get_recent_errors`, `get_deployment_status`. Most of the data exists (7B's
`system_changes`, `deployments`, `capabilities`); `/self/state` now also reports
the live tool registry. This is mostly exposure, plus making the prompt actually
call it — Jarvis describing his own toolset from memory is the failure that
started this.

---

## 3. The remaining academic milestones

### M6 — Academic core B  *(the FYP — highest value)*

Ingestion → OCR escalation → question extraction → correction UI → **F1 eval**.
Partly built: extraction, classification and the verify endpoint exist; the
correction UI and the eval do not. P2 delivers much of the UI half.

The measured F1 against a hand-labelled set is the part that makes this a
project rather than a feature, and it is the part most likely to be skipped.

### M7 — FSRS review queue + time-blocker

`py-fsrs` with default params, feeding the review counts Today already shows.
The greedy time-blocker slots reviews into free windows the planner computes.

**Done (2026-09-19).** The queue half had been built with M6c (`study/fsrs.py`,
`/study/due`, scheduling on every attempt) but the planner only *counted*
`reviews_due`. Due reviews are now a candidate kind (`review`): one block per
unit, the earliest due date as its deadline — so it scores "due now" and then
"overdue by Nd" on the same six components as a task — and minutes estimated
per question (`review_minutes_each`) clamped to one sitting, so a hundred
overdue questions asks for one block rather than the day. Only verified
questions count. Weights version `p7-v2`. The block is what an if-then
intention is: *at 14:00, review COSC 451*. Not done, deliberately: reviews do
not yet split across days or pick which questions go in the block; the queue
order (`/study/due`) already does that when the block starts.

### Phase 8 — Hybrid retrieval (RRF)

Reciprocal-rank fusion over Postgres FTS + pgvector, across notes **and** past
papers, replacing the current single-mode search. The `tsv` and HNSW indexes
were built in the M3 migration and have been waiting since.

Scope: fuse, evaluate, and only then consider a reranker — ADR discipline says
no reranker until an eval justifies one.

**Blocked by nothing.** This is the most self-contained remaining milestone.

**Done (2026-09-19).** RRF over two rankings had existed since Phase 5, but
both rankings were computed in Python over *every* chunk in the corpus, and
the `tsv` GIN and IVFFlat indexes from the M3 migration were never read. Now
on Postgres the lexical candidates come from `plainto_tsquery` + `ts_rank_cd`
(stemmed: "indexes" finds "index") and the vector candidates from pgvector's
cosine operator, each capped at 30, plus every chunk of a document the
question names; only that union is fused and diversified, so a search no
longer grows with the library. On SQLite — the test database — every chunk is
a candidate and the same fusion ranks it.

Evaluated on the 40-case RAG benchmark with `--retrieval-only` (no model) on
a 30-paper / 134-chunk corpus, index candidates against the old full scan:
identical hit@6 before any other change (9/28 both), which is the property
that mattered. The low absolute number found a real bug at library size:
"named document" had meant *any filename token the other files lack*, and
with six units in the library every COSC file was "named" by any question
mentioning a unit. Named now means the question contains the file's whole
name, and a named file's pages rank first. 9 → 13 of 28. Of the 15 left, 10
expect documents this corpus does not hold (the old node's roadmap file and
two photos) and 5 ask about "this exam paper" without naming one — a
benchmark authoring gap its README already describes, not a retrieval one.
Every case that names its file hits. Not done: a reranker (the eval does not
justify one), and `service.hybrid_search` over notes and memories still scans
in Python — those tables are tiny and a single user's.

### Phase 9 — Topic ratings

Elo or Bayesian per topic, **gated on ≥100 verified attempts** — a gate the
server already enforces and returns honestly (`locked`, `verified_attempts`,
`needed`).

Genuinely blocked: it needs attempts, attempts need verified questions, verified
questions need the M6 correction UI. Building the rating maths before the data
exists produces a number with nothing behind it.

---

## 4. Order

```
P0  trust + speed          ── days      ← start here, unconditionally
P1  Today as command centre ── days
P2  Study finished          ── days
      ↓
M6  the FYP core            ── weeks    ← deadline lives here
M7  FSRS review queue
      ↓
P3  device context          ── weeks    ← needs ADR 0009
P4  domains + Gym           ── weeks
      ↓
P8  hybrid retrieval
P9  topic ratings           ── needs M6's data
P5  self-awareness          ── slot in anywhere; it is small
```

**Rationale.** P0–P2 are days and the app is untrustworthy without them —
everything built on an app the user doesn't believe is wasted. M6 has a
deadline and nothing else does. P3 unlocks the ambient assistant *and* finally
gives 7E data, but it is weeks and it needs a decision first. P4 is the
architecture that lets Jarvis outlive school. P8 is self-contained and can slide
earlier if retrieval quality starts hurting. P9 cannot move earlier than its
data.

---

## 5. Standing rules this plan does not change

- No LLM in the reminder firing path.
- The planner owns the clock. Its reasons are rendered verbatim.
- Analytics run only on `verified_by_user = true`, enforced in the query layer.
- The network refreshes local state; it is never required to render.
- Writes queue idempotently on a client event id.
- Silence is not evidence: an unreported block stays unknown, and telemetry
  suggesting a workout happened may **propose** logging it, never assert it.
- Deterministic first. If a feature can be done without the model, it must be.

---

## 6. Immediate next actions

1. ~~**P0 — trust and speed.**~~ **CLOSED.** Latency profiled, deterministic
   router landed, and execution lanes shipped (ADR 0009, migration
   `0027_command_jobs`). Deployed and verified on the host, not just merged.
2. ~~**P0.2–P0.6.**~~ Done and shipped in `0.1.23`.
3. ~~**P1 — Today builds its own plan.**~~ Done. `GET /planner/today` builds a
   day that has never had one; `get_plan` stays pure and `ensure_plan` is the
   one seam that writes. The button is now a quiet "Rebuild". **What remains of
   P1 is the arc itself** — summarising the *day* (workout, next reminder, free
   minutes) behind a domain-neutral aggregator, which is entangled with P4 and
   should wait for D3.
4. ~~**P2 — the server gap.**~~ Done: topic weighting is a tool and an endpoint,
   deliberately separate from weak-topics. **The rest of P2 is Android UI** —
   unit detail tabs, materials grouping with safe delete, practice papers as
   saved artifacts, multi-select upload. Days of client work, not server work.
5. ~~**P5 — self-awareness.**~~ Done. `get_jarvis_version`,
   `get_deployment_status`, `get_system_health`, `get_recent_errors`,
   `get_recent_updates`, and the prompt now names them. Fixed the reason it
   mattered: `capabilities` had **zero** live rows because the ingest script
   synced an empty registry, so `get_capability` could not confirm anything.
6. **Decide D1.** Drafted as **ADR 0012** (`docs/adr/0012-full-context-mode.md`,
   status *proposed*; 0009 was taken by execution lanes). It proposes: raw
   location and redacted notification content on the Dell under a `raw_local`
   mode gated by a `FULL_CONTEXT_MODE` flag, never in a Gemini prompt;
   AccessibilityService stays rejected. Accepting it is one PR that changes
   the boundary and its tests together. **Blocks P3.**
7. **Decide D3** (does Gym wait for M6?). **Blocks P4 and the rest of P1's arc.**

**Where that leaves things.** Every days-scale server phase is closed. What is
left is either weeks of work (P3, P4, M6–M9) or blocked on a decision that is
Brian's to make, not the agent's. M6 is the one with a deadline.
