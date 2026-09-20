<!-- Brian's brief of 2026-09-19, verbatim below the status block. This file
     is the order of operations now; ROADMAP_V4.md is history from here on. -->

## Status (kept current)

| Phase | Server | Android |
|---|---|---|
| 1 — switch on | `PROACTIVE_ENABLED=1` is the documented default (2026-09-19) | Today · Signals · Setup; chat tab, orb and "Ask about this block" removed, code dormant (2026-09-20) |
| 2 — write path | `POST/PATCH/DELETE /reminders`, idempotent on `event_id` (2026-09-19) | `JarvisApi` writes, outbox kinds, capture bar with the regex parser (7 tests) (2026-09-20) |
| 3a — battery | `CHARGE_NOW` / `UNUSUAL_DRAIN` / `UNPLUG` rules on the `device` source (2026-09-19) | Signals toggle → consent → 15-min worker publishes `device` features (2026-09-20) |
| 3b–3e | `LEAVE_FOR_CLASS` and `DISTRACTION_MINUTES` read what the phone now sends; 3d is quiet hours; `FINANCIAL_WARNING` is an action with **no rule yet** (weekly spend vs average, balance floor) | Wi-Fi → place table, location, usage by category, screen, notification listener with M-Pesa parsing (2026-09-20) |
| 4 — UI | `GET /learning/log` for "What Jarvis did", silences included (2026-09-19); `GET /questions/unverified` + `POST /questions/verify:batch` for the deck (2026-09-20) | Today: wake meter, brief, alerts, Did it / Not now with the why, reminders this week, the log with silences folded into one line per run (2026-09-20). Swipe-verify: the deck — swipe right keeps, left fixes, queued through the outbox; Study and Library unreachable (2026-09-20) |
| 5 — the one LLM job | `daily_briefs` + tick after 05:00 + `GET /brief/today` (2026-09-19); an empty day is written plainly, the model is not asked — the 1.7B invented deadlines from nothing on its first run | Today card: **not started** |
| learns / adapts / predicts | every approved nudge gets a shadow prediction; the response scores it; calibration gate unchanged (2026-09-19) | — |

**The day is never "fully open" while there is work (2026-09-20).** The planner
seeds its own tasks before it plans (`app/planner/seed.py`): one `verify` task per
unit with unconfirmed questions, sized to the backlog and retired when it is
cleared; one `revision` task per deadline inside 21 days, minutes by weight,
retired when the date passes. `ensure_plan` re-plans an empty day only when
seeding produced something. Brian's own tasks are never touched.

**The timetable is a file, not a form (2026-09-20).** `POST
/academics/timetable/import-pdf` reads the university's "Scheduled Timetable
Report" by geometry — PyMuPDF finds the ruled grid, the time header and the
day labels place every unit code — with a line reader as fallback. No model.
Units it names are created; a repeat import is a no-op; what it could not
place comes back as `unparsed`. Setup has the button. Built against a drawn
replica of the report (`tests/test_timetable_pdf.py`); the real PDF has not
been through it yet — when it fails on the real thing, that is a parser fix,
not a reason to type.

**Full Context Mode (ADR 0012) accepted 2026-09-20** — Brian: "stop limiting him". Every source permitted unless turned off, raw keys accepted, `location`/`wifi`/`wearable`/`calendar` added; the manifest declares every grant and Signals has "Allow everything". The strict boundary is the same code with `FULL_CONTEXT_MODE=0`.

**Brian's profile** (the ChatGPT-written JSON, kept at `C:/JarvisAI/profile/`, not in git) is in memory: 80 rows via `scripts/import_profile.py`, profile facts timeless, semester facts expiring 2027-01-01, each a stated claim with its source. The brief reads his communication preferences.

**The phone's feature names** (source `device`): `battery_pct`, `charging`,
`drain_pct_per_hour`, `plugged_full_minutes`; (source `screen`): `screen_on`;
(source `place`): `place`. Anything else is refused at the boundary.

**Android builds on the Dell now (2026-09-20).** JDK 17 and the SDK live in
`C:/JarvisAI/android`; `scripts/stage-android-release.sh` builds, signs with
the Dell's own key (`.signing/`, created 2026-09-20 — back it up) and stages
`docker/updates/`. The app on the phone was signed by the old node's key, so
the first install of a Dell-built APK is by hand from
`/app/update/latest.apk`; after that, over the air.

---

# Jarvis — ambient pivot

## Context

This is my personal academic/life assistant. Android (Kotlin/Compose) → Tailscale → Dell
OptiPlex 3060 → Docker → FastAPI → Postgres. Gemini is the cloud brain. One user: me.

The codebase is substantially complete and I am not rebuilding it. The problem is that the
useful parts were never switched on and the only way to interact with Jarvis was a chat tab
with ~30 second latency, which made him feel useless.

**The pivot: Jarvis stops being something I ask and becomes something that runs.**
No chat. Every LLM call moves to a scheduled background job. Every user-facing interaction
reads local data only, so the UI is instant regardless of model latency.

Read `CLAUDE.md`, `docs/JARVIS_SCHOOL_SPEC.md` and `ROADMAP.md` before starting.

## What already exists (do not rebuild)

- `server/app/learning/` — candidates, gates, policy, tick. Full proactive engine with
  quiet hours, cooldowns, confidence floors, holdout logging. `DO_NOTHING` is a logged action.
- `server/app/scheduling/` — APScheduler; reminder tick is deterministic, no LLM in the path.
- `server/app/models.py` — `Reminder` (rrule, tz, next_fire_at), `ReminderFire`, `Task`.
- `server/app/planner/`, `academics/`, `study/` — planner, timetable, deadlines, FSRS.
- `server/app/context/` — context bus with a closed `PLACES` vocabulary.
- Android: `TodayScreen.kt`, `SetupScreen.kt`, `TasksScreen.kt`, `notifications/`
  (ReminderScheduler, ReminderReceiver, BootReceiver, ReminderSyncWorker), Room + outbox.

Work in small, reviewable commits. Run `pytest` in `server/` after each server change.

---

## Phase 1 — switch on what's built

1. Set `proactive_enabled=True` in `.env.example` and document it in the runbook.
2. Delete the chat surface: remove the Jarvis tab from the bottom nav, the chat FAB from
   Today and Study, and the "Ask about this block" button in `TodayScreen.kt`. Leave
   `server/app/chat.py` and its tests in place — dormant, not deleted.
3. Bottom nav becomes **Today · Signals · Setup**. Study folds into Setup as a verification
   card until the question backlog is cleared.

## Phase 2 — close the write path (highest priority)

Right now nothing but the LLM can create a reminder. `JarvisApi.kt` only has
`GET reminders/window`. Fix that, because it is the last dependency on the chat tab.

1. `POST /reminders`, `PATCH /reminders/{id}`, `DELETE /reminders/{id}` — thin endpoints over
   the existing model, owner-scoped like `tasks_api.py`. Tests for each.
2. Add them to `JarvisApi.kt` and route through the existing outbox so they work offline.
3. **Unified capture bar**, persistent above the tab bar on every screen. One text field.
   Parse locally in Kotlin — pure regex, no network, no LLM, results shown as the user types:
   - unit code: `(?:cosc\s*)?(\d{3})` → COSC 451
   - time: `2pm`, `14:00`, `6.30pm`
   - day: `today`, `tonight`, `tomorrow`, weekday names, `dd/mm`
   - kind: contains cat|exam|assignment|due|submit|deadline|quiz → **Deadline**;
     else has a time or the word "remind" → **Reminder**; else → **Task**
   - Show the parse as chips under the field before commit. Enter or + saves.
   - `cat 451 friday 2pm` must become a deadline on COSC 451, Friday 14:00, in one line.
   Ambiguous input still saves — as a plain task, never as an error.

## Phase 3 — device sensors (deterministic rules, no model)

`docs/JARVIS_SCHOOL_SPEC.md` §10 says location is never collected. **Revise that section** —
this is a single-user self-instrumented system. Keep the closed `PLACES` vocabulary
(HOME/CAMPUS/LECTURE_HALL/LIBRARY/HOSTEL/GYM/TOWN/UNKNOWN); store categories, never coordinates.

Add a `Sensor` layer on Android publishing to the existing context bus. Every rule below is
plain Kotlin/Python — no LLM, no GPU.

**3a. Battery** (do this first — it is free and proves the loop end to end)
- `BroadcastReceiver` on `ACTION_BATTERY_CHANGED`, throttled; publish level, charging, drain %/hr.
- New candidate actions in `learning/gates.py`: `CHARGE_NOW`, `UNUSUAL_DRAIN`, `UNPLUG`.
- Rules: below 20% and not charging → CHARGE_NOW (mention the nearest known place if not at
  HOSTEL); today's drain rate > 2× the 7-day median → UNUSUAL_DRAIN; at 100% and still plugged
  in over an hour → UNPLUG.
- Escalate CHARGE_NOW when a timetable slot runs past the projected empty time.

**3b. Wi-Fi → place**
- Read SSID; map to a place through a user-editable table. New Setup section: "Places", each
  row a place category plus the network name, with an "add current network" button.
- Publish `place` to the context bus. This unblocks `LEAVE_FOR_CLASS`, which is already written.

**3c. UsageStats**
- `UsageStatsManager` foreground app + duration, with the permission request flow.
- Publish app category during planned blocks. Feeds the existing `DISTRACTION_MINUTES` logic
  in `candidates.py`, and lets a study app being open count as weak evidence a block happened —
  weak, never a substitute for the Did it button.

**3d. Sleep window**
- Charging + screen off + past 23:00 → treat as asleep, suppress everything until 07:00.

**3e. M-Pesa** (last, behind a toggle, default off)
- `NotificationListenerService` reading M-Pesa notifications only. Parse amount and balance,
  store totals, never message text.
- Wire the already-defined-and-unused `FINANCIAL_WARNING` action: weekly spend vs the user's own
  average; balance below a floor set in Setup.

Battery optimisation whitelist prompt during onboarding — Tecno kills background work
aggressively and geofences/receivers die silently without it.

## Phase 4 — the UI

Prototype: https://claude.ai/artifact/9ycfTw5Boit1NsCqUEek9R — match its structure, not its
CSS. Keep `JarvisColors`; coral stays reserved for live state only.

**Today**, in order:
1. *Wake meter* — "Jarvis is waking up, 40%", five tappable setup steps, hidden at 100%.
2. *Alerts* — device-care items, dismissible, dismissal logged as a signal.
3. *Now card* — one block, with the **why** ("CAT Friday, last opened eleven days ago"), and
   **Did it / Not now**. These buttons are the primary training signal — never remove them.
4. *Rest of today* — classes, reminders, deadlines, tasks in one list.
5. *What Jarvis did* — the recommendation log **including `DO_NOTHING` rows**, so a quiet day
   is visibly a decision rather than a crash.

**Signals** — sensor toggles with plain-language descriptions, and the places table.

**Setup** — units, timetable, deadlines, and the question-verification card. Add a fast
verification flow: one question per card, swipe right correct / left to fix, batch-approve by
document. 456 questions are unverified and blocking all analytics; clearing them must take
minutes, not hours.

## Phase 5 — the one LLM job

A single nightly job at 05:00: read tomorrow's timetable, deadlines, review queue and the last
7 days of logged blocks; write one short brief; store it. Today renders the stored text. If the
job fails, yesterday's brief stays and nothing else breaks. This is the only LLM call in the
product. It is allowed to take 30 seconds because nobody is waiting on it.

## Rules

- No LLM on any interactive path. If a screen waits on a model, the design is wrong.
- Every nudge traces to a row a deterministic layer produced. The planner owns the clock.
- Silence is the default; a nudge earns its way past the gates.
- Nothing here needs a GPU. It must all run well on the OptiPlex's UHD 630.

## Done when

I can add a deadline in one line without opening a form, get told to charge my phone before an
evening class, see why Jarvis chose what he chose, and go a whole day without opening the app —
and still trust that he was working.
