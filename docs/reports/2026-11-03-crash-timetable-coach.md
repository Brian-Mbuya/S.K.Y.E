# Skye — 2026-11-03: the crash, no fixed timetable, "Jose turn off pls", gym over class, the night, the coach

Written for ChatGPT's review. Brian (2026-11-03, after Fri 30 Oct): "remove the static timetable coz most classes are decided
through whatsapp nowadays … why does he constantly crash … 'Jose turn off pls' is not a task … Alarm for gym went off when
I was in class … That sleep was yesterday night … 'as usual', is that really the Baymax recommendations we talked about?
shouldn't I be recommended to sleep early, go to the gym, eat better, more exercise … and finish the previous stuff".

Branch `fixes-2026-11-03`, off `fix-1030` (PR #31, which sits on PR #30). Phone: TECNO KI7 over USB.

## 1. The crash (root cause found on the phone)

`adb shell dumpsys dropbox --print data_app_crash` and `adb logcat -b crash -d` held two crashes, both the same; no ANRs,
no native crashes:

```
2026-11-01 22:57:21 and 2026-11-02 23:32:31, com.jarvis.app 0.2.local.558
java.lang.NullPointerException: Attempt to invoke interface method
  'boolean kotlinx.coroutines.sync.Mutex.tryLock(java.lang.Object)' on a null object reference
    at com.jarvis.app.ui.HomeViewModel.readAndRender(HomeViewModel.kt:492)
    at com.jarvis.app.ui.HomeViewModel$1$1.emit(HomeViewModel.kt:478)
    at com.jarvis.app.ui.HomeViewModel.<init>(HomeViewModel.kt:478)
    at com.jarvis.app.launcher.LauncherHomeKt.LauncherHome$lambda$46$0$0(LauncherHome.kt:207)   (11-02)
    at com.jarvis.app.ui.HomeScreenKt.HomeScreen$lambda$0$0$0(HomeScreen.kt:128)               (11-01)
```

Cause: in `HomeViewModel` the `init { viewModelScope.launch { container.ticks.collect { … readAndRender(…) } } }` block
was declared *above* `private val rendering = Mutex()`. `viewModelScope` is `Dispatchers.Main.immediate`, so when the
worker had already ticked (`ticks` holds a value > 0) the collect ran synchronously inside the constructor, before the
Mutex field was initialised. It crashed only when the launcher's view model was re-created after a worker tick, which is
why it looked random. Fix: the fields are declared before the `init`. `InitOrderTest` pins the order.

## 2. No fixed timetable

`brain/Announced`: the Dell's weekly slots stay only as the catalogue of his units (code, title, usual room, for reading
messages). A slot is a class on a day only when that day's class was heard: `CLASS_CONFIRMED` for `class:UNIT:date` in
the last 7 days, or an accepted change (moved / room / cancelled / extra) for that unit and date.
`ContextEngine.commitments` builds the week from it (`com.slots` = announced week, `com.catalogue` = every unit for the
December study plan and attendance), so the ring, TODAY, WEEK, class mode, the wake time, the alarms, the watch face and
the plan all lose the unannounced classes at once. The worker's own reads (venue learning, "class near" location fixes,
day kind for offers) use `Announced.load`.
- An extra class for a unit with no timetable row no longer needs one (`ClassChanges.resolve` builds the slot from the
  announcement).
- The class group's word applies at once (`Trust.applies`): a change read in EB1/CS/23 with its unit named (confidence
  ≥ 0.75) goes on his day with the "Applied — undo" card, whoever posted it, until he undoes one of that person's.
  Elsewhere, trust is still earned (3 accepted, none undone).
- Revision no longer aims at "the next timetable class": `ExamSeason.revisionFocus` reads the announced week.
- Settings → TIMETABLE now says "N units · classes from EB1/CS/23".

## 3. "Jose turn off pls"

It was not the model. The phone's dump showed it as accepted EVENT #13, 2026-10-30 16:30, «agreed in Chuka Love
Fellowship», 0.80: `ChatRead.meeting` (a rule) found a meeting agreed in the fellowship chat and filed it as "Chuka Love
Fellowship meeting". Then `ClassChangeIntake.renameFromPosters` renamed it after the newest line in that chat that
`MessageText.headline` took for a name, "Jose turn off pls", which had no time, room or anything else tying it to the
meeting. Fix: `posterFor` needs the post to carry the event's own time or room; an event with neither is never renamed.
`PosterForTest` pins it with the real case.

The same day the phone's model (Gemma) read casual asks as tasks ("Paste number alafu uwashe", "Ebu check n send",
"Tupunguze downloads😂"). Model-side fix, no keyword rule: a new act **aside** in `MessageMind` ("a quick ask inside the
chat, done there and then or aimed at someone else by name: nothing for Brian to remember") → noise, with four reworded
examples in the prompt (`PROMPT_VERSION acts-2026-11-03`), and "request" now says "something he must remember for
later". The real lines are in `shared/evals/messages/acts.jsonl` (a37–a42, with a real request a42 that must stay a
task), which `DeviceBrainTest.v2Set` runs on the phone.

## 4. Never a block over a class

`AdaptivePlan.replan`: a flexible block (gym, revision, chores, habits) that sits on a known class or busy calendar event
moves to the next free slot now, not only after its window passed ("moved from 10:15 — class at 10:00"); with nowhere
left today it leaves the day (and so its heads-up and its ring) instead of staying on the class. A taken offer (`pick:`)
over a class moves too, and the worker carries the new time to the pick and its reminder through `TakenMoves.move`, so it
is one time on HOME, TODAY and in the alarm. Alarms stay exact code. `GymOffClassTest`.

## 5. The night

`brain/SleepCard`: last night is only the night that ended this morning (`SleepNight.date` is the wake day; the old check
let the night before pass as "last night"). Up in the small hours with no sleep read: "TONIGHT · Still up at 04:00 · No
sleep yet — 5h00 past 23:00". Later with no reading: "No reading for last night yet", the newest night named by its day.
A night is judged against a healthy one, asleep by 23:00 and 7 h long: "Late", "Short", "Late and short" or "On time",
with the line why ("Asleep 2h59 after 23:00 · 4h31 of 7 h"). "As usual" is gone. `SleepCardTest` uses his real nights.

## 6. The coach

`brain/Coach`: at most four lines, most pressing first, each with its fact, nothing when he is fine:
sleep earlier (last night's time, tonight's wind-down, in bed by 23:00), the gym when two or more of his gym days went
by (with today's gym time), work carried over from earlier days (`TaskAges` keeps when each open task was first seen),
move more after a day under 5,000 steps, and meals at the plan's times after a late or short night. `ctx.coach` feeds:
- the morning brief's facts (`Briefing.morningBody`), which the P4 or Gemma says in its own words (`BriefWriter.SYSTEM`
  now keeps every recommendation; `BriefCheck` still refuses a dropped or invented number);
- BODY → "SKYE RECOMMENDS".
`CoachTest`.

## Tests

- JVM: full debug suite 1,035 tests; the failures found on the way (fixtures that assumed a fixed timetable, TrustTest wording, a Robolectric config) were fixed and rerun green. MigrationTest fails only on the release variant (schema assets are wired to debug), passes on debug.
- Phone, real app (0.2.local.560 then 561): no crash over 6 restart cycles, nothing new in the crash log; TODAY and WEEK without the unannounced COSC 472 07:00 and the Wednesday classes; BODY "TONIGHT · Still up at 04:53 · 5h54 past 23:00"; HOME with the greeting, the coach line and "Edit video for publicity" without the number (shots in B:Skyeshots-2026-11-03).
- Phone, debug copy with fake data: "Cosc 472 today 2pm in LT 5" from EB1/CS/23 applied at once and became the 14:00 class; a class announced on the gym slot took the gym off it; the fellowship meeting kept its name after "Jose turn off pls"; Gemma read "Jose turn off pls" as NOISE.

## Not done / open

- contextSet (before/after with the chat context) is built and installed but not yet run on the phone: no numbers yet.
- Not deployed to the Dell (on purpose): the P4 teacher does not get the context pack yet; no knowledge lookup for unknown terms (Rotaract); news fact/tip and the personalization numbers; the daily counts to the Dell.
- The stored task name on the Dell still has the number (the phone shows it clean); a shell write to the Dell was refused, so rename it once in the task sheet.
- His stored bedtime target is 02:30: waiting for his yes to set 23:00. His "gym closes 7pm" was never saved: re-enter it in HOW I LIVE.
- The wake-alarm button and the OSM place names are in 561 but not yet seen on the phone (he was not still up in a planned sleep block at test time; no stay to name).
