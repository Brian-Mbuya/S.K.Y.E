# 2026-11-25 00:20–01:00 — Brian's audit request: alarms, input bar, plan, learning

Read off his phone (Skye 0.2.local.735–737, dumpsys WatchLinkService, dumpsys alarm, the Clock app).

## Fixed and checked on the phone
- **Wake for the 08:00 COSC 428 presentation**: the "07:00 ring" reported earlier was a Skye notification (setAlarmClock),
  not a Clock alarm. A Clock alarm was set through the Clock app's own SET_ALARM: 06:45 "Skye - COSC 428 presentation
  8am", on (screenshot of the Clock app). His Clock also has "08:45 Skye" from the bar bug below; left as is.
- **"alarm 5 mins from now" → 08:45**: CaptureParser read "in 5 mins" but not "5 mins from now"; with no time, an alarm
  fell back to his usual wake (08:45). New FROM_NOW rule. Test `HardLinesTest#from now, at noon, …`.
- **Work after the class where it is handed in**: `DayTick.build` now drops, for a unit delivered at a moved/extra class
  (the change's words or a task of that unit say present/project/submit/CAT…), its coursework due within 3 days and
  any block of that unit after the class. Today's plan read back: COSC 428 class 08:00, Gym 17:00, fellowship 19:00 — no
  more "Revise COSC 428" at 11:00 or 428 work.

## The audit, as the phone shows it
- **Alarms**: Skye's own reminders are armed with setAlarmClock (they ring as notifications); Clock-app alarms only for
  his wake. Class rings come from the Dell's timetable; phone-read changes now add their own ring (MovedClassRings) but
  the Dell re-adds its old ring each sync and the phone removes it again (12 times in a day) — works, wasteful.
- **Prediction**: running. Last 24 h: 7 made, 3 confirmed, 2 wrong. Accuracy: activity 25/64, place 20/65, arrival
  0/3, departure 4/6; place and arrival on probation (made, judged, steering nothing). Weak, honest.
- **Learning from his answers**: SuggestionDecided 2, RecFeedback 11, PredictionConfirmed/Wrong logged; the student head
  trained tonight (17 of his answers + 138 seed). Thin data: 287 readings wait for his answer.
- **Teacher–student**: the student head scores 0/3 on his held-out lines vs the phone model's 2/3, agrees with the model
  on 131/295. The P4 teacher read 0 lines in 24 h (idle since 2026-11-23), lessons from the P4: 0. So the teacher is
  not teaching right now.
- **Steps**: no step reading after midnight ("steps null") — a new day with no count yet; the merge (higher of phone and
  watch each hour) is in ContextEngine. Watch linked (battery 51%, HR 71); last night's sleep not read yet (still up).
- **Gym on Body vs Tasks**: Body's gym card needs a gym session with exercises (his routine has no gym days); Tasks' gym is
  a plan block. Not connected yet.
- **Today's plan misses COSC 435 (13:00) and COSC 464 (16:00)** although their rings exist — to trace next.

## Teacher–student, traced (01:00)
- The phone reaches the Dell: 2,295 context events in the last 24 h, the newest at 00:52.
- The Dell's teacher **is grading**: phone_readings checked per day 100 / 60 / 80 / 60 / 81 (20–24 Nov), lessons 6–12 a
  day, and it disagrees with the phone's model on ~70% of the lines it checks (56 of 81 yesterday). 264 wait unchecked.
- The phone has **0 lessons**: lessons are fetched only in `Nightly.run`, and none has landed. Next: trace why (gate on
  Nightly, or every fetched lesson filtered as "silver"; 28 of the last 109 lessons are ≥0.7, CANDIDATE_AT = 0.6).
- The Dell never reads a message first any more: `MessageIntake` asks it only when the phone has no model
  (`!brainModel.present`), contrary to CLAUDE.md's "the Dell reads first". So "dell 0 reads" is by code, not an outage.
- The 435/464 "missing" classes follow his rule (2026-10-30: a class is on only when the group announces it); the
  Dell's fixed-timetable rings for them still fire — asked him whether the phone should drop those.

## 11:25 screenshot (build 738)
- Home said "MONEY KSh 840" — read as a day's allowance. It is what is left of the week (1,200 − 170 Tue − 190 Wed).
  Now "KSh 840 left · 210/day".
- An old card, "Over today's budget · KSh 190 of KSh 150 · 126%", came from the pre-plan Budgets (KSh 150 a day,
  KSh 1,000 a week). ContextEngine now builds Budgets from his MoneyPlan once he has set one (daily target, weekly budget),
  so every surface speaks in his numbers.
- "Revise COSC 428" was NOW at 11:25, after the 08:00 presentation: Home's commitments now drop a delivered unit's
  non-class items after the class (same rule as the day plan).
- **Teacher's lessons (build 739)**: `Nightly.fetch` fetched lessons only after the reflections call, and returned early
  when that call failed. Lessons are now fetched first, on their own (`Nightly.fetchLessons`). To confirm on the phone:
  "lessons from the P4" in the dump above 0 after the next worker tick with the Dell reachable.
