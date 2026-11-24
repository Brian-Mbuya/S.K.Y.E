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
