<!-- Brian's brief of 2026-09-20, verbatim below the status block. This file
     is the order of operations now; docs/AMBIENT_PIVOT.md and ROADMAP_V4.md
     are history from here on. -->

## Status (kept current)

| Phase | Server | Android |
|---|---|---|
| 1 — strip | chat, conversations, ingest, questions, retrieval, planner, study, the brief and the tool-approval loop are **unmounted** (modules and migrations stay, dormant); study-derived candidates gone; the brief tick is not scheduled; 912 tests green (2026-09-20) | Chat, Study, Verify, Library, Tasks, Setup, Signals, the overlay and the old Today are deleted; no bottom navigation; `JarvisApi` and the DTOs trimmed to the v5 surface; 46 JVM tests green (2026-09-20) |
| 2 — capture | `POST/PATCH/DELETE /reminders` already existed (2026-09-19) | capture bar + regex parser already on the phone (2026-09-20); routed through the outbox |
| 3 — signals | `asleep` gate (charging + screen off + past 23:00); `TAKE_A_BREAK` from `screen_on_minutes` ≥ 120; `FINANCIAL_WARNING` from weekly `out` totals vs the median of earlier weeks and a KSh 200 balance floor; `CHARGE_NOW` names the nearest socket the phone has charged at; three dismissals disable a rule (2026-09-20). §10 of the school spec was revised 2026-09-19 | Four signals — Battery, Place, Screen, M-Pesa — each a toggle; `screen_on_minutes` from the usage event log; the listener is M-Pesa-only and publishes totals, never text; **no location sensor** (the place is the category, never a coordinate); the battery-optimisation whitelist is asked for once on first open (2026-09-20) |
| 4 — the screen | `/self/state.served_routes` for the phone's server check; `/learning/stats` carries quiet hours (2026-09-20) | `HomeScreen`: the next thing as a card (`Headlines.nextUp` — label, countdown, title, place, consequence; coral only while live) → alerts (dismiss ×3 = `stop_this`) → TODAY as a timeline (the gym row opens into the day's exercise checklist, ticks kept per day on the phone; tasks tick through the outbox) → TOMORROW (classes, reminders, deadlines, gym, revision; "up at 05:45" in the header) → AHEAD (deadlines and reminders inside two weeks, nothing else) → money → messages → one Jarvis line; 20 `Headlines` tests; `SettingsSheet`: signals + grants, places, timetable + PDF import, routine, budgets, alarms, quiet hours, connection, app (2026-09-20) |
| 5 — timetable import | the real Chuka report (31 Aug 2026) is the fixture, `server/tests/fixtures/chuka_timetable_2026s1.pdf`, and `test_the_real_chuka_report_reads_exactly` pins all six classes with venue and lecturer: the day is a section header above each block, the first column is the venue, the cell is "CODE / Lecturer"; the line reader never inherits a stale slot (2026-09-20) | Setup's import button moves into the settings sheet |
| 6 — patterns | not started; `scripts/seed_v5_history.py` writes 14 days of marked, purgeable history so the "usual" baselines exist today (2026-09-20) | — |
| 7 — watch | not started (needs two weeks of v5) | — |

**Brian's revisions of 2026-09-20 (evening), after the first day on v5:**

- **Coordinates are back.** "Use actual coordinates." The `Location` signal
  publishes the OS's last fix (ADR 0012 already permits it); a place can be
  named from a spot on the map (150 m) as well as from a Wi-Fi name. §3's
  "categories not coordinates" is withdrawn by the owner.
- **Delivery never waits on Firebase.** No device ever registered an FCM
  token, so every decision was "delivered" to nobody. The sensor worker now
  asks `POST /learning/evaluate` right after publishing and raises the answer
  on the phone; with the Dell unreachable, a battery under 20/10/5 % is warned
  about by the phone itself.
- **A dying phone is urgent.** CHARGE_NOW at ≤10 % skips quiet hours, the
  cooldowns and the daily cap (not an explicit stop) — the 90-minute cooldown a
  money warning set is how a 2 % battery went unmentioned.
- **Reminders ring.** A reminder he typed is an alarm: `setAlarmClock`, the
  alarm sound on loop, a full-screen page over the lock screen, Dismiss / Snooze.
- **M-Pesa is the ledger.** Every message shape — send, receive, pay bill, buy
  goods, withdraw, deposit, airtime, M-Shwari, reversal, **Fuliza** — parsed to
  a transaction idempotent on its code; the SMS inbox is read back six months
  on first enable and daily. `GET /finance/summary`; the balance rule uses
  balance − Fuliza outstanding; a MONEY section on the screen.
- **Messages are read.** WhatsApp/SMS/Telegram notifications go up behind the
  `Messages` signal; `app/messages/triage.py` scores them by rule (deadline
  words, class groups, unit codes, times); `GET /messages/important`; a
  MESSAGES section where one tap types the deadline into the capture bar. No
  GPU: rules only. A model pass over the ambiguous remainder is a later
  background job for the P4.
- **Timetable:** the real cell prints the lecturer above the room; venue and
  lecturer are now told apart by shape, footer text is dropped, and a repeat
  import is a no-op even over old duplicates. The real PDF is still owed as a
  fixture.

**Brian's second round (2026-09-20, 18:47), after the first evening on it:**

- **Jarvis runs on the phone.** No rule needs a GPU, so the phone decides:
  `sensors/LocalJarvis.kt` is the same candidates and gates as
  `app/learning` — battery (urgent under 10 %), unusual drain against the
  phone's own week of readings, leave-for-class, screen, money — over Room
  (readings, ledger, decision log). Decisions are raised there and synced to
  the Dell (`POST /learning/decisions:batch`, `policy_version = phone-v1`),
  which is the record; its own tick is off (`PROACTIVE_ENABLED=0`).
- **Budgets.** KSh 150 a day, KSh 1,000 a week, editable in the sheet. The
  MONEY section is two budget bars (green / amber "at this rate" / red over)
  plus the position after Fuliza; a large one-off (≥ 10 days' budget — fees,
  a Sacco withdrawal) is named, not counted. The balance regex now reads
  "Your M-PESA balance is 463.03." — the Fuliza repayment shape.
- **Sounds.** Jarvis's notifications use a synthesised chime
  (`res/raw/jarvis_chime.wav`); an urgent one takes the screen with it. A
  reminder rings with the ringtone chosen in the sheet, on loop, over the
  lock screen. Channel ids are `_v2` because a channel's sound is fixed at birth.
- **The headline says what.** "Reminder at 06:30 — “wake up”." rather than
  "Reminder: Today."; UPCOMING lists the next six commitments across the
  week; TODAY is what is left of today plus the tasks; the kicker carries
  the battery.

**Round 3 (2026-09-20, 19:00): the routine, and the good kind of nagging.**

- GPT's `server/profile/brian-routine-seed.json` + `scripts/seed_brian_routine.py`
  are in. The script now writes **the routine only** by default; its
  semester/timetable is behind `--timetable` because its Wednesday disagrees
  with the PDF-verified order (it has 435/464/428; the DB has 428/435/464 —
  Brian to confirm). `GET /academics/routine` serves it back; the phone keeps
  a built-in copy of the same routine until then.
- `sensors/Routine.kt` lays the day out by rule: wake target 06:30, earlier
  for a 07:00 class (05:45) or the early gym (05:40); gym at 06:00 unless the
  first class is within 90 min of its end, then after that class, else
  skipped and said so; breakfast after the gym or 45 min after waking, before
  the first class; supper 17:30 or 15 min after a class that runs past it;
  revision in the longest free window (09–21, ≤2 h); wind-down 21:30; bedtime
  23:00 or earlier so tomorrow's wake leaves 7.5 h. Shown as hollow diamonds in
  TODAY and in the headline.
- **Nags** (`Candidate.repeatMinutes`; toggle "Nag me" in the sheet): CHARGE_NOW
  every 30 min (15 under 10 %) until charging; SLEEP_NOW every 15 min while the
  screen is lit past bedtime (urgent after 45 min, mentions the charger);
  WAKE_UP rings with the ringtone 20 min past the wake time if the phone has
  been untouched for 4 h, every 10 min until he taps "I'm up"; CHARGE_OVERNIGHT
  once from wind-down under 70 %; WIND_DOWN once. A nag ignores quiet hours
  and the cooldowns; dismissing one is "not now", never "stop". Exact
  AlarmManager wake-ups (`RoutineAlarms`) hit bedtime and the repeats to the
  minute; WorkManager's 15 min is the floor.

**Round 4 (2026-09-20, 20:34): "you are being vague again".** The headline
states the next commitment as a fact — "Wind down at 21:30." / "Tomorrow:
COSC 434 at 13:00." — and the consequence names where, when to leave, and
the next two things that day. TODAY first; UPCOMING grouped under TOMORROW /
WEDNESDAY, tomorrow in full. The class/deadline alarms the Dell arms are
notifications, never rows; a reminder's title is his own words; the class
alarm fires an hour before (was ten minutes); the 06:30 "Today" brief
reminder is gone. The gym is the split — Push Mon/Thu, Pull Tue/Fri, Legs +
Core Wed/Sat, Sunday rest — with the exercises on the row, still moving
after a 07:00 class. Deployed `384e2d2`; APK 0.1.184.

**Round 8 (2026-09-22): the body.** Nothing assumed, everything he states
planned around the classes: a HOW I LIVE form (sleep, gym + split,
revision, meals, chores), revision named for the nearest CAT, chores in
free hours, a morning brief, and WhatsApp/SMS messages that change the
timetable ("435 moved to 10am") read into Accept/Ignore proposals that bend
that day. Verified on the emulator (`scripts/sim.sh`). 92 JVM tests.

**Round 7 (2026-09-21, evening): the phone's verdict.** Toggles that
"closed" on restart (a stale-copy race in the settings view model, fixed),
"wake me up tomorrow" landing at 09:00 in a class (no-time reminders now
fire from the routine and the timetable), guidance from the data on the
card and a day tally under JARVIS, the settings sheet folded to a line per
group, lunch in the routine, and a typical student's term seeded on the
Dell (`scripts/seed_student_term.py`). 102 JVM tests; APK 0.1.192.

**Round 7 (2026-09-21): remove speculative lifestyle data.** The Brian-specific routine seed and synthetic v5 history seed are removed. The phone no longer imports the old routine automatically, the empty routine has no wake/gym/meals/revision/bedtime defaults, and routine behaviour is opt-in rather than inferred from old stated habits. Existing synthetic server rows can be purged once with `scripts/purge_personal_seed_data.py`. The timetable remains an explicit commitment/fact.

**Round 6 (2026-09-21): the alarm clock, then the deterministic spine.**
A reminder rings from a foreground service (wake lock, volume floor, ten
minutes, auto-snooze ×3), is armed on the phone the moment it is typed, and
can be taken back by holding it or typing "remove the 16:40 reminder". Then
the pre-LLM upgrade — `docs/PRE_LLM_UPGRADE.md` is the map: one
`JarvisContext` everything renders from, an event store, class states with
prepare / leave times from his own travel medians, interventions that
escalate and stop, budget bands, the workout with sets × reps and a session
record, place candidates named in one tap, task skip reasons, a routine
state, the watch seam. 97 JVM tests; APK 0.1.190.

**Round 5 (2026-09-20, evening): the real PDF, COSC 473, and a friendlier
screen.** The Directorate's own timetable report is now the parser fixture
and reads exactly (six classes, venue column, lecturer in the cell). Brian
takes **COSC 473 E-commerce**, not COSC 428 — 428's course and Wednesday
10:00 slot are soft-deleted on the Dell, 473 and COSC 482 (project) added,
the seed JSON corrected to match. The screen was redrawn in the spirit of
the mock he sent but in Jarvis's own type and colour: a "NEXT UP" card with
a countdown ("in 34 min", "at 13:00", "tomorrow 13:00") and the consequence
under it, coral only while something is live; TODAY as a timeline on one
spine, where the gym row opens into that day's exercise checklist (Push /
Pull / Legs + Core, ticks kept per date in DataStore, nobody told); TOMORROW
with "up at 05:45" in its header; AHEAD holds only deadlines and reminders
inside two weeks — Friday's class is the timetable, not news, and is not on
the screen. Breakfast, wind-down and sleep are shown for today only; they
are said when they come, not the night before.

**Round 19 (2026-09-23, night) — "it's not connecting to the watch when the oraimo app
says it's connected", "let's just make Jarvis a launcher", "start replacing the watch's
OS with Jarvis".** The watch link died with every Bluetooth off/on and never came back
(fixed; link log in Settings and the snapshot). **Jarvis is a launcher**
(`launcher/LauncherActivity`, HOME intent; chosen and undone in Android's Home-app
setting): the same screen over his wallpaper, a dock of his five most-used apps (or
pinned ones), a drawer ranked by use that folds away what he has not opened in three
weeks and hides what he tells it to; a search that matches no app becomes a line for
Jarvis. The watch: its menu cannot be trimmed over MoYoung (CMD 37 unanswered — probed
from the Dell); Jarvis now sets the settings it does answer (DND, sit-too-long buzz,
raise-to-wake); the menu and face go through JieLi RCSP next (docs/JARVIS_ON_WATCH.md).

**Round 18 (2026-09-23 evening), Brian's screenshots from the afternoon — "the
location keeps changing in the same place", "the rotaract update wasn't
detected", "the watch reminded me of the 4 pm class … 3 mins to 4", "Silvia was
confirming the class not asking a question", "a week starts on Sunday", "strip
the UI … futuristic techy minimal … an extension of the apps' UI", and "I want
Jarvis to be a big part of my life without even noticing it".** Read off the
phone's own snapshot and the Dell's rows before a line was changed:

- **The late class alert:** being in the library counted as having *arrived* at
  the class (a silent state), so "get ready" and "leave now" never came; and a
  13:00–16:00 written off as missed held the stage until 16:00. Now the room is
  its own place — `brain/VenueBook` learns each lecture room from sharp fixes
  taken while its class runs (the densest cluster; never from home, the
  library, town); until a room is learned a campus walk is 10 min, not 5; a
  missed class steps aside for the next. Verified on the emulator at 15:22 in
  the library: "Get ready for COSC 464 · leave by 15:40, 10 min from library".
- **The flickering place:** ±2.3 km cell fixes all afternoon. Rough fixes now
  keep the last place while their circle still covers it (≤3 h); a sharp fix
  outside every spot ends it; campus Wi-Fi plus a sharp fix in the library is
  LIBRARY; the worker asks for a high-accuracy fix (then GPS) whenever the last
  one is rough or old.
- **Messages as conversations:** `brain/MessageReader` + `data/local/MessageMemory`
  (a file, not a table — a Room schema change would wipe the ledger and the gym
  history). "4pm class iko" = a confirmation of his 16:00 (recorded against the
  class; the alert says "Silvia confirmed it at 15:22"); club posts with a time
  and a room are events he adds in one tap (a date or a weekday beats "tomorrow"
  in a forwarded post; "It's today guys" moves it); reply suggestions only in a
  direct chat or when he is named; the Dell's triage no longer says "Reply to
  EB1/CS/23". The listener reads WhatsApp's MessagingStyle (group, sender, time).
- **The model, sparingly:** `POST /messages/understand` — what the rules could
  not place but that says something (a time, a room, a class) is read by the
  `extraction` role with his timetable and the conversation's last lines;
  checked in Python (closed kinds, only his units, real dates); daily call cap,
  daily and lifetime dollar caps, and a cache (`app/messages/understand.py`).
  Profile `gemini-lite` until the P4, then `p4`.
- **The watch never linked:** the phone waited for a tap on "Connect over
  Bluetooth"; now it links itself to the Oraimo it already sees once Bluetooth is
  granted. The Dell had the watch paired over classic Bluetooth and LE — while
  Windows holds it, the phone cannot.
- **Week = Sunday–Saturday.**
- **UI v6:** near-black, the wallpaper's red-pink as the one signal colour,
  crosshair brackets, mono telemetry, the phone's own typeface for words. Home =
  telemetry · SYSTEMS (only what is off) · NOW with a countdown ring · watch /
  place / week tiles · alerts · TODAY (events as "maybe") · NEXT · HEARD · one
  line. Outside the app: the live "what's next" line in the shade and on the
  lock screen, a home-screen widget, a quick-settings tile, icon shortcuts, a
  reticle icon.

**Round 17 (2026-09-23), Brian's screenshots from Wednesday morning — "my
schedule is all wrong", "the reminders come late", "a week starts on Monday",
"Library is in campus".** Every symptom traced to a cause:

- **The schedule was polluted by the simulator.** Round 16's emulator tests ran
  as Brian's own user against the production Dell, so "COSC 472 online class at
  9am tomorrow" and "COSC 451 CAT 1 on Thursday" were *his* reminder and CAT —
  his phone synced them, rang at 09:00 and planned revision around a CAT that
  does not exist. Rows soft-removed on the Dell; the emulator is now user `sim`
  (`scripts/seed_sim_user.py` copies only the shape of his week), and debug
  builds report `device_id=emulator`.
- **The garbled reminder** was a pasted class listing. `brain/ClassListing.kt`
  checks each (time, unit, room) line against his timetable: a unit he does not
  take is ignored, a match is said back ("COSC 464 at 16:00 is on your
  timetable"), only a real change becomes a card. Pasted paragraphs never become
  reminders. Units are his courses, not only the slotted ones (COSC 473).
- **Reminders came late** for three reasons: an event reminder rang *at* the
  start (now 10 min before an online class, 30 before a deadline, with the Meet
  link and a Join button — including "link, then 'we start at 11am'"); exact
  alarms only *enqueued* the worker (now expedited work); and the Tecno kills
  the process (now a silent `connectedDevice` service keeps the watch link — and
  Jarvis — alive).
- **Money:** the week was a rolling seven days (now Monday 00:00); a reversal
  now cancels its payment; a purchase and its Fuliza notice share one M-Pesa
  code, and the ledger used to drop the second message — the purchase vanished
  on every Fuliza day (now merged; one fresh inbox re-read repairs history).
- **The stale "Bedtime was 22:10 — 198 min ago" at 09:06:** nudge cards and their
  notifications now expire with their fact (a sleep nag after 30 min).
- **Library is campus:** `PlaceAreas` — the library and lecture halls are parts
  of campus (no trip, no "leave by" from there); the nearest named spot wins; a
  fix rougher than ±200 m places nobody (a ±2.9 km fix once said CAMPUS and
  LIBRARY 2.5 km north); "leave by" is capped by walking time between his places
  (learned from sharp fixes on his named Wi-Fi — home→campus is ~460 m, the log
  had learned 47 min).
- **Revision** aims at the nearest assessment still ahead of *that* block, said
  from its own day; never on top of an online class or supper.
- **Silent data loss found and fixed:** the Dell refused every WhatsApp row since
  20 Sep ("unknown privacy class 'personal'") and every passive-extras reading
  ("unknown source 'extra'") inside 200 responses; the phone's response type did
  not even match the server's, so nothing could have noticed. Batches that raced
  hit a unique key and returned 500 (now retried); the outbox drains one at a
  time, 50 readings per request; rejections are kept and reported.
- **The phone's mind is visible:** the phone uploads its context hourly
  (`PUT /self/phone`, read with `GET /self/phone`) — how today's last two bugs
  were found. The Dell was also asleep 00:57–09:02 (the 259 queued rows).
- **The watch** (docs/JARVIS_ON_WATCH.md): fragmented writes (MTU 23 cut every
  nudge), the music screen as a status line, its buttons as Jarvis's, the
  alarm's second voice; L3 face today (a 240×296 background) and the JieLi RCSP
  path to Jarvis's own face; firmware reopened as research.
- **The P4** (docs/TESLA_P4.md): fits the 3060 SFF and its 200 W supply; needs a
  fan, driver R580 and a pinned Ollama; `scripts/p4/` has the preflight and the
  thermal guardian; model profiles `p4` and `p4-8b`.

---

# Jarvis v5 — life assistant

## What this is

A personal assistant for one user, Brian. Android (Kotlin/Compose) → Tailscale → Dell OptiPlex
3060 (i3-8100, 16GB, UHD 630) → Docker → FastAPI → Postgres.

**Jarvis knows my commitments and reads my phone. He speaks up rarely, and he is never wrong
about a fact.** That is the whole product.

No chat. No study features. No LLM on any path a human waits on. Nothing here needs a GPU.

## The scope cut (read this before touching code)

v4 tried to be an academic system: past-paper extraction, a question bank, verification,
topic mastery, FSRS. **That is dropped.** Brian studies in NotebookLM. The study tower only
existed to feed itself and it blocked everything downstream.

Deleted from the product:
- Question bank, extraction, verification UI, topic mastery, FSRS, study analytics
- The Study screen
- Chat, the chat tab, the chat FAB, "Ask about this block"
- "Did it / Didn't" self-reporting. **A real assistant never asks you to confirm your own
  behaviour.** Jarvis acts on what he can observe; he never interrogates.
- The planner's study-block generation (it has nothing left to reason over)

Keep in the repo, dormant, not deleted: `chat.py`, the study models and their migrations.
Cutting scope is not the same as destroying work — the tables stay, the UI goes.

## What v5 is made of

Two sources of truth, and nothing else:

**Commitments** — things Brian tells Jarvis once, in one line.
`Timetable` · `Deadline` · `Reminder` (rrule, tz, next_fire_at) · `Task`

**Signals** — things the phone observes by itself. No question is ever asked of the user.
`time` · `battery` (level, charging, drain %/hr) · `place` (Wi-Fi SSID → category) ·
`screen` (on/off, duration, foreground app)

Everything Jarvis says is a deterministic rule over those two. The existing
`learning/gates.py`, `learning/policy.py` and `context/` bus already do this correctly —
keep them, strip the study-derived candidates, add the signal-derived ones.

## Phase 1 — strip

Delete the screens and paths listed above. Bottom navigation is removed entirely: v5 has
**one screen plus a settings sheet**. Run `pytest` in `server/`; delete tests for deleted
features rather than leaving them red.

## Phase 2 — capture (the only way data gets in)

`POST/PATCH/DELETE /reminders` do not exist yet and nothing but the deleted chat could create
a reminder. Build them, owner-scoped, like `tasks_api.py`. Add to `JarvisApi.kt`, routed
through the existing outbox so it works offline.

Then the **capture bar**: one text field, fixed at the bottom of the screen, always visible.
Parsed locally in Kotlin with regex. No network, no model, results shown as chips while typing.
- time: `2pm`, `14:00`, `6.30pm` · day: `today`, `tonight`, `tomorrow`, weekday, `dd/mm`
- contains due|submit|deadline|exam|cat → **Deadline**; has a time or "remind" → **Reminder**;
  otherwise → **Task**
- Ambiguous input still saves, as a plain task. Never an error, never a form.

## Phase 3 — signals

`docs/JARVIS_SCHOOL_SPEC.md` §10 forbids collecting location. **Revise it** with a dated
decision: single user, self-instrumented, categories not coordinates. Keep the closed `PLACES`
vocabulary (HOME/CAMPUS/LECTURE_HALL/LIBRARY/HOSTEL/GYM/TOWN/UNKNOWN) — store the category,
never a coordinate.

Order matters; each is independently shippable.

**3a. Battery** — `ACTION_BATTERY_CHANGED` receiver, throttled. Publish level, charging, drain
%/hr against a 7-day median. Rules: below 20% and not charging → charge now (say where the
nearest known socket is if not at HOSTEL); drain > 2× median → unusual drain; 100% and plugged
in over an hour → unplug. Escalate when a timetable slot runs past the projected empty time.

**3b. Place** — read SSID, map through a user-editable table in Settings, with "add current
network" while standing in the place. This unblocks `LEAVE_FOR_CLASS`, already written.

**3c. Screen** — `UsageStatsManager` with its permission flow. Foreground app and duration.
Rules: two hours continuous → suggest a break, once; charging + screen off + past 23:00 →
asleep, suppress everything until 07:00.

**3d. M-Pesa** — `NotificationListenerService`, M-Pesa only, behind a toggle, default off.
Parse amount and balance; store totals, never message text. Wire the already-defined and
unused `FINANCIAL_WARNING`: weekly spend vs the user's own average; balance below a floor.

Prompt for a battery-optimisation whitelist during onboarding. Tecno kills background work and
receivers die silently without it.

## Phase 4 — the screen

Prototype: https://claude.ai/artifact/CoZBjidiYQvF53XsQTvD13 — match the structure. Keep
`JarvisColors`; coral is reserved for live state only.

**One screen**, top to bottom:
1. **Headline** — what's next, in a sentence. "Nothing until Monday 13:00." Plus the
   consequence: "COSC 434 at SRP R403. Leave by 12:40." Serif, large, the only display type.
2. **Alerts** — signal-derived, dismissible. Three dismissals of the same rule disables it.
3. **Today** — one list: reminders, tasks, and the next fixed commitment. Tasks tick off;
   commitments don't (they're facts, not chores — render with a diamond, not a checkbox).
4. **Jarvis** — *one line*: "Quiet so far — one thing said today, at 09:59." Never a per-check
   log. Showing that he polled 31 times is noise that makes him look busy doing nothing.
5. **Capture bar**, fixed.

**Settings sheet** behind the gear: signals, places, timetable (+ PDF import), quiet hours.
Not a tab. Nobody visits settings daily.

An empty day renders as a calm sentence, not an empty ring. "Nothing until Monday" is a
complete, correct, useful answer.

## Phase 5 — timetable import (fix the extractor)

`server/app/academics/timetable_pdf.py` is broken on the real Chuka PDF. Symptom: nearly every
class imports as 16:00–19:00 and lecturer names land in the venue field.

Cause: Chuka prints the day as a **section header above each table block**, not as a left-hand
column cell. `_rows_from_grid` finds no day in any non-time column, so `day` stays `None`,
every cell goes to `unparsed`, and the caller falls through to `_rows_from_lines`, which
carries the last time range it saw (16:00–19:00) across every subsequent line.

Fix: in the grid reader, when the table has no day column, look for a day name in the text
immediately preceding the table block on the page (PyMuPDF gives block coordinates — take the
nearest text block above the table's bbox) and use it as the day for that whole table.
Keep the line reader as a fallback but make it stop inheriting a stale slot: if a line has a
unit code but no time range of its own and no slot was set on that same line, emit it as
`unparsed` rather than guessing.

Verify against the real PDF: 6 slots, Mon 13:00–16:00 COSC 434 SRP R403, Tue 07:00–10:00
COSC 472 BSR401, Wed 10:00–13:00 COSC 428 SRP B01C, Wed 13:00–16:00 COSC 435 BSL303,
Wed 16:00–19:00 COSC 464 SRP B01A, Fri 07:00–10:00 COSC 451 BSL303. Lecturer names must land
in `lecturer`, venues in `venue`. Add it as a test fixture.

## Phase 6 — patterns (only after two weeks of real data)

No new sensors. Learn from what has accumulated: which hours he actually leaves for campus,
when he charges, which weekday his battery dies, when he goes quiet at night. Use these to
time nudges better. This is the only "prediction" in v5 and it needs no model — medians and
counts over the signal history.

## Phase 7 — Oraimo watch (do not start until v5 has run for two weeks)

The watch (OSW-805, BLE 2.402–2.480 GHz) becomes a **read-only peripheral**: pair over BLE,
read whatever the advertised GATT services expose (heart rate, steps, sleep), publish as
signals. Nothing else.

Firmware extraction and replacement are **a separate project**, not part of Jarvis, and not
this semester. Do not flash anything, do not touch test pads.

## Rules

- No LLM on any interactive path. If a screen waits on a model, the design is wrong.
- Jarvis never asks the user to report on himself. He observes or he stays quiet.
- Every statement traces to a deterministic rule over a commitment or a signal.
- Silence is the default. A nudge earns its way past the gates.
- Must run well on a UHD 630. The P4, when it arrives, changes nothing in this document.

## Done when

Brian goes a week without opening the app, gets told to charge his phone before an evening
class and to leave for COSC 434, adds a reminder in one line without a form, and trusts that
a quiet day means nothing needed him.
