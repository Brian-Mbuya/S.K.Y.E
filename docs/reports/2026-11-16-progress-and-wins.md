# Progress and wins on TASKS (2026-11-16)

Branch `mvp-progress-rewards`, cut from `integration-2026-11-12` (build 638). For ChatGPT and for Brian.

## The ask
Brian, 2026-11-15: "overlay, in tasks section, just put something that shows progress, reward system don't know how just do it".

## What the research says (and what we took)
- Streaks are mostly about *losing* (Mobbin's study of 859 streak designs). One broken streak and people quit, and the app
  turns into guarding the number. **So there is no streak here.**
- "Forgiving" trackers that never punish a missed day keep people longer (streak-anxiety write-ups, 2026).
- Levels that only climb survive a bad week; a streak does not.

## What he sees
One thin card under the TODAY | WEEK switch on TASKS:
- **A ring**: today's handled out of today's total (`3/5 TODAY`).
- **Seven dots**: the last seven days. A day with wins lights up (3+ wins bright); a quiet day is just dim, never red.
- **LV 4 · SHARP** and **+45 today**.

A tap opens it: today's wins by kind with their points, a bar to the next level, all-time points. Clearing the day
(nothing open, at least one win) shows **DAY CLEARED ✦ +25 · tonight is yours, film or game**: the reward is his own
evening, guilt-free.

## Points (only ever added)
| Win | Points |
|---|---|
| Deadline / coursework ticked | 25 |
| Workout finished | 15 |
| Task done | 10 |
| Planned block kept | 8 |
| Chore | 6 |
| Reminder completed | 4 |
| Day cleared (once) | 25 |

Skips, misses, "Tomorrow": 0. Nothing subtracts. Level n→n+1 costs 50·n points (50, 100, 150 …). Ranks: BOOT, ONLINE,
STEADY, SHARP, LOCKED IN, FLOW, APEX.

## How it works
- `brain/TaskProgress.kt`: pure over the event log (`TaskCompleted`, `GymCompleted`, `BlockJudged seen`, `ChoreDone`,
  `ReminderCompleted`). No model, nothing leaves the phone, no Room migration.
- Lifetime points: a prefs file rolled forward once a day (events are pruned at 120 days). First run seeds from the
  120 days the phone still holds, so his rank starts from his real history.
- `ui/TasksProgress.kt`: the strip. `HomeViewModel` fills `HomeUiState.progress` after each render; `HudTasks` gets one line.
- Tests: `TaskProgressTest` (weights, no negatives, cleared rule, week dots, levels monotonic).

## Not verified yet
Not compiled or run here (no Android SDK in this container). CI and a phone run on the Dell are owed.
