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
| Behaviour learning (§9) | `brain/Behavior.kt` — `BehaviorAnalytics` | Getting-ready median, reminder answer rate, task completion rate, gym duration and completion, usual departure by day; shown under Settings → LEARNED with sample counts. |
| Travel (§10) | `brain/Travel.kt` — `TravelTimeEstimator`, `travel_history` | Trips read off the place log (last reading at A → first at B, ≤3 h). Median over the same day-of-week and hour (≥3), else the pair (≥2), else a default per pair; recent trips count double. |
| Tasks (§11) | `ui/HomeViewModel.kt` `completeTask` / `skipTask` | Tap = done; hold = skip with a one-tap reason (forgot / busy / too tired / already done / couldn't / didn't want to), kept as `TaskSkipped` with the reason, place and state. Skipped tasks stay skipped through the Dell's sync for 7 days. |
| Gym (§12) | `brain/Gym.kt` — `GymSession`, `workouts` table, `sensors/Routine.kt` `Workout.targets` | The day's list with sets × reps (seed or inferred by kind), done / skipped / current, Done and Skip on the current one, a session row with start, end, completed, skipped. |
| Money (§13) | `brain/Interventions.kt` budget half, `sensors/Money.kt` | Bands ON_COURSE → APPROACHING (80 %) → EXHAUSTED → OVER (by KSh X) as interventions, said when the band rises; the same line under the bar. One-offs stay excluded and visible. |
| Routine state (§14) | `brain/RoutineState.kt` — `RoutineEngine` | Optional only. The default `Routine` is empty/disabled; no lifestyle state is inferred from a seed. |
| Phone as sensor (§15) | `sensors/SensorWorker.kt`, `Sensors.kt`, `SensorStore.kt` | Unchanged toggles; the worker now resolves the place by rule, records candidates and trips, logs events, builds the context, decides, reconciles interventions, arms the next exact tick (`RoutineAlarms` + `ScheduleEngine.ticks`). |
| Watch (§16–17) | `watch/WatchProvider.kt` | `WatchProvider` (state, supports(action), show, vibrate), `WatchAction` list, `NoWatch`, `OraimoWatch` (mirrored notifications, nothing back). `AppContainer.watch`. |
| Storage (§19) | Room v8 | `events`, `travel_history`, `interventions`, `place_candidates`, `workouts` added. Destructive migration still (see `JarvisDatabase`). |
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

## Not done, deliberately

- Snooze 5/30, Skip and "Can't do it" on the alarm notification (three
  actions is the notification's limit; needs a chooser).
- Task patterns by time of day (needs created-at hours, which the Dell's
  task API does not send yet).
- A BLE `WatchProvider` for the Oraimo — the seam exists; the protocol does not.
- A user-facing routine editor — routine support is now intentionally empty until the owner supplies one.
- Uploading `JarvisContext.toJson()` to the Dell's `context_snapshots` — the
  boundary exists; the decisions carry their reasons meanwhile.
- Real Room migrations (still destructive, as before).
