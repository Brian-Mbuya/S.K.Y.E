# Pre-LLM upgrade — the deterministic assistant (2026-09-21)

> Personal lifestyle seeds were removed after review. Jarvis no longer ships Brian-specific assumptions about gym, waking, meals, revision, bedtime, cleaning, laundry, gaming, AI experiments, movies/shows, or similar activities. Those become data only when explicitly entered or observed.

The brief: make the Android app behave like a proactive personal assistant
*before* any model is added, with rules, Android APIs, local storage, an event
history and context. This page records where each responsibility lives now,
what was built in the two increments (`99ecd85`, `20a8418` + follow-ups), and
what the acceptance list can and cannot claim yet. The v5 brief
(`docs/JARVIS_V5.md`) is still the scope; this is how the phone half of it
grew a spine.

## Where each responsibility lives (phone, `android/app/src/main/java/com/jarvis/app`)

| Responsibility | Component | Notes |
|---|---|---|
| Single source of truth (§1) | `brain/JarvisContext.kt`, `brain/ContextEngine.kt` | One value per tick: signals, commitments, routine, money, the class with its computed times, the interventions, the watch. `situation()` feeds the rules; `toJson()` is the model boundary (§22). Built by the worker with fresh readings and by the screen without. |
| Place (§2) | `brain/Places.kt` — `PlaceResolver` | Named Wi-Fi → named spot by the last fix → recent history (45 min) → unknown. A new Wi-Fi dwelt on ≥30 min becomes a `place_candidates` row; the home screen offers one-tap naming (Wi-Fi + the spot it was seen at) or "Not a place". A class within 90 min gets one fresh fix (`Sensors.freshLocation`). |
| Permissions (§3) | `ui/SettingsSheet.kt` `grants()` | Reads the OS on every resume: POST_NOTIFICATIONS, listener access, fine/background location, usage access, battery whitelist, exact alarms, full-screen intent. Feature toggles live separately in DataStore. "Allow everything" requests only what is missing. |
| Schedule / class states (§4) | `brain/Schedule.kt` — `ScheduleEngine`, `ClassEvent`, `ClassState` | prepare = leave − getting-ready; leave = start − travel − margin (10); travel from `TravelTimeEstimator`; getting-ready learned from PREPARE→TRAVELLING history (default 20). States: UPCOMING, PREPARE, LEAVE_NOW, TRAVELLING, ARRIVED, RUNNING_LATE, IN_CLASS, MISSED, SKIPPED, DONE. |
| Escalation (§5), one model everywhere (§7) | `brain/Interventions.kt` — `Intervention`, `InterventionEngine` | Levels 1 (get ready) → 2 (time to leave, urgent channel) → 3 (running late, urgent + ongoing) → 4 (nag every 10 min unanswered, classes only) → 5 (outcome). The screen's card, the alert, the notification and the watch render the same `title`/`body`. `InterventionNotifier` posts; `InterventionReceiver.respond` is the one place an answer is written. Rows in `interventions`. |
| Reminder states (§6) | `notifications/AlarmService.kt`, `LocalReminders.kt`, `brain/EventLog.kt` | Created, shown, opened, snoozed, dismissed, missed (rang out three times), cancelled — as events. Actions: Dismiss, Snooze 10. (Snooze 5/30, Skip, "Can't do it" not yet.) |
| Event store (§8) | `data/local/History.kt` `events`, `brain/EventLog.kt` | Place/Wi-Fi changes, left/arrived, screen on/off, charging start/stop, battery low, app opened, notification received (package only) / opened / dismissed, reminder lifecycle, task created/completed/skipped(+reason), class state, budget band, gym started/exercise/completed, intervention shown/answered, Jarvis spoke, place candidate/named. 120 days kept. |
| Behaviour learning (§9) | `brain/Behavior.kt` — `BehaviorAnalytics`; since 2026-09-24 also `brain/Forecasts.kt`, `brain/Outcomes.kt` (`ResponseModel`), `brain/Associations.kt`, `brain/Memory.kt` | Getting-ready median, reminder answer rate, task completion rate, gym duration and completion, usual departure by day; departure habits per unit, attendance records, the gym record, what lands by hour and attention, associations between his days; shown under Settings → LEARNED with sample counts. See `docs/INTELLIGENCE_SUBSTRATE.md`. |
| Travel (§10) | `brain/Travel.kt` — `TravelTimeEstimator`, `travel_history` | Trips read off the place log (last reading at A → first at B, ≤3 h). Median over the same day-of-week and hour (≥3), else the pair (≥2), else a default per pair; recent trips count double. |
| Tasks (§11) | `ui/HomeViewModel.kt` `completeTask` / `skipTask` | Tap = done; hold = skip with a one-tap reason (forgot / busy / too tired / already done / couldn't / didn't want to), kept as `TaskSkipped` with the reason, place and state. Skipped tasks stay skipped through the Dell's sync for 7 days. |
| Gym (§12) | `brain/Gym.kt` — `GymSession`, `workouts` table, `sensors/Routine.kt` `Workout.targets` | The day's list with sets × reps (seed or inferred by kind), done / skipped / current, Done and Skip on the current one, a session row with start, end, completed, skipped. |
| Money (§13) | `brain/Interventions.kt` budget half, `sensors/Money.kt` | Bands ON_COURSE → APPROACHING (80 %) → EXHAUSTED → OVER (by KSh X) as interventions, said when the band rises; the same line under the bar. One-offs stay excluded and visible. |
| Routine state (§14) | `brain/RoutineState.kt` — `RoutineEngine` | Optional only. The default `Routine` is empty/disabled; no lifestyle state is inferred from a seed. |
| Phone as sensor (§15) | `sensors/SensorWorker.kt`, `Sensors.kt`, `SensorStore.kt` | Unchanged toggles; the worker now resolves the place by rule, records candidates and trips, logs events, builds the context, decides, reconciles interventions, arms the next exact tick (`RoutineAlarms` + `ScheduleEngine.ticks`). |
| Watch (§16–17) | `watch/WatchProvider.kt`, `BleWatchProvider.kt`, `WatchBridge.kt`, `LinkPolicy.kt`, `WatchControls.kt`; `brain/WatchFusion.kt`, `WatchSampling.kt`, `WatchFace.kt` | The Oraimo over BLE (MoYoung) merged with Health Connect, each reading with its measured time; presence; buttons as Jarvis's by moment; sampling on demand; a face. Superseded the `NoWatch` / `OraimoWatch` seam of this round (2026-09-22/23). See `docs/JARVIS_ON_WATCH.md`. |
| Storage (§19) | Room v10 | `events`, `travel_history`, `interventions`, `place_candidates`, `workouts`; `schedule_changes` in v9; `schedule_changes.endTime` and `errands` in v10. **Kept from v9 on** by real migrations (`MIGRATION_9_10`, run by `MigrationTest` in CI and `DeviceMigrationTest` on the phone); only pre-9 databases and downgrades are wiped. |
| Attention and the interrupt (2026-09-24) | `brain/Attention.kt`, `brain/Policy.kt`, `brain/Delivery.kt` | One ACT / WAIT / SUPPRESS decision for interventions and nudges alike; a held intervention is owed. ADR 0013. |
| Self-healing (2026-09-24) | `brain/Watchdog.kt`, `sensors/SelfHealing.kt` | Missed worker, dead watch link, stuck outbox, unarmed alarms — bounded recovery, verified, escalated to SYSTEMS. |
| Commands (2026-09-24) | `capture/Commands.kt`, `capture/CommandRunner.kt` | "what's next", "timer 20", "open whatsapp", "take me home", "find my watch"… and the closed JSON form a model must use. |
| Rules that stay nudges | `sensors/LocalJarvis.kt` | Battery, unusual drain, screen break, the routine nags, the balance floor. Class and budget-pace rules moved out (no duplicate logic). |

## The Dell's part

Unchanged this round. It still serves the timetable, reminders window,
tasks, routine, finance summary and messages, and receives readings, context
events and the phone's decisions. Its class alarm (an hour before) is now a
*tick* on the phone — `ReminderReceiver` re-runs the worker instead of posting
a second text — so the notification can never disagree with the screen.

## Acceptance (§23) — what is proven and how

| # | Criterion | Status |
|---|---|---|
| 1–2 | Permissions shown from the OS after kill/reopen; no re-granting | By design (`grants()` reads the OS on resume; toggles are DataStore). Not device-verified this round. |
| 3–4 | New Wi-Fi + location → candidate; place updates automatically | `PlacesAndTravelTest`; worker path not device-verified. |
| 5 | App, notification, alarm agree on class state | One `Intervention`; `InterventionEngineTest`. |
| 6 | 13:00 class → calculated prepare/leave | `ScheduleEngineTest`: 12:05 / 12:25 / 12:50 at the defaults, 12:30 with learned trips. |
| 7 | Alarm with the app closed | `AlarmService` + `setAlarmClock` (previous round). |
| 8 | Urgent intervention escalates | `InterventionEngineTest` (1→2→3→4 nag). |
| 9 | Dismiss / snooze / complete change real state | `interventions.response`, task status + events. |
| 10 | Gym shows the real list when configured | `GymSession.lines`, the timeline row. |
| 11–13 | 80 % warning, 100 % intervention, over-by message | `InterventionEngineTest`. |
| 14–15 | Events with timestamps/outcomes; travel + task history persisted | `events`, `travel_history`, `workouts`. |
| 16 | Works with no LLM | Nothing here calls one. |
| 17 | No major redesign | Same type and colour; cards and buttons added. |
| 18 | No regressions | 97 JVM tests green; **device run still owed** — the screen, the candidate card, the gym buttons and the class notification have not been seen on the phone this round. |

## Round 7 (2026-09-21, evening) — what the phone showed, and what changed

- **Signals "closing" on every restart** was a stale-copy race in
  `SettingsSheetViewModel`: the init block read the state, waited on DataStore
  for the base URL and token, and wrote the old copy back over the toggle
  flows' emissions. Every write is now `_state.update { }`; the toggles never
  moved in DataStore.
- **"Wake me up tomorrow" at 09:00, mid-class:** a reminder with no clock
  time now fires from what Jarvis knows — the routine's wake time for "Wake
  up" (05:45 before a 07:00 class), the part of the day for "tonight" /
  "this afternoon" / "morning", and 09:00 otherwise unless a class is
  running then, in which case five minutes after it ends
  (`CaptureViewModel.fireAt`, `CaptureTimingTest`).
- **Guidance from the data** (`brain/Guidance.kt`): the card for Sleep /
  Wind down says why the wake time is what it is, how much sleep that
  leaves, and whether the phone will last the night; the gym card says the
  day and the usual duration; breakfast says when to leave. The JARVIS line
  is the day's tally (classes made / missed, gym done, spend against budget,
  what was said) or, until anything has happened, the plan.
- **Settings folded**: one line per group with a summary in the header,
  signals open by default, the paragraphs cut to a sentence, only the
  *missing* grants listed.
- **A typical student's term** on the Dell: `scripts/seed_student_term.py`
  (assignment 1 / CAT 1 / CAT 2 / exam per unit, the project's three
  documents, six tasks, four reminders; `--purge` removes them) — so AHEAD
  and TODAY have more than the timetable. Lunch joined the routine.

## Simulating the phone (2026-09-21, late)

`scripts/sim.sh` runs Jarvis on a headless Android emulator on the Dell —
a Pixel 6 image, hardware-accelerated, ~60 s to boot — connected to the
Dell's own server over the host port, so it syncs the real timetable,
tasks and reminders. The debug build carries a back door (`SimReceiver`,
`src/debug` only) that a line of adb drives; the release build has none.

    bash scripts/sim.sh boot; bash scripts/sim.sh install; bash scripts/sim.sh connect
    bash scripts/sim.sh place HOME; bash scripts/sim.sh battery 19 off
    bash scripts/sim.sh time 2026-09-22 06:06; bash scripts/sim.sh tick; bash scripts/sim.sh shot

`tick` runs the sensor worker and prints its verdict ("PREPARING ·
CLASS:LEAVE_NOW"); `shot` writes a PNG to `.sim/`; the notification shade
is readable with `adb shell dumpsys notification`. The clock, the place
(the emulator's Wi-Fi is "AndroidWifi"; name it), the battery, the screen
and a location fix are all one line each. What it cannot fake: a Tecno
killing background work, a real trip, the Oraimo.

First session's catch, all fixed the same hour: two identical charge
cards (a nag's repeats each drew one; now one per rule), "leave by 06:40"
on the card for tomorrow's class against the engine's 06:25 (the flat lead
is gone; `ScheduleEngine.leaveAt` serves any class), a screen that waited
up to 30 s to notice the worker's verdict (`AppContainer.ticks`), and a
leave time printed twice on the card.

## The body (2026-09-22) — a day planned around the classes, from what he states

Brian's ask: "make Jarvis from Iron Man before the P4 comes in — the body";
help in every aspect of a student's life, planned around the classes.
Built on the rule from the night before (nothing assumed; observe →
record → learn), so the body plans only from three sources: the timetable
(fact), what he **states** once, and what the phone **observes**.

- **HOW I LIVE** (Settings): the routine as he states it — up at, sleep
  hours, bed by, wind-down; gym days, start, minutes, and the split as
  plain lines ("Push: bench press 4x8, …" / "Mon push, Thu push"); revision
  minutes a day; meals if he wants them planned; chores one per line
  ("Laundry, every 7 days, Sat, 90 min"). A blank field is unknown.
  `RoutineForm` parses and formats; `Routine.toJson()` round-trips; "Forget
  it all" empties it. Nothing is planned until something is saved.
- **The planner** (`RoutinePlanner.day`): classes first; the gym in its
  stated window or after the first class; revision in the longest free
  window, **named for the nearest assessment** ("Revision — COSC 451 (CAT 1
  in 12 days)"); chores on their day in the first free hour after nine,
  skipped while recently done (`ChoreDone` events); wind-down and sleep
  from the stated hours and tomorrow's first class.
- **Messages that change the timetable** (`brain/ClassChanges.kt`): a
  WhatsApp/SMS/Telegram notification naming a unit the phone knows with
  "no class / cancelled / moved to 2pm / in SRP B01A / make-up on Saturday
  / CAT on Wednesday" becomes a *proposal* — a card and a notification
  with Accept / Ignore. Accepted, it bends that day only
  (`ClassChanges.apply`): the class disappears, moves, changes room, or an
  extra one appears, and the plan re-lays itself around it. Only the one
  sentence that said so is kept. `schedule_changes` table (Room v9).
- **The morning brief** (`InterventionEngine.forBrief`, `Guidance.brief`):
  one notification when he is up — at the stated wake, else 45 minutes
  before the first leave, else seven — with the classes and their leave
  times, the stated routine around them, today's reminders, the budget.
- **Simulated end to end** (`scripts/sim.sh`): a stated routine → the day
  laid out (gym after COSC 472, revision for the assignment due in six
  days); a message "COSC 435 tomorrow moved to 10am" → card → Accept →
  TOMORROW shows 435 at 10:00 with revision re-planned.

Not in the body yet: a stated routine synced to the Dell (it lives on the
phone); the watch as a control surface (the seam names the Max 5, the BLE
side is empty); cleaning/laundry beyond chores as blocks; sleep from
observed screen-off times rather than stated hours.

## The hardening pass (2026-09-28): the last deterministic pass before a model

The brief was: make the deterministic Jarvis complete, reliable and testable, and ready for a
model to plug into, without adding one. It came in on the day WhatsApp misreads nearly cost
Brian his classes. What was built, and where:

| Responsibility | Component | Notes |
|---|---|---|
| Message → consequence | `brain/Consequence.kt`, `ClassChangeIntake.kt` | Relevance (unrelated / informational / potentially relevant / changes a commitment) × horizon (over / now / soon / today / tomorrow / later) → urgency. Confidence and urgency are separate: an unsure change to a class in 20 minutes is still URGENT, and says "Unconfirmed:". Intake outcomes: new, duplicate, supersedes, contradicts accepted, restates, over, not his. Each one is logged with its reason. |
| Reading WhatsApp | `brain/MessageText.kt`, `ClassListing.kt`, `ClassChanges.kt`, `MessageIntel.kt`, `MessageReader.kt` | Glued text is split. A time range keeps its start *and* end (the 28 Sep bug read "1-4pm" as a 16:00 start). One-letter rooms (S303) are read. "No 1pm class" is a cancellation. A group-work chat's meeting is not an online class. The unit is read from earlier messages in the same chat. Odd senders ("↳", "mentioned everyone") are not people. |
| Timetable integrity | `ContextEngine`, `HomeViewModel` | Skip any class, including one hours away: the skip is read from the event log. Clashes show as a pill. Supersession, not duplication. Correcting a record: "I was there", "It didn't happen". "Where are you?" holds for 90 minutes. |
| His week | `sensors/Routine.kt` (`WeeklyBlock`, `gymOpen`), `RoutineSeeds`, `brain/WeeklyHabits.kt` | Church Sunday 10–13, Rotaract Wednesday 19–21, and gym Saturday 9–13 are seeded **once, from what he said** (and only when his routine is on), and editable under EVERY WEEK. After ≥4 weeks with ≥15 min of drift, his real arrivals become a proposal. |
| Places and errands | `brain/MapLinks.kt`, `places/SharePlaceActivity.kt`, `brain/Errands.kt` | Name a place where he stands, or share it from Google Maps. Errands can be tied to a place ("buy bread in town") or a window ("by Friday", "this weekend", "between 2 and 4pm"). A place errand is one push and a HERE row, never a card as well. |
| Consequences | `brain/Costs.kt` | What sleep, classes, gym, revision and the phone are costing him, each with its basis, and only on enough data. The hours he should sleep, and "in bed by" for tonight. |
| The seam | `reasoning/` | ContextProvider, MemoryProvider, ReasoningProvider, ToolRegistry, ActionExecutor, and the closed decision contract. Tested with a fake provider (`SeamTest`). See `architecture.md`. |
| Privacy | `reasoning/Exposure.kt`, `PrivacySettings.kt` | Every `toJson()` field has an exposure tier. A leak refuses the whole view. Whether the Dell reads unclear messages is his switch. |
| Honest self-healing | `brain/Watchdog.kt`, `sensors/SelfHealing.kt` | Detect → bounded attempts → verify on the next run → escalate. An attempt is never reported as a fix. A stale update check is caught. |
| Observability | `brain/Explain.kt`, Settings → WHY | What he thought, why he spoke or held back, what he predicted and how it went, what he changed. Read off the log, never made up afterwards. |
| Learning loop | `brain/PredictionLedger.kt` | Attendance joins departure, arrival, place and activity as forecasts judged against what happened. Every learned value's source, samples, window, confidence and fallback is in `HARDENING_AUDIT.md`. |

**Proven on:**
- 476 unit tests in CI (JVM and Robolectric, the migration test among them);
- CI's build;
- the device tests compiling in CI.

**Not proven on:** the phone. `PHONE_SMOKE_TEST.md` § v9 is the list.

## Not done, deliberately

- Snooze 5/30, Skip and "Can't do it" on the alarm notification (three
  actions is the notification's limit; needs a chooser).
- Task patterns by time of day (needs created-at hours, which the Dell's
  task API does not send yet).
- A BLE `WatchProvider` for the Oraimo — the seam exists; the protocol does not.
- A user-facing routine editor — routine support is now intentionally empty until the owner supplies one.
- Uploading `JarvisContext.toJson()` to the Dell's `context_snapshots` — the
  boundary exists; the decisions carry their reasons meanwhile.
- ~~Real Room migrations~~: done in v10 (2026-09-28).
