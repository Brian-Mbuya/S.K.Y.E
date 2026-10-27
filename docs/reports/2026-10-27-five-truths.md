# Skye — 2026-10-27: device audit fixes and the five truths

Written for ChatGPT's review. Branch `fixes-2026-10-27`. Brian's phone: TECNO Spark 10 Pro (90 Hz). Server: FastAPI + Postgres in Docker on the Dell, P4 (qwen3 4B instruct) over Ollama.

## Why
1. A bot-driven device audit on the phone (adb, gfxinfo, monkey) found 29 issues (D1–D29), on top of a static audit (N1–N27).
2. ChatGPT's assessment set five truths as the bar:
   alarms are registered or have a verified fallback; a failed sync never discards data; a recovered install keeps learning *and* privacy choices; a moved activity has one time everywhere; a model or Dell outage never breaks basic phone behaviour.

## What changed, by truth

| Truth | Change | Where |
|---|---|---|
| Alarm registered or verified fallback | "Every day" wake alarms send all 7 days to the Clock app (it set a one-time alarm before) and keep the next ring as a Clock row Skye checks (N1). A Clock alarm Skye cannot confirm (hidden behind an earlier one) gets Skye's own back-up 2 min later, removed once confirmed (N23). | `capture/CaptureViewModel.kt`, `notifications/LocalReminders.kt` |
| Failed sync never discards data | Task sync merges instead of replacing: unsent creates, ticks and deletes keep the phone's state (N4). A payload the Dell keeps failing on (HTTP 500 or a sending bug) is set aside after 3 tries and dropped, recorded, after 24 h; it no longer blocks the queue (N5). Each domain is guarded against an empty/reset Dell: slots, CATs and Dell-made reminders are kept (N12). | `data/sync/TaskMerge.kt`, `data/sync/Outbox.kt`, `notifications/ReminderSyncWorker.kt` |
| Recovered install keeps learning and privacy | The phone keeps a daily copy of what it learned on the Dell (`PUT /phone-memory/{part}`): stated week, places, budgets, signal on/off choices, privacy/class-mode/voice settings, answers, lessons, labels, notes, 90 days of events (message events excluded). A fresh install takes it back once, never over something set since; defaults (signals on) apply only after that, so an "off" survives. | `data/sync/PhoneMemory.kt`, `server/app/phone_memory.py`, `sensors/SensorStore.kt` |
| Moved activity, one time | Moving a taken offer rewrites the pick, replaces its reminder (phone and Dell) and drops the plan overlay; moving the reminder from the bar moves the block (N3, D1). Reminders match the Dell's copy by client event id, not words, so one alarm rings (N13, D2). Take on a refreshed offer is never recorded as a decline (N11). | `brain/TakenMoves.kt`, `brain/DayOptimizer.kt`, `data/local/ReminderDao.kt`, `server/app/notifications/window.py` |
| Outage never breaks the phone | Tasks and CATs read from chats are written on the phone at once (N6). Money, next class, today and tasks are answered on the phone before the Dell is asked (D5). | `di/AppContainer.kt`, `ai/Direct.kt`, `ai/PhoneMind.kt` |

## Other fixes
- Bar: plain questions skip the on-phone model (it took 7–11 s on CPU just to say "question"); no model load while typing; command answers stay on screen; the keyboard closes with the answer; "test" is kept in a task's title when the line is a task.
- Skipping a class or event cancels it for that day (struck through with Undo) so HOME no longer shows it.
- Travel time defaults to the map's walking route (OSRM over OpenStreetMap) between his places, cached 60 days; his own trips still adjust it.
- Home is named automatically from where he stays overnight when the map has no name for the street.
- Today's brief at any hour (TODAY line, "brief" in the bar). Next class looks past today.
- Smoothness: one render at a time off the main thread, return-home sync at most once a minute, drawer icons uploaded ahead, clock on the minute, A–Z drawer, settings tiles current.
- Dell: nightly backups running; each dump and the signing key copied to a second disk; the P4 guardian restarts stopped or unhealthy Skye containers.

## Tests
- Android unit tests: 948 pass, 0 fail (local). New: `AuditFixScenariosTest` (made-up data per fix), `TaskMergeTest`, outbox failure cases.
- Server: new `test_phone_memory.py`, window `client_event_id` assertion; reminder and memory tests pass.
- CI: green on 2793b4f; this commit's run pending at writing.

## Driven on the phone (build 0.2.local.513, before this commit)
- Money question 0.35 s (was ~24 s); next class 0.27 s; "what's next" stays; "brief" works; forced restart re-arms the moved Gym once at its new time.
- Phone memory copy confirmed on the Dell.
- This commit's changes (skip, back-up alarm, CAT guard, routes, home naming, memory choices) are to be driven on the next build; see the follow-up report.

## Open
- 90 Hz re-measure after these changes.
- Automatic Windows sign-in on the Dell (needs Brian).
- From audit 2 still open: N2 (repeat file atomicity), N7/N8/N10, N14–N18, N24–N27.
