# 2026-11-25 — Brian's regression report: fixes (build 740)

Brian: "2 months of my data and you say no gym days … two tasks at 7pm … the 464 CAT announced in the morning is now
overdue … gym at 9pm … Home should show what to use today".

## Fixed, checked on his phone (13:12)
1. **COSC 464 CAT "overdue"** — caused by build 730's weekday guess ("CAT/test Wednesday" → today 08:00). The guess is
   gone; a CAT's due date now comes from the class's ASSESSMENT change ("Cosc 464 cat 2nd dec" → 2 Dec), in DayTick.build.
   Today's plan no longer has an overdue 464 block.
2. **Gym at 21:00** — COSC 464 (16:00–19:00) and the fellowship (19:00–21:00) displaced his 17:00 gym and the replan put
   it at the next free slot, 21:00. Now `AdaptivePlan.replan` never moves the gym past his latest gym start (his usual
   time + 90 min, never after 20:00): it is off today instead, and DayTick hands back a taken gym already placed later
   (ring removed). Today Skye offers "15:00 Gym" before the class instead.
3. **"No gym days set" after two months** — new `GymPattern`: his gym days and time from 8 weeks of real gym stays
   (`GymConfirm.visits`): a weekday counts with ≥3 visits (or a quarter of the weeks), the time is the middle arrival.
   Body says "Usually Mon, Thu around 17:30" (or how many visits it has seen) and "Gym day · usually HH:MM" on his days.
   Tests: `GymPatternTest`.
4. **Two things at 19:00** — the fellowship and "COSC 428 — assignment is due tomorrow" (a Dell deadline ring for work he
   handed in at 08:00). `MovedClassRings.reconcile` now removes a delivered unit's "due" rings after the class.
5. **Home money** — Home shows today only: "KSh 67 left today" (today's share of what the week had this morning, less
   today's spends); the week's sums stay on Money.

## Not yet
- Teacher lessons still 0 on the phone after the fetch fix (next tick with the Dell).
- Regression comparison with Skye of 2–3 weeks ago, and the simulations (next).

## Skye of 11 Nov vs now — what regressed, and why it feels dumber
Compared f328c73 (11 Nov) with HEAD: 133 files changed in the app (+9,695 / −7,582); the engine itself (brain, ai,
sensors) grew (+3,980 / −457: the day planner, SkyeLog, one ledger, offers learning). 21 UI files were deleted by the
redesign, and the new screens stopped showing about 20 things the engine still computes: predictions and readings,
Skye's one line (jarvisLine), cancelled classes today, the week ahead and what is due this week, coming up, the news
lines, the costs, the Dell connection state, "then at / leave by", money day/week/runway lines.

Why it feels worse, in order of harm:
1. **Engine work hidden**: the redesign showed one card at a time and dropped the surfaces above, so what Skye knows
   stopped reaching him. (Partly fixed: advice back on Home, Tasks shows Skye's plan.)
2. **Bugs I introduced while rushing** (24–25 Nov): the weekday guess that made the 464 CAT overdue, money rules
   changed three times in a day, rings described as alarms. Fixed today.
3. **Data that stopped**: M-Pesa unheard Fri 20 – Mon 23 (listener dropped; rebind added); the P4 teacher's lessons
   never reached the phone (fetch fixed, not yet confirmed); the Dell no longer reads messages first (by code since the
   phone model shipped).
4. **Rules that disagree**: his "announced classes only" rule on the phone vs the Dell's fixed-timetable rings.
5. **Learning is thin**: predictions 25/64 activity, 20/65 place; 287 readings wait for his answer; the student head is
   behind the phone model.

## Simulations
- Full unit suite: 1,264 tests, 2 failed (SpendRuleTest asserted the small-sends rule he replaced; updated).
- New `ScenarioSimulationTest`: the real engine hour by hour (07:05–22:05) for his Wed 25 Nov, a brand-new user with
  nothing stated, and 40 seeded random days (classes, chat events, tasks, coursework, CATs with dates, deliveries).
  Rules: no gym before 05:00 or after 20:00; nothing placed in the night; no CAT "overdue" when its date is later;
  nothing placed over a class or another block; nothing of a unit after it was handed in. Passing now. It caught one
  real problem in the harness itself (state carried between worlds) on the way.
- Not covered yet: a taken gym displaced by a new class (the 21:00 case) — covered by the replan rule, not this harness.

## "lets do it" (build 741)
- **The Dell reads first again**: `MessageIntake` asked the Dell only when the phone had no model (since 2026-10-20), so
  with Gemma on board the Dell read nothing. It is asked again whenever he lets it read messages; the phone's model still
  takes what it does not answer.
- **The Dell's old-timetable rings**: `DayTick.tick` takes down a Dell class ring today for a unit his group did not
  announce for today (his "announced classes only" rule).
- **A taken gym displaced by a new class**: `GymDisplacedTest` — COSC 464 16–19 over a 17:00 gym, the fellowship 19–21 →
  the gym is off today, never 21:00.
- **Back on Home** (`awareEntries`): a class called off today, work due today or tomorrow (handed-in work excluded), the
  Dell asking him to sign in again. One card each, × to dismiss.
- **Teacher lessons never reached the phone (root cause)**: the phone fetches lessons since its newest kept one; the
  Dell's oldest 100 lessons are all "silver" (confidence < 0.6, checked: 0 of 100 ≥ 0.6), the phone sets silver aside,
  and `LessonBook.add` returned before moving its bookmark when nothing was kept — so every fetch got the same 100 and
  kept 0. The bookmark now moves past everything fetched (build 742), with a log line "fetched N, kept M".

## 15:20–16:00: "they don't seem like one system … too wordy … free at night … add task is just a name" (build 744)
- One count: Home's TASKS callout is the Tasks header's count ("N left"), from `TasksBoard.left`.
- One money number on Home: the ring's "KSh 67" (today); the UP NEXT money row is gone (it said "840 left · ~280/day").
- The class's room on Tasks too ("COSC 464 · LAB 5"); the leave line reads "for COSC 464 · LAB 5".
- Two things at once: anything in SCHEDULE over a class is marked "· clashes with COSC 464" in red; a tap opens its
  sheet (move / delete) or Move / Not going.
- Undated to-dos are in Today's TO DO; dated ones not today are in Week until their day; ANYTIME keeps place errands.
- "+ Add task": a title, a day (Today, Tomorrow, the next five days), a time of day (morning/afternoon/evening), notes;
  `HomeViewModel.addTask` queues the task with its due and notes.
- Sleep back in the day: wind-down and sleep rows in SCHEDULE; Home's ring says "Bed 00:30 · wind down from 22:30" from
  wind-down to 05:00, and the "Free till …" line never runs past wind-down.
- Body's "SKYE · TONIGHT" advice is back (the coach's line, with its alarm).
- Shorter plan card on Tasks: "SKYE", the title, one reason.
