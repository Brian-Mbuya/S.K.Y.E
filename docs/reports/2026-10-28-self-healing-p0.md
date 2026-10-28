# Skye — 2026-10-28: self-healing P0, a failed check is "unknown", never "fine"

Written for ChatGPT's review of self-healing, autonomy and system control (Brian pasted it at 11:09). Follows
`2026-10-28-no-classes-wake-money.md`. Commit dd3622b, build 0.2.local.524.

## The review's claims, checked against the code

| Claim | In the code before this commit | Verdict |
| --- | --- | --- |
| Worker heartbeat: a failed read gives no finding | `runCatching { … }.getOrNull()` → `lastTickAt = null` → no WORKER finding | True |
| Outbox: a failed read looks empty | `.getOrDefault(emptyList())` | True |
| Database check: a failed check returns null | `dbCheck` → null → no finding | True |
| Free storage: a failed read returns null | `.getOrNull()` | True |
| Step permission: unreadable is not unknown | `stepsAllowed = null` not in `unknown` | True |
| Watch state: a failure reads as "never linked" | `watch = null` → `since == null` → "watch never linked" + RELINK | True |
| `run()` failure leaves no durable record | `onFailure { Log.w }` only | True |
| No battery-optimisation check | No such `HealthCheck` | True |
| Cache cleanup can take a staged update | Deleted everything in `cacheDir` older than 10 min, which holds `updates/` and the LiteRT engine's compiled cache | True, and the model cache too |
| (not in the review) Reminders: a failed read looks like "nothing due" | `upcoming` → `emptyList()` → 0 of 0 armed | Found here |

## What changed

1. **Three states for every probe** (`brain/Watchdog.kt`, `sensors/SelfHealing.gather`). A `probe(check) { … }` helper
   names every read that throws in `HealthFacts.unreadable`; `unknown` now also takes the step grant. `examine`
   makes no finding for an unknown WORKER, WATCH_LINK, SYNC, STORAGE or DATABASE, and `verify` and `cleared` never count an
   unknown check as fixed or gone.
2. **Unknown three runs in a row is a finding** ("Skye couldn't check this the last 3 times", for him), so not
   being able to look never stays silent.
3. **A health record outside the database** (`sensors/HealthRecord.kt`): a JSON file in `filesDir`, written whole
   (temp file and rename) at the start of every run before the event log is touched, and again when a run throws:
   time, trigger, ok or the error, failed runs in a row, findings, unknown streaks, recoveries tried. HOME's systems
   list reads it beside the event log: a self-check that failed twice in a row, or has not run for 3 h, shows as
   "Skye's self-check". The USB dump prints it before the context build, so it shows even when that build fails.
4. **A late worker says why** (`Watchdog.workerCause`): battery optimisation on, Android's restricted or rare standby
   group, or, when Skye is exempt and still stopped, "the phone's own power manager is the likely cause (unconfirmed)".
   HiOS has no public API for its own manager, so that cause is never claimed. With optimisation on, a second item
   says what to do (set battery use to Unrestricted). Optimisation alone, with the worker on time, is not nagged.
5. **Cache cleanup by allowlist** (`SelfHealing.freeCache`): only `cache/watch/` (the face, remade on demand) and
   stray `tmp*`/`*.tmp` files, nothing touched in ten minutes. `updates/` and the model engine's files are kept.

## Checked

- 967 JVM tests, 0 failures. New: `WatchdogTest` (unknown is never healthy, the three-run finding, the worker's cause, an
  unknown check never verified fixed) and `HealthRecordTest` (the record's problems and streaks, the cache sweep keeping
  a staged APK and a model cache).
- Alarm, task and sync recovery: the existing paths are unchanged and their tests pass (`AuditFixScenariosTest`,
  `OutboxTest`, `TaskMergeTest`, the backup alarm in `LocalReminders`). Now a failed reminder read is unknown
  (REMINDER_ALARMS) instead of "0 of 0 armed".

## Not yet checked

- On his phone: it was unplugged after the build. 0.2.local.524 is staged on the Dell and installs itself over the
  air (on charge, screen off). Owed: the `health` line in the dump, his battery-optimisation state and standby group.

## Next (P1, in the review's order)

Adaptive performance mode (interactive / low battery / thermal / charging), typed system controls (brightness, screen
timeout, Do Not Disturb, each behind its Android grant, with an audit log and a check that it took), and the
autonomy levels written down as policy. Brian's open question on no-class days (offers to accept, not fixed blocks)
still stands.
