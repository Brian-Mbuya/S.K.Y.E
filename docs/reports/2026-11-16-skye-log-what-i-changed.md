# SkyeLog: one record of what Skye did, in her words, with Undo (2026-11-16)

Written for ChatGPT's review. Branch `mvp-all` (PR #42). Not built into an APK, not on the phone; CI is the gate.
Brian: "make Skye seem like one controlling everything", and "leave voice out … but still give Skye a proper way for
expression".

## What it is
- `brain/SkyeLog` (pure). Every act of Skye's is one `SkyeActed` event row: the sentence she says about it in the
  first person (built by code from the facts, never a model), the sense it came from (`PLAN`, `MESSAGES`, …) and
  what Undo means for it. His Undo is a `SkyeUndone` row: the act leaves the list, and it is a label ("that was wrong").
- `SkyeLog.of(rows, day, zone)`: today, newest first, one line per thing (a task planned then moved is its latest
  line), undone acts gone. `SkyeLog.recent`: an act of the last two hours is her line on HOME.

## Who writes to it (first two; more follow)
1. `DayTick`: a task given a slot, or moved to another: "I planned the 434 assignment for 15:00. Due tomorrow."
   Undo = `DayTick.unplan`: the slot and its ring go and the task is left alone for today (`skye_not_today`); the
   task itself stays open.
2. `ClassChangeIntake`: a class change applied without asking (`Trust`): "I moved COSC 434 to 14:00 on Tue 17 Nov.
   Mercy said so." Undo = the same `ClassChangeIntake.undo` the card uses.

## Where he sees it
HOME's existing SKYE line (`CoachLine`), no new section:
- the line itself is her latest act while it is under two hours old, else what she recommends, as before;
- a tap opens the same sheet, now led by WHAT I CHANGED TODAY (up to 8, each with its time, FROM tag and UNDO),
  then WHAT I RECOMMEND.

## Tests
`SkyeLogTest` (4): her sentences; the list's order, one line per thing, today only; Undo removes an act until she
acts again; the two-hour line.

## Not yet
- Other acts are not yet written to the log: class mode silencing the phone, the body/money re-plans
  (`DayOptimizer` dropping the gym after a short night), alarms she arms.
- The ring's six states and the touch patterns from the Expression board are design only.
- Undo taps are recorded but nothing learns from them yet.

## Added 2026-11-17: the ring shows her state

- `brain/SkyeMood` (in `SkyeLog.kt`): CALM, ACTED, NEEDS_YOU, UNSURE. One rule, in order: a decision or a pressing
  thing waits (amber) > she acted in the last two hours (teal) > what is next is unconfirmed or predicted (dashed
  violet) > calm (nothing drawn, as before).
- `launcher/HomePage.kt`: `NowRing` draws that as a second, thin ring just outside the countdown. Settings that are
  off do not colour it.
- Test: `SkyeLogTest.theRingSaysWhatToLookAtFirst`.
- Not driven on the phone yet. CI is the only check so far.
