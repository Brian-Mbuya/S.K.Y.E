# The junk day and the bare gym line (2026-11-17)

Written for ChatGPT's review. Branch `claude/day-plan-gym`, off `integration-2026-11-12` (8ae576b). Brian, 15:59 on
build 686, with screenshots: "So this is the most optimized day Skye came up with … am doing none of that … wtf is
going to the gym like that, I thought u made gym checklists".

## What his phone said (the 686 dump, 16:04, read over USB, not committed)

- Three open coursework tasks (COSC 482 project 1, COSC 482 group work, COSC 428 assignment) showed as **nine**
  "Work on …" rows: 16:45, 17:45, 19:30, 20:30, 22:00, 22:30, 23:30 and 00:30. Every one was a REMINDER row, and all
  but one were `reminder:<dell id>:<time>`, the Dell's copies.
- His stored night: wind-down 21:30, bedtime **02:30**. The planner's day ended at bedtime, so work went in after wind-down.
- His stored routine has the four-day gym plan (PR #40) with TUE at 17:00, but ROUTINE TODAY had no gym block at all.
- The one-ledger shadow said "0 disagreements": it only calls two rings a double when they are within 10 minutes.

## Causes

1. **Rings Skye could no longer find.** DayTick arms a phone reminder for each planned task and remembers it by row id
   (`local:<uuid>`). The reminder is also queued to the Dell; when the Dell's window carries it back, the phone's row
   gives way to the Dell's copy (one alarm, never two: `ReminderDao.replaceWindow`). The id Skye remembered was gone,
   so (a) her own ring was no longer filtered out and became a fixed thing in the plan, (b) the task's slot clashed with
   it and was moved ("I moved Work on COSC 482 …", "I did 9 things today"), and (c) the old ring could not be removed
   because `byId(local id)` found nothing. Every sync left one more ring. TODAY lists every reminder, so he saw them all.
2. **Work placed up to bedtime.** `DayTick.build` passed `windDown = null` to `DayPlan.dayEnd`, so the usable day ended
   at his stored 02:30.
3. **No gym on a day with no class.** The 2026-10-28 rule "a day with no class holds the gym and revision as offers"
   counts timetable classes only. The static timetable was removed on 11-03, so every day was "free" and the gym block
   was taken off every day, in ContextEngine (today), Resolve and Headlines (other days). The PR #40 plan was loaded but
   never shown.
4. Raw chat lines as titles: coursework work was "Work on " + the whole message, with "(posted in Saif's group …🠩".

## Changes

- `brain/SkyeRings.kt` (new, pure): a ring is known by **what it is**, its words and minute, not its row.
  - `short(title)`: drops "(posted in …)", symbols and emoji, and cuts at a word (48 characters).
  - `work(cw)`: "Work on " + short title.
  - `isSkyes`: one she wrote down when she armed it, or her coursework wording ("Work on" + a unit). His own reminders
    never match.
  - `orphans(rings, slots, made)`: her rings at no slot of hers today, or a second ring for one slot.
  - `ringFor`: the ring already at a slot (so the Dell's copy is reused, not doubled).
  - `gym(title)`: his words for the gym.
- `brain/DayTick.kt`:
  - pins now keep the slot's words;
  - rings Skye arms are written down (`skye_day_rings`, two days);
  - a slot already rung is not armed again;
  - **every tick takes her stray rings off the phone and the Dell** (`LocalReminders.remove`, which queues the Dell's
    delete too). On 686's day that removes the five extra rings and keeps one per task;
  - the planner never treats her own rings as things in his day;
  - **work ends at wind-down** (today's wind-down block, else the routine's), never at a late bedtime.
- `ui/OneDay.kt`: short titles for coursework and tasks.
- `ui/HomeViewModel.kt`: TODAY and NEXT leave out stray rings until the next tick removes them.
- Gym:
  - `ContextEngine`, `Resolve` and `Headlines` no longer drop the gym on a day without a class; revision is still an offer then.
  - A gym he took from the offers takes the session's title and workout, and the block gives way to it, so there is one gym.
  - His own "going to the gym" reminder or task within 3 h of today's session is not a row of its own: the session's row
    stands for it, with "Gym — Lower A" and its exercises (the existing workout card). The reminder still rings.

## Tests

- `SkyeRingsTest` (6): his chat line made a row; the rings on his phone today (nine rows: five go, one per slot stays,
  his own untouched); a ring known by words and minute whatever its row, and the phone's row kept over the Dell's copy;
  a slot already rung is not armed again; his words for the gym; work stops at wind-down, not at a 02:30 bedtime.
- Run locally with kotlinc 2.2.21 and JUnit: 5 of 5 pass. The wind-down test needs `DayPlan` (Android imports), so CI
  runs it, along with everything that touches Room, ContextEngine and HOME.

## Not done, and limits

- The one-ledger shadow still would not call these rings doubles (different times). Step 2 should add "a ring for a
  thing the plan holds at another time".
- His stored bedtime is 02:30, against the 23:00 target he gave on 11-03. That is his routine's data; this change does
  not touch it.
- Proof is on the phone: after install, TODAY should show three "Work on" rows before 21:30, one each, and a
  "Gym — Lower A" block on Tue/Mon/Thu/Sat with its exercises.

## Tests changed

Two tests pinned the 10-28 rule that a day with no class has no gym block: `NoClassDayTest` (two cases) and
`ResolveTest` ("nothing defaults to school"). They now pin only revision as the offer on such a day. The gym on his
gym days is his own plan (11-16), and with no timetable every day counted as "no class", so keeping the old assertion
would keep the bug. CI caught both on the first run (1222 tests, 3 failed).

## Second pass, after 691 went on the phone (19:04)

691 was installed over USB. The first dump was taken before its first worker tick, so the rings 686 had left were still
there. It showed a new case: his task "going to the gym right now" (its own 17:15 reminder had passed) had become an
untimed task. Skye placed it as work and armed a ring for it each time the slot moved: 20:00, 21:00, 23:00 and 00:00.
686 armed those rings, so 691's written list of the rings it made doesn't have them.

- `OneDay`: a task in gym words is never placed as work. The gym is the routine's block, with its workout.
- `DayTick`: a future pin for something no longer in the plan is dropped (done, or never hers to place), and its ring
  then counts as stray. A ring whose words are a task she pinned today counts as hers, which covers rings from before
  691.
- Tests:
  - `SkyeRingsTest`: rings from before 691 for a task she pinned are found by its title, and his own reminders are left
    alone. Locally 6 of 6 pass.
  - `NoClassDayTest`: his plan's gym block is on a Tuesday with no class, at 17:00, with its exercises. This runs in CI
    only.
- Note: the week's plan carries a missed session forward. Tuesday shows Lower A only if Monday's Upper A was done. If
  not, Tuesday is Upper A.

## Third pass: the planner's own logic (Brian, 19:27: "the tasks left for today are so illogical")

The alarm bug aside, the planner was doing what it was written to do, and that was wrong. It placed every open
piece of coursework, an hour each, in the first free stretches before wind-down, whatever the time of day and however
far off it was due. After the gym on a Tuesday evening, that meant two pieces with no date (COSC 482 project 1, group
work) and an assignment due in 9 days (COSC 428), back to back at home until 21:30. That breaks his own rule that he
studies only at the library or Hillside, in the day (2026-10-11).

`DayPlan` rules now:
- **Urgent** coursework (due within 72 h) is placed as before. If it is due within 24 h it may take the evening.
- **Not urgent** coursework (no date, or due further off) gets **one piece a day**, the best scored, and only in the
  **day: it ends by 19:00** (`STUDY_UNTIL`). The rest go unplaced with a reason ("no date yet — one piece of coursework
  a day, another day").
- A slot given before these rules that breaks them (an evening pin from 691) is let go, and DayTick's stray-ring pass
  removes its ring.
- Tasks that are not coursework (errands, calls) are unchanged.

So tonight (19:27) nothing more is placed: all three are listed with why. Tomorrow one piece goes in the day, the
dated assignment first.

Tests (`DayPlanTest`, 24 of 24 locally, with a stub for `RoutineItem`):
- an evening is not filled with coursework that can wait, and an old evening pin is let go;
- one not-urgent piece a day, in the daytime, the dated one first;
- work due tomorrow still gets the evening.
