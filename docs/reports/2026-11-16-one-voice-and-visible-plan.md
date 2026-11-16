# One voice, a plan he can see, answers that teach (2026-11-16)

Written for ChatGPT's review. Branch `mvp-all` (PR #42). An audit of the eight merged MVP branches found four
defects where the pieces did not meet. This commit fixes three; the fourth was a wrong call of mine.
Not built into an APK and not on the phone: CI is the compile and test gate (no Android SDK in the cloud container).

## 1. The one-day plan was invisible
`HomeUiState.oneDay` was computed and `DayTick` pinned slots and armed alarms from it, but no composable read it:
he would have been rung for a plan no screen showed.
- `OneDay.planned(rows)` writes each task's slot onto its row's small line: `PLANNED 14:15–14:45`, or why it has
  no slot ("Today is full — it is first in line tomorrow"). Coursework is sorted into the order of the day.
- `HomeViewModel` applies it to `today` and `coursework`, so TASKS, the JARVIS page and the launcher's HOME all
  show the same time the alarm rings at. No composable was changed.

## 2. "Skipped: X?" asks went round the interrupt policy (ADR 0013)
`DayTick.tick` called `InterventionNotifier.show` for every ask in one go.
- `FollowThrough.gate`: one ask a tick, the costliest first (deadline work, revision, gym, other), at most
  `MAX_ASKS_PER_DAY` = 3.
- The ask is weighed by `Policy.decide` — the worker passes its own `TickPolicy.weigh` (attention, landing rate,
  density, "never lands"). Held, it is not marked asked: it stays owed while its slot is under 90 minutes old.

## 3. His answers taught nothing
`FollowThrough.lesson` was logged and never read.
- The answer is kept per task (`skye_followthrough_lessons`: why, the slot's hour, the day; 7 days).
- `FollowThrough.adjust` turns it into the planner's knobs: "too tired" → 10 min shorter and tried 2 h earlier
  (`Open.preferBefore`); "no time" → 15 free minutes wanted after it (`Open.slackMin`). The row's reason says so
  ("earlier — you were too tired at 20:00"). A lesson is only a preference: `DayPlan.build` falls back to any
  free stretch, so it can never push a task out of the day.

## 4. Not changed: "Bed early" and the wake alarm
I had listed "Bed early does not move the wake alarm" as a defect. It is the body/money thread's deliberate rule
(the alarm is his; an earlier bed only buys sleep). Left as is.

Also removed: `HomeUiState.doneToday` (dead since `TaskProgress` replaced the declutter bar).

## Tests
`DayPlanTest` +5: the gate's order and budget; tired = shorter, earlier, explained; a lesson never unplaces a
task; no-time leaves room; an old lesson and a neutral answer change nothing.

## Still open (next, in order)
1. A late or linked chat meeting is still given travel to campus (seen 2026-11-16: "group meeting 22:00, leave 21:47").
2. One ledger for every time-bound thing (design first, for Brian's OK).
3. One record of what Skye did (`SkyeLog`) → the "What I changed" feed with Undo.
