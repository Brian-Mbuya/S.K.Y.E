# The intelligence substrate (2026-09-22, rebuilt 2026-09-24)

The deterministic loop the phone runs, with no model and no GPU:

```
PERCEIVE → UNDERSTAND → PREDICT → PLAN → ACT → OBSERVE OUTCOME → LEARN → UPDATE → REPLAN
```

Everything below is on the phone, deterministic, JVM-tested, and read off one
`JarvisContext` (`brain/JarvisContext.kt`, built by `brain/ContextEngine.kt`).
A future model sits *above* this: it reads `JarvisContext.toJson()` and may
only answer in the closed command form (`capture/Commands.kt`). It is never the
source of truth for state, time, place, money, the watch, a prediction, a
permission or an action.

Status words: **DONE** (built, tested, wired), **PARTIAL** (built, a piece
owed), **EXPERIMENTAL** (built, waiting on real data to prove it),
**RESEARCH** (not built), **NOT SUPPORTED** (the hardware or OS cannot).

## The loop, stage by stage

| Stage | Where | What it does | Status |
|---|---|---|---|
| Perceive | `sensors/SensorWorker`, `Sensors`, `MotionSensor`, `HealthConnect`, `Calendars`, `watch/BleWatchProvider` | Battery, place (Wi-Fi → named spot → history), screen, foreground app, call/ringer/audio, Activity Recognition, Health Connect sleep/steps/HR, his calendars (Google, synced to the phone — `CalendarContract`, no sign-in, no Dell), the watch over BLE. Every reading keeps the time it was **measured**. | DONE |
| Understand | `brain/Assessment` (movement, sleep, activity, availability), `brain/WatchFusion` (presence, worn, phone-left-behind), `brain/Attention` | Fused reads, each `Assessed<T>` with confidence, provenance (OBSERVED / INFERRED / PREDICTED), evidence, measurement time and sample count. An inference never becomes a fact. | DONE |
| Sessions | `brain/Sessions` | The day as stretches: SLEEP (watch night observed / screen-dark inferred), TRAVEL, CLASS, GYM (arrived → started → exercises with rest → finished → left), STUDY. | DONE |
| Predict | `brain/Predictor` (next place v2), `brain/Forecasts` (departure, arrival, attendance, gym record), `brain/Recurring` (revision), `NextActivity` | Counts and medians over his own log, recency-weighted, with backoff scopes and sample floors. Each forecast is `PREDICTED`, never a fact. Revision is judged once a day against the sittings the phone saw (study apps, a long library stay): seen rate, start delay against the plan, length, and when it actually happens. | DONE / EXPERIMENTAL until enough days are logged |
| Plan | `sensors/Routine` (`RoutinePlanner`), `brain/AdaptivePlan`, `brain/Schedule` | Classes are fixed; flexible blocks (revision, chores) move around them — when their window passes, and now also when something observed runs over them (a class still in its room, a gym session not finished). Every move says why. A revision block he was seen sitting is done and stops moving; once his usual revision time is learned, the planner puts revision there when it is free ("when you usually revise"). | DONE |
| Act — what could be said | `brain/Interventions` (class, gym, budget, brief, change, adjust), `sensors/LocalJarvis` (battery, sleep, money nudges and their gates) | One text per event for the screen, the shade, the alarm and the wrist. Anticipation: "charge before you go" when he leaves within the hour and, at his usual drain, the phone would be low before his last class ends. | DONE |
| Act — whether now | `brain/Policy`, `brain/Delivery` | **One** decision for both voices: ACT / WAIT / SUPPRESS with the rule named. A held intervention is owed and re-weighed every tick. | DONE |
| Act — doing | `capture/CommandRunner`, `watch/WatchBridge` | Timers, what's next, snooze/done, open an app, directions to a named place, find the watch, media keys, gym start/stop — all safe, all logged by name and tier. | DONE |
| Observe outcome | `brain/Outcomes` (`ResponseModel.episodes`) | Every interruption is an experiment: ACKNOWLEDGED / SNOOZED / DISMISSED / IGNORED / ACTED / COMPLETED / FAILED / MADE_IRRELEVANT. Behaviour outranks taps. | DONE |
| Learn | `ResponseModel.landRate`, `Forecasts`, `brain/Memory`, `brain/Associations` | How often each kind lands by hour and attention state; habits; what he holds in mind by kind with decay; which of his days' numbers move together — sleep, wake, gym, lateness, time to spare, M-Pesa spend (associations, never causes). | DONE / EXPERIMENTAL |
| Judge | `brain/PredictionLedger` | Every prediction (place, departure, arrival, activity) is written, then judged by its own rule; accuracy per kind is measurable. | DONE |
| Heal | `brain/Watchdog`, `sensors/SelfHealing` | Detect → bounded recovery → verify next run → escalate to SYSTEMS only when it fails. Watches the machinery (worker, watch link, sync, reminder alarms, notifications, exact alarms), the senses (location services, usage access, Health Connect nights while the watch is worn) and the ground (Jarvis still the home screen, free storage, database writes and integrity). | DONE |

## The rules that make it trustworthy

1. **Measured time, not read time.** A Health Connect snapshot read this tick
   carries a heart rate measured hours ago; only `WatchFusion.freshHeartRate`
   (≤ 20 min, not overtaken by the watch's "not worn") counts as now.
2. **Transitions hold.** Activity Recognition reports changes, so "still since
   14:00" is still at 17:00 (up to 4 h, fading); motion is doubted after
   20–60 min; a later place change supersedes it.
3. **One policy.** `Policy.decide` is the only place "not now" is decided:
   urgent always acts; asleep or phone-left-behind waits; busy (class, gym, a
   call) lets through only what is about it or pressing; mildly occupied (on
   the move, a game, a film, maps, study, silent, batting alerts away) waits
   for ordinary things but not for the nags he asked for; more than two
   interruptions in 30 min holds the next ordinary one; a learned landing rate
   under 25 % on six or more episodes holds ordinary things. It only ever
   holds back — permissions, confidence floors, "stop this" and the nudge
   gates are decided before it and are not weakened.
4. **The push is gated, never the pull.** A held intervention stays on the
   home screen; a held nudge stays a card (`suppressedBy = "held:…"`) and goes
   to the Dell as `DO_NOTHING` with the gate named.
5. **Held is owed.** An intervention the policy holds is logged
   (`InterventionDeferred`) and weighed again every tick until it is said or
   its state moves on — and a tick that held anything books an exact wake-up
   five minutes on, so the word lands when the game ends, not at the next
   quarter-hour. Before this, a held alert was lost for good.
6. **A departure is when he started moving.** The tick that notices a move
   can be fifteen minutes after it; a TRAVELLING row now records `leftAt`,
   Activity Recognition's start of motion when it falls after the last tick
   that still had him at the old place (`Forecasts.leftAt`, basis named), so
   habits, the arrival ETA and the ledger's verdicts are not biased late.
7. **Forecasts move when Jarvis speaks, never facts.** A habitual late start
   brings the "get ready" forward (≤ 20 min); the leave time stays the plan.
   Past his usual departure and still home, the alert gets louder before the
   plan's "leave now".
8. **Every guess is scored.** `PredictionLedger` writes CREATED → CONFIRMED /
   WRONG per kind; LEARNED shows each kind's hit rate.
9. **Memory is derived, not stored.** Beliefs are recomputed from windowed
   evidence each time; a pattern's confidence halves every 21 days unseen, so a
   dropped habit fades and weak evidence never hardens into a fact.
10. **Associations are said as associations.** Spearman over ≥ 14 shared days,
   |ρ| ≥ 0.4 and |t| ≥ 2.1, with the numbers, ending "— an association, not a
   cause." Nothing medical is inferred. A day's spend is counted as his budget
   counts it (reversals netted, one-offs out) and only on days the ledger holds
   a message — a gap in the SMS history is not a day he spent nothing.
11. **Self-healing is bounded.** At most three tries an hour per recovery with a
    doubling backoff, verified by the problem being gone, escalated at most
    every six hours, cleared when it goes away. Nothing retries for ever.
12. **The model boundary carries no raw data.** `toJson()` has no Wi-Fi name,
    no coordinates, no message text (pinned by `SurfacesTest`), and keeps
    observed, inferred (`assessment`), predicted (`predicted`), `sessions` and
    `memory` apart.
13. **One day on every surface.** The home screen, the wrist, the widget and
    the watch face read `Headlines.upcoming(ctx)`, whose today is the
    context's replanned `routineToday` — a moved block shows where it went and
    why — and lead with the same commitment (`Headlines.lead`). Until
    2026-09-24 each surface planned today afresh, no replan reached them, and
    the face picked its own "next" (a class or nothing, never the gym).
14. **A window is a window.** Usage minutes "in the last 30 min" are cut from
    the usage events (`sensors/UsageWindow`); `queryUsageStats` had returned
    the day's whole bucket, so every half-hour figure was minutes since about
    03:00 and study looked continuous from mid-morning. Readings carry
    `usage_basis = events`; older ones are not read as study. The app in
    front (for attention) is the one in front in the last minute, however long
    ago it opened — not the last one opened in ten minutes, which missed any
    game longer than that.
15. **His calendars stay on the phone.** Events are read from Android's copy
    of his Google calendars and become commitments (`Kind.EVENT`) on every
    surface; the busy ones keep revision and chores off them. Titles are never
    in `toJson()` or the Dell's snapshot. A class his calendar repeats is left
    to the timetable; an all-day event is never the thing "now".
16. **The week is looked back on, never scored.** `WeeklyReview` reads the
    last complete Sunday-to-Saturday week (the week his budget uses) from what
    the phone already keeps — the class log, the gym block's states, the
    revision verdicts, the ledger, the watch's nights — against its plan. A
    class that left no trace is "not seen by the phone", never "missed"; a week
    with no M-Pesa message has no money line; sleep needs three nights. "Moved"
    is the one measure that changed most against the week before, compared only
    when both weeks have enough behind them and said as a change, never a
    reason; "ahead" names the coming week's deadlines, its fullest day and the
    events others put in it. The home screen shows it on Sunday from 16:00;
    Settings → WEEK always. It is not in `toJson()`: "ahead" names his calendar.
17. **Money forward is a forecast from his own days.** `Money.runway`: what he
    has after Fuliza, at the median of what the budget counts on each of the
    last 14 days the ledger holds a message (seven or more) — never a budget he
    was given, and a gap in the SMS history is not a day of no spending. It is
    said in the money detail and, when it runs out inside the coming week, in
    the week ahead. Fuliza owed is a deadline on the day Safaricom's message
    names (`Headlines.fuliza`), so the day and the week are planned knowing it;
    a partial repayment, whose message does not restate what is owed, lowers it
    by what was paid.
18. **A revision gap is said from what was seen, not assumed.** `CAT_AT_RISK`:
    a CAT, exam, test or quiz in the next three days, and no revision seen on
    any of the recent days it was planned — at least two judged days, so a
    stretch the phone could not see says nothing. Said between 16:00 and 20:00,
    while tonight's block can still be for it, through the same gates as every
    nudge; a sitting seen today already is enough. It counts as ACTED when a
    sitting is seen within twelve hours, dated by the sitting, not the verdict.
19. **His data survives an update (from Room version 9).** Nothing in this
    pass changed the schema; new state lives in events (new type strings),
    DataStore keys and in-memory values. The next schema change must bring its
    migration: schemas are exported and kept (`android/app/schemas/`), and
    `SchemaGuardTest` fails CI on a version bump without its migration. Only a
    database from before version 9 is still wiped on upgrade.

20. **The home screen predicts apps by counting, and keeps nothing.** FOR NOW
    (`launcher/Suggestions`) is a weighted count of the times each app came to
    the front in the last three weeks — near this time of day (90 min either
    side), on the same kind of day, in the same place, with a week's
    half-life — read from usage access on demand and never stored; an app
    needs about two such opens to show. The icons' numbers (`Badges`) are
    counts of what waits in the shade, per app, in memory only. Neither
    reaches `toJson()` or the Dell. The drawer's search is also a line for
    Jarvis, but only through the capture parser and the closed command list
    (`TellLine`), shown before Enter — no new way in.

21. **A picture carries only what stays true until it is redrawn.** The watch
    face and the lock screen's picture are still images the phone or the watch
    keeps (oraimo draws a clock over the face; the phone draws its clock and
    notifications over the lock picture). So neither shows anything live: the
    face is the week's classes with rooms and tests (`WatchFace`), the lock
    picture is today's classes, what's next and the week's tests (`LockFaces`),
    both with accepted changes applied. Each is redrawn only when its model
    changes (fingerprint kept across restarts), and the lock picture is opt-in.
    Turning it off clears it back to his own wallpaper.

22. **Nothing rings in class; the wrist carries it.** `ClassQuiet` says he is in
    class from the class state, the fused reading or today's timetable (accepted
    changes applied, a skipped class left out). Then the ringer goes to vibrate
    and back (only if Jarvis switched it), a reminder buzzes the wrist and waits
    silently in the shade, and alerts use a silent channel. The wrist's buzz is
    `FIND_WATCH`, the one command verified on his watch.
23. **Jarvis speaks from templates, not a model.** `Briefing` turns the context
    into sentences written to be heard ("4 pm", codes letter by letter, money in
    shillings). The phone's offline TTS says them at three moments only: the
    morning brief, a status report on request, and pressing alerts when the
    audio goes to his earbuds. Never in class. Listening stays v4.

## Invariants pinned by tests (403 JVM tests; `MessageIntelTest` and `CaptureTimingTest` run in CI only)

- Watch: stale watch data is never current; the newest witness wins; connected
  means the link (`WatchFusionTest`); a stale BLE attempt is torn down and
  redialled, Bluetooth off/on recovers, redials back off and are bounded,
  buttons map by moment, unsupported actions are unsupported (`WatchNodeTest`);
  HR / battery / fragments / reassembly (`MoyoungTest`).
- Understanding: several signals per read; travel is never sleep; transitions
  hold and fade (`AssessmentTest`, `SimulationTest`).
- Policy: urgent interrupts; sleeping and busy suppress ordinary things;
  attention, density and learned landing change the verdict (`PolicyTest`,
  `InterruptionsTest`, `AttentionTest`); held is owed (`DeliveryTest`).
- Outcomes: behaviour outranks taps; silence is pending, then ignored; the hour
  that lands is learned, not coded (`OutcomesTest`).
- Prediction: thin evidence says nothing; forecasts carry confidence and never
  mutate facts; right → confirmed, wrong → wrong; accuracy is measurable
  (`PredictorTest`, `ForecastsTest`, `PredictionLedgerTest`, `SessionsTest`).
- Planning: fixed classes never overlap a flexible block; replanning keeps them;
  done stays done; missed work is rescheduled (`RoutineConstraintTest`,
  `AdaptivePlanTest`).
- Memory: weak patterns do not become facts; samples and decay are right;
  associations need days and strength (`MemoryTest`).
- Healing: bounded, verified, escalated once; a sense is only a fault when it
  is on; a lost home screen is said once, then left as his choice; a full
  disk is cleared from Jarvis's own cache before it is his problem; a night
  off the watch is not a stalled sync (`WatchdogTest`).
- Commands: reminders are never stolen; the JSON form refuses what is not on
  the list (`CommandsTest`).
- Recurring tasks: a sitting counts only near the block and long enough; a
  sat block is not chased; the verdict waits for the day and is never made
  on a day nothing could be seen; the habit needs five days; the plan uses
  the learned time only when it is free (`RecurringTest`).
- Calendars: a class the calendar repeats is not said twice; only timed busy
  events block the planner; an all-day event is never "now"; a live event
  leads (`CalendarEventsTest`).
- The week: a class never seen is not a class missed; money is counted as the
  budget counts it and a silent week has no line; sleep needs three nights;
  only a big enough change with enough behind it "moved"; the week ahead
  names each deadline and the fullest day (`WeeklyReviewTest`).
- Revision gap: said only with two or more judged days and none seen, for a
  test (never an assignment) one to three days off, in the afternoon; closed by
  that evening's sitting (`LocalJarvisTest`, `OutcomesTest`).
- Money forward: the runway rests on seven or more ledger days and says
  nothing with nothing left; a partial repayment lowers Fuliza owed, a full
  one clears it and its date; Fuliza owed is a deadline on its day
  (`MoneyForwardTest`).
- Surfaces: every surface shows the replanned day (`SurfacesTest`); a usage
  window counts only its own half hour, and Jarvis is not a study app
  (`UsageWindowTest`).
- Launcher: an open is the app in front changing; FOR NOW needs a habit at
  this hour, weights the kind of day and the place, and never suggests the
  dock (`SuggestionsTest`); the badge counts what waits, not what plays
  (`BadgesTest`); the drawer's order, pages and search are stable, and a
  used app wins a tie (`DrawerPagesTest`); a few letters stay an app search,
  a time or a command is a line for Jarvis (`TellLineTest`).
- Pictures: the face is the whole week and the same all week; accepted rooms,
  moves, extras and cancellations are on it; tests are marked on their class;
  unit prefixes go only when all units share one (`WatchFaceTest`). The lock
  picture is today, the next class day and the week's tests, a test marked only
  on its own day (`LockFaceTest`).
- The loop end to end on one Tuesday (`LoopTest`).

## Honest backlog

- **Weeks of real data.** Every learner above has a sample floor; until the
  phone has logged a few weeks, most forecasts say nothing. That is by design.
- **The watch face push** needs JieLi RCSP authentication (RESEARCH, see
  `docs/JARVIS_ON_WATCH.md`); today the face is shared to oraimo health by hand.
- **Watch motion** (steps over BLE, `FEE1`) is not parsed — its layout is not
  verified on this watch, so "the watch is moving while the phone is still"
  rests on the link dropping, not on the watch's own steps. The raw bytes are
  now read and logged beside Health Connect's count, with a candidate parse, so
  one day of a linked watch settles it (`docs/JARVIS_ON_WATCH.md`).
- **Task completion** — recurring blocks DONE, one-off tasks PARTIAL. The gym
  (`Forecasts.routine`) and revision (`Recurring`, from observed sittings —
  "seen", since the phone cannot see revision on paper) have completion,
  delay, length and usual window, and revision's window steers the plan. A
  one-off task has only the overall completion rate (`BehaviorAnalytics`): a
  forecast per task needs its created and due time on the phone, which
  `cached_tasks` lacks, and adding them is a Room schema change (see below).
- **Room migrations** — the ground is laid (schemas exported, the guard in CI,
  nothing kept is wiped); the first real migration and its MigrationTestHelper
  test come with the first table that needs one.
- **A device run.** All of this passes the JVM suite and CI's full Android
  build; none of it has been watched on the phone yet.

## Developing without Google Maven

This pass was built in a container that cannot reach Google's Maven, so the
Android Gradle plugin cannot run locally there. The pure brain — `brain/`,
`capture/Commands`, the watch protocol and policies, the sensors' rules — has
no androidx dependency and was compiled and tested on the JVM against the
real sources (Room annotations stubbed, `android.*` from Robolectric's
`android-all` jar on Maven Central). CI (`assembleDebug` + `testDebugUnitTest`)
stays the gate for everything.

The screens are seen the same way: `ScreensTest` draws the real Compose home
screen and the watch face under Robolectric (native graphics) with sample
states, and a push whose commit message says `[screens]` has the Screens
workflow commit the PNGs to `docs/design/screens/`. That message must not quote
GitHub's skip marker — GitHub honours it anywhere in a message and runs nothing.
