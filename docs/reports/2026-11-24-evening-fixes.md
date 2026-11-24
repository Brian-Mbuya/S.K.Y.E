# 2026-11-24 evening — class chat reader, library vs campus, safe to spend, Tasks plan

Brian's reports (15:56–16:20) and what changed:

1. **"We might have cosc 434 physically at 4pm, stay tuned"** never became anything: `ClassChanges.detect` had no rule
   for "we (might) have <unit> … at <time>" / "physically" / "in person". New `HAVE_CLASS` rule: a move when the unit
   meets that day, an extra class when it does not; "might" keeps it unconfirmed (Consequence's hedge).
   Test: `ClassChangesTest#we might have a class physically at a time is that class, today`.
2. **At the library, Skye said free / campus**: 15:59 LIBRARY (wifi print), 16:18 CAMPUS (GPS spot), 17:42 LIBRARY. His
   library spot (r=150) sits inside campus (r=150); a ±20 m fix nearer campus's centre won. `PlaceResolver.resolve`
   now prefers a place whose centre lies inside another of his places when the fix is within it.
   Test: `HardPlacesTest#a fix inside the library on campus is the library, not campus`.
3. **Safe to spend** (his ruling): every payment counts, small sends included (`Money.isSpend`; the KSh 100 / third-send
   rule is gone), and safe to spend is what is left of the period's budget: budget − spent − set aside
   (`MoneyPlan.left`). On his phone: KSh 1,200 − 170 = KSh 1,030. Hero reads "SAFE TO SPEND · KSh 1,030 · LEFT OF 1,200";
   "How does Skye know?" says so. The daily cap still uses the daily target.
4. **Tasks Today**: SCHEDULE now includes the blocks he took (offers, gym, revision), and Today shows one Skye card: the
   TASKS plan, else Skye's next free-stretch offer (ADD / Not now, then Undo).

Not done yet (next): task-slot rings (the ledger shows coursework placed this morning with alarms=0), trigger-based
advice converging on Home (body, money, day), "Google Meet Meet" cut off in the ring.

## Later (builds 723–724)
5. **"1200 till Saturday"**: `MoneyPlan.endsOn` — a weekly budget can last until a chosen day (period = the 7 days
   ending on it). MoneySetup has "LASTS UNTIL" chips (Sunday = none). Test `MoneyPlanTest#aWeekCanEndOnSaturday`.
6. **Skye quiet all day** (his ruling: advice only when triggered, and everything converges on Home): the advice the
   triggers already raised today (body:phone-long, body:rain-ahead, budget:day APPROACHING, body:day) never reached Home
   because it was too quiet to push (`speaks` needs an urgency) and Home showed only pressing items and decisions.
   Now quiet BODY / BUDGET / RAIN / WATCH / SUGGEST / ADJUST interventions are Home cards (`QUIET_ON_HOME`), hunches
   included, after anything pressing, one at a time, kicker "SKYE · BODY / MONEY / WEATHER / …". No new pushes.
7. **Task rings stopped** (ledger: coursework slots placed with alarms=0): `DayTick.tick` armed a slot's ring only when
   it started more than 5 minutes ahead, and the planner places work at the next quarter hour, so many slots were pinned
   with no ring and never armed again. Now a slot still running ≥10 min gets its ring at its own minute (a minute just
   passed rings at once), and a pin left without a ring is armed on a later tick while the slot is ahead.

## 20:40–21:10 (builds 727–729): "Home doesn't speak, Tasks still empty"
8. **Tasks shows Skye's plan**: today's placed blocks still ahead ("SKYE'S PLAN · TODAY", time, until, why); when
   today's are done (evening), tomorrow as Skye would plan it now (`DayTick.tomorrow`: the same planner from his usual
   wake, tomorrow's classes from the timetable + accepted changes as fixed commitments), bedtime first. A preview: nothing
   is pinned or rung from it. Seen on his phone at 21:04: 07:15 COSC 428 work, 08:15 COSC 434, 09:15 a task, 19:00.
9. **Money pacing on Home**: UP NEXT money reads "KSh 1,030 left · ~N/day to <end>"; a "today's share" card when today's
   spending reaches three quarters of today's even share of what the period had left this morning (his own spending is
   the trigger). The old daily-budget alert (KSh 150 a day, from before MoneyPlan) no longer shows once he set a plan:
   on his phone it said "Over today's budget by KSh 20" beside KSh 1,030 left.

Not done: COSC 464's CAT tomorrow has no time, so the planner placed no revision for it; gym/leisure offers depend on
the offers engine finding a free stretch.
10. **COSC 464's CAT tomorrow got no revision**: a CAT with no date was handed to the planner with no due, so it ranked
    nowhere. Now its weekday words give its day (`CourseworkBook.inferredDay`, "…Wednesday" → the next Wednesday) and a
    CAT is a two-hour "Revise <unit> for the CAT" block (an assignment stays one hour of work). Known risk: a CAT never
    ticked off would be read as next week's too; tick it off when it's done.

## 22:50–23:20 (builds 732–733): two class-chat lines missed
11. **"COSC 428 Kesho 8am. Get ready to present your group project"** (21:59) became only a task: the rep's bare line
    rule failed because of the second sentence. `ClassChanges.detect` now also reads the first sentence alone.
    Test `ClassChangesTest#the rep's line with more after it is still the class at that time`.
12. **"Cosc 464 cat 2nd dec"** (17:30) became "COSC 464 CAT/test Wednesday · no due date yet": the reader had the date,
    but `MessageIntel` only made an `at` from a time, so the date was dropped and build 730's weekday guess read it as
    tomorrow. A CAT with a date and no hour is now that day at 08:00. Test `ClassChangesTest#a CAT with a date keeps its date`.
13. `ClassChangeIntake.catchUp`: once per build, the last day's group lines are read again (each on its own day); what
    is on record is not proposed twice. On his phone it added #85 ASSESSMENT COSC 464 2026-12-02 and #86 MOVED COSC 428
    2026-11-25 08:00, both applied (class group, trusted).
14. `MovedClassRings.reconcile`: class rings come from the Dell's timetable and never hear of a change read on the
    phone, so an accepted move or extra class today/tomorrow now gets a phone ring an hour before its new start, and the
    Dell's ring for that unit that day at another time comes down. On his phone: "COSC 428 at 08:00" rings Wed 07:00;
    "COSC 428 at 10:00" (Wed 09:00) is gone.
