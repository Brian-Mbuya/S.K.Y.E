# Skye final-touch scenario audit — 2026-10-29

## Purpose and boundary

This is the final-week reliability plan for the current launcher product, not an OS build plan. The goal is to find cases where Skye could lose data, misread a commitment, give false reassurance, perform an action twice, miss a reminder, expose private data, or become slow enough that the user stops trusting it.

“Every possible scenario” is not a finite set. This audit covers the main failure classes and gives repeatable pass criteria so new failures can be added as regressions.

## Evidence snapshot

- Branch: fixes-2026-10-27
- Source commit reviewed: 976da06f1bdda8c0d0aa44049d0a3049468e6ebb
- Exact-commit GitHub CI run: 40902766306 — Android and server jobs completed successfully.
- CI runs Android assembleDebug, testDebugUnitTest, and assembleDebugAndroidTest. The device-test source is compiled in CI; it is not executed on Brian’s physical TECNO by that workflow.
- DaySimulationTest currently has ten named day profiles, with the real ContextEngine simulated every 15 minutes. These cover representative daily routines, stale weather, class timing, travel, gym, church, and study-place behaviour.
- The repository also has focused tests for DataRead, message interpretation, duplicate reminders, task corrections, sync/outbox, migrations, watchdog/self-healing, phone settings, and related behaviours.

A green CI run is useful evidence for this exact commit, not proof that every case below passed or that the latest build works on a physical device. This document was produced from repository/code/test inspection plus the reported CI status; no new physical-device run was performed by this audit.

## Findings to resolve before calling the launcher release-ready

### P0 — make the privacy and backup decision explicit

The current main manifest declares allowBackup=true. In the reviewed tree there is no fullBackupContent or dataExtractionRules XML. Skye handles message-derived records, location/place history, spending, tasks and health-related readings. Backup/restore behaviour therefore needs an explicit decision instead of relying on Android defaults.

Required action:
- Decide what may be backed up, what must remain device-only, and what the user can export intentionally.
- Add and review the appropriate backup/transfer rules for the app’s target Android versions; do not assume setting allowBackup=false alone has identical behaviour across every device-transfer path.
- Test backup/restore and a clean install, including whether private records unexpectedly reappear on another device.
- Document the choice and user-facing explanation. Do not silently remove a useful backup path without deciding how user data is preserved.

### P0 — extend DataRead beyond the primary commitments

ContextEngine has introduced DataRead states for core datasets such as classes, deadlines, reminders, tasks and accepted class changes, and carries an unreadable list into JarvisContext. That is a good improvement. However, other reads in the same context pipeline still fall back to empty lists or defaults after failures. Examples visible in the reviewed source include reads for skipped-task history, past accepted changes, proposed changes, change history, and multiple day inputs such as calendar events, judged blocks, workouts and screen readings.

An empty result can mean “there is genuinely nothing”; a failed read means “Skye does not know.” These are not interchangeable. The effect of each failure differs: losing a skipped-task record can make a skipped task reappear; losing change history can affect how a class notice is interpreted; losing calendar or workout history can change a plan or recommendation.

Required action:
- Classify each read as critical, optional, or recoverable from a known fresh cache.
- Use explicit Found / Stale / Unavailable handling for critical decision inputs. Preserve provenance and age when serving stale data.
- Define downstream behaviour for every Unavailable state: visible degraded status, no false “nothing due” claim, and no consequential action based on a false empty list.
- Add failure-injection tests for each critical read and at least one secondary read. Assert both the resulting context and its visible surface.
- Do not turn every optional sensor failure into a loud alert; only show relevant degradation and avoid alert fatigue.

### P1 — a missing or unreadable health record must not look like a clean bill of health

HealthRecord.read returns null when the file is missing or cannot be decoded, and HealthRecord.problems returns an empty list for a null record. A null may be expected on a brand-new install, but a corrupted record and “no prior run yet” are different states.

Required action:
- Distinguish never-created, valid, stale and unreadable health records.
- After the watchdog has run before, a file read/parse failure must be visible as UNKNOWN/DEGRADED rather than silently showing no problems.
- Test valid, absent, corrupt, truncated and stale records, plus a write failure. Recovery is not “fixed” until a later read verifies it.

### P1 — prove the unreadable context reaches the user safely

JarvisContext carries unreadable dataset names. Verify end-to-end that HOME, briefings, cards and relevant notifications do not present a partial context as complete. If reminders could not be read, for example, Skye must not report “no reminders” or “nothing due.” If class data could not be read, it must not confidently suggest the day is free.

Required action:
- Trace unreadable from DataRead → ContextEngine → decision/policy → surface.
- Assert that no-reminders/no-classes statements are suppressed or clearly qualified while those sources are unavailable.
- Keep essential already-armed alarms firing from their durable local records even while a new context build is degraded.

### P1 — audit Android permissions and update safety for Play Store distribution

The manifest declares sensitive or special-use capabilities, including accessibility, background location, usage access, notification access, exact alarms/full-screen intent, package installation/update, battery-optimisation exemption, calendar writes, system settings and Do Not Disturb controls. Some are legitimate Skye features, but a working local build is not proof that every permission is necessary, well explained or permitted in a public Play Store release.

Required action:
- Inventory every permission/service and map it to a concrete user-visible feature.
- Remove unused permissions; make each remaining grant purpose-specific, opt-in where required, and recoverable when revoked.
- Test denied-on-first-request, permanently denied, revoked later, settings page returning without a grant, and a grant disappearing after app restore/update.
- Review current Play policies before public distribution; do not claim compliance from manifest inspection alone.

### P1 — get current physical-device and performance evidence

The recorded physical TECNO pass in PHONE_SMOKE_TEST.md is from an older build. CI compiles Android instrumentation tests but does not run them on the actual phone. Measured 90 Hz frame times were still listed as owed in the latest review report.

Required action:
- Install only a build whose exact commit and version code are recorded.
- Run instrumentation tests on the TECNO, then the updated smoke checklist, including update-over-existing-install, reboot, Dell-off, offline, Doze, alarms, permissions, message intake and data persistence.
- Measure cold launch, tap/gesture p50/p95 latency, frame time/jank, model response latency, peak RAM, background CPU/battery, thermal behaviour and ANRs.
- Do not begin other-phone compatibility claims until the reference phone passes.

## Scenario matrix

For each row, record: device/build SHA, setup, injected failure or input, expected result, observed result, logs/screenshot, test type (unit, simulation, emulator, physical phone), and pass/fail. Any failure becomes a regression test.

### 1. Core context, storage and stale data

| Scenario | Expected invariant |
|---|---|
| No classes, tasks or reminders genuinely exist | Skye may say none only when each required data source was read successfully. |
| The classes, tasks, assessments or reminder DAO throws | Source becomes unavailable; no confident “free day” or “nothing due” claim. |
| Secondary context read throws (skip history, schedule-change history, proposals, calendar, workout or screen history) | Only dependent conclusions degrade; no silent change that can cause duplicate or incorrect actions. |
| Room is temporarily busy or a transaction is interrupted | No partial write; existing committed data survives and the next read tells the truth. |
| Database is corrupt or cannot be opened | Clear degraded status and safe recovery; never silently create an empty database over valuable data. |
| One record contains malformed JSON | The record is quarantined/skipped with a finding; unrelated records remain usable. |
| Sensor reading is stale, timestamp is in the future, or the clock changes | Stale/inconsistent readings are not used as current facts; timezone and age are explicit. |
| The health record is absent, truncated, unreadable or stale | “Never checked” and “could not check” are distinct from healthy. |
| Storage is nearly full or a write fails | User writes report failure; Skye does not say saved, learned or fixed without verification. |

### 2. Tasks, reminders and actions

| Scenario | Expected invariant |
|---|---|
| Create the same task twice by repeated taps or duplicate messages | One logical task or a clear confirmation of distinct tasks; no accidental duplicates. |
| Reschedule, complete, skip, undo, or delete a task | Correct final state survives refresh, context rebuild, reboot and sync. |
| A skipped task is followed by a Dell sync or older server copy | The accepted skip is not resurrected. |
| Create/reschedule/delete a reminder while offline | Local behaviour is clear; sync retry is idempotent and does not create a second alarm. |
| Same reminder is delivered twice, or receiver repeats after process restart | At most one user-visible delivery for the same firing event. |
| Snooze, dismiss, mark done, or let an alarm time pass | State changes once; the reminder is not unexpectedly rearmed or lost. |
| Reboot with reminders and wake alarms pending | Correct alarms are restored from durable data, with the exact-alarm permission state respected. |
| Reminder read fails but previously armed local alarm exists | Existing valid alarm is not cancelled merely because context is unavailable. |
| User says “stop”, “cancel”, “not today”, or corrects a prior action | Explicit correction overrides a weaker prediction; no repeated nudge for the rejected event. |
| A system setting request is outside range or permission is denied | No change occurs; Skye explains the missing grant or invalid value. |
| Skye attempts a recovery or setting change and it does not take | It says “attempted/failed,” not “fixed/done”; read-back verifies actual state. |

### 3. Messages and intent interpretation

| Scenario | Expected invariant |
|---|---|
| Same WhatsApp notice arrives twice or through a grouped notification | Deduplication leaves one logical event and records why the copy was ignored. |
| A listing uses “1–4pm”, am/pm, mixed formats, a short room code, or reversed details | Start and end, unit and room are parsed correctly or the message is held as uncertain. |
| A message says “no 1pm class,” “class moved,” “venue changed,” or “online meeting” | Cancellation, change, and group meeting are not confused with an ordinary class. |
| Class notice omits the unit code but prior conversation provides context | Skye uses only sufficiently recent, same-conversation evidence; otherwise asks instead of guessing. |
| Two messages conflict, arrive out of order, or contradict an accepted change | Newer evidence does not silently overwrite a confirmed correction; conflict is visible. |
| A sender forwards, quotes, replies to, or edits a previous message | Quoted text is not misattributed as a fresh instruction from the sender. |
| The message concerns a unit Brian does not take or has weak confidence | No personal reminder/action is created confidently from it. |
| Message is old, expired, or about next week rather than the next hour | Urgency follows the relevant time horizon; old messages are not replayed as urgent. |
| A notification is rolled up, marked deleted, or represents an incoming call | It is not treated as an ordinary message or duplicated. |
| Dell interpretation is disabled or unavailable | Unclear items remain clearly unconfirmed/unread; private message text is not sent to another service against the configured policy. |

### 4. Schedule, routines and planning

| Scenario | Expected invariant |
|---|---|
| Classes overlap or calendars contain a conflicting event | The clash is surfaced; Skye does not silently schedule flexible work over the commitment. |
| A class is skipped hours before it starts | It is removed from the active plan and generates no “leave now” for the skipped class. |
| Brian corrects “missed” to “I was there” or “it did not happen” | Attendance, costs and weekly summaries agree. |
| User states a location manually while GPS/Wi-Fi suggests another | Explicit correction has a bounded validity window and is not instantly overwritten by weak evidence. |
| Routine is changed or turned off | The next plan reflects it; default seeded routines do not keep reappearing unexpectedly. |
| No-class day, public holiday, or timetable break | Skye offers flexible choices instead of treating a stale fixed timetable as mandatory; holidays need a real source before being treated as facts. |
| Flexible work slips past its window, or class/gym runs over | Skye does not chase missed work into unsafe/late hours and explains why the plan changed. |
| Night is late, free morning is early, or the day changes at midnight | No inappropriate night/early wake prompts; the correct local date and next-day plan are used. |
| Prediction has too little evidence or has recently been wrong | It is labelled a guess or withheld; a prediction never becomes a confirmed place, schedule or fact. |
| Weather reading is stale or unavailable | No “raining now” claim from an old reading; clearly say unavailable when there is no fresh basis. |

### 5. Places, body, spending and personal signals

| Scenario | Expected invariant |
|---|---|
| GPS is inaccurate, location is denied, or the phone has been left behind | Place is unknown or qualified, not a confidently invented location. |
| A maps short link is opened offline or cannot resolve | Nothing is saved from a failed lookup; no fabricated pin. |
| The user corrects a named place or arrives briefly and leaves | Explicit correction wins; dwell/history thresholds avoid saving a passing visit as a stable place. |
| Health Connect/watch is unavailable or measurements are old | Missing data is not zero; stale heart rate/sleep/steps are not described as current. |
| Spend notification is duplicated, reversed, malformed or missing | One transaction is counted once; reversals net correctly; missing notification history is not zero spending. |
| Insufficient learning history, sparse measurements or unusual routine | Recommendations say there is not enough evidence; correlation is not presented as a cause. |

### 6. Network, Dell, model and AI resources

| Scenario | Expected invariant |
|---|---|
| No internet, Wi-Fi disabled, or flight mode | Core launcher, task storage and local alarms work; network-dependent features disclose that they cannot refresh. |
| Dell is off, Tailscale is unavailable, or server is down | Phone remains usable without waiting on the server; no repeated blocking calls or false “synced/up to date” claim. |
| Dell is slow, overloaded, unreachable midway through a response or reconnects | Requests time out safely; retries are bounded/idempotent; local state is preserved and sync resumes. |
| Model times out, outputs malformed JSON, or proposes an unknown command | Output is rejected; no partial or invalid action is executed. |
| Model is missing, cannot load, runs out of RAM, or GPU delegate is unsupported | Deterministic fallback works where possible; error is specific and does not loop or crash the launcher. |
| Model gives a confident but wrong interpretation | Risk/policy gate and confirmation rules still control side effects; the model cannot directly modify canonical state. |
| Many requests arrive together while user is gaming, navigating or using the launcher | One useful interactive request wins; duplicates are coalesced; background work defers without starving reminders or UI. |
| Phone is hot, battery is low, or charging state changes | Deferrable work pauses; essential reminders and writes continue; load drops instead of escalating thermal pressure. |
| AI service or model cache is cleared | Core state and staged app updates survive; only regenerable files are recreated. |
| Model inference runs repeatedly in idle/background | Measurable power/thermal budget is respected; no periodic inference without a useful trigger or explicit evaluation need. |

### 7. Android lifecycle, permissions and security

| Scenario | Expected invariant |
|---|---|
| Cold start, process death, swipe-away, force-stop and reboot | HOME comes up from local durable state; Android restrictions are explained accurately, not blamed on an unproven cause. |
| Doze, standby restriction, battery saver, low memory or thermal throttling | Essential alarms retain the strongest permitted path; nonessential jobs defer; worker health reports unknown/degraded rather than “fine.” |
| Location, notification access, accessibility, calendar, Health Connect, exact alarm, DND or modify-settings permission is revoked | Dependent feature degrades safely and asks only when needed; other features continue. |
| User chooses another default launcher or an app is installed/uninstalled/updated | Home-role status is accurate; app drawer updates without duplicates or a stale list. |
| Backup/restore, app update, rollback, downgrade attempt or migration across versions | Private-data rules are honoured; migrations preserve records; rollback does not corrupt the database. |
| Corrupted update, wrong branch/version, install denied or update interrupted | Existing working app remains usable; Skye never says the update succeeded until the installed version is verified. |
| Exported receiver/service is sent malformed or unauthorised input | Untrusted external input cannot trigger privileged commands or corrupt local records. |
| Logs, diagnostic dump or model context is inspected | Tokens/secrets and raw sensitive message, location, health or financial contents are not exposed unnecessarily. |
| New phone/OEM/API level with different launcher gestures and background restrictions | Compatibility is recorded as tested/untested by exact device and build; no universal claim from one device. |

### 8. Acceptance criteria for a release candidate

A release candidate is not “perfect”; it is eligible for a small closed beta only when all of these are true:

1. Exact source commit and version code are recorded, and CI is green for that commit.
2. No known P0/P1 data-integrity, false-healthy, duplicate-action, missed-reminder or privacy-policy issue remains unresolved.
3. Failure-injection tests prove unavailable data stays unavailable instead of becoming empty/zero/healthy.
4. Day simulations pass, including the existing ten profiles and new regressions from this audit.
5. Physical TECNO instrumentation and smoke tests pass on the exact build, including offline/Dell-down, reboot, Doze, migration, reminders, privacy grants and task changes.
6. Performance results are measured on-device, including warm/cold latency, p50/p95 UI responsiveness, background battery/thermal behaviour, model latency and ANRs.
7. The privacy/backup choice and Play Store permission review are documented.
8. Multi-phone testing starts only after the TECNO reference-device gate passes.

## Remaining Claude Code tokens: execute in this order

Do not use the last tokens to add another broad feature or start the OS. Use one small milestone at a time and keep the change set reviewable.

1. **Re-check first:** current branch, commit SHA, working tree, CI status, and whether the installed phone APK corresponds to that SHA.
2. **Write/fix regressions first:** DataRead failure injection for every critical context source; prove unreadable reaches the UI and cannot yield false “nothing due.” Add HealthRecord absent/corrupt/stale tests.
3. **Fix the smallest high-impact code paths:** eliminate silent empty fallbacks for decision-critical reads; preserve stale data only with age/provenance; expose precise degraded state. Keep optional sensors quiet when they do not affect a decision.
4. **Audit backup/permissions:** add a tested privacy/backup policy and permission-to-feature map. Avoid removing user data or permissions blindly.
5. **Run tests on the exact resulting commit:** Android unit tests, DaySimulationTest plus BrianSimulationTest/TonightSimulationTest/SimulationTest, assembleDebugAndroidTest, server lint/type/test suite, and existing CI. Fix any failure before moving on.
6. **Physical phone gate:** install over the existing app without uninstalling, record version/SHA, run the smoke test, and test reboot, offline/Dell-off, alarms, grants and persistence. Capture real performance evidence.
7. **Stop at evidence:** if the phone or permission audit is still owed, report it as owed and do not call Skye release-ready. No custom OS flashing or multi-phone compatibility claim yet.

The highest-value final touches are trust, data correctness, privacy, and measured performance—not visual polish or feature count.
