# One optimal day — planner core (2026-11-16)

Branch `mvp-day-planner`, cut from `integration-2026-11-12` (build 638).

## What Brian asked (2026-11-15)
Kill the to-do checklist. Tasks and the routine are ONE optimized day. Deadlines and the truly important stay
apart: the important ones show on HOME as Needs you and on the circle. If he doesn't follow the plan, Skye asks why
and tells him the repercussions.

## Problems found in the current code
1. Three lists, one with no time: routine blocks (`RoutinePlanner` + `AdaptivePlan`), timed commitments
   (`TaskTimes`, classes, events) and the TASKS list in `HudToday`. An untimed task was never scheduled, so it
   never happened (13 piled up by 11-13).
2. `DayOptimizer` only *offers* 3 things per day (study, gym, walk); it never places his own tasks.
3. Nothing judges a skipped slot: `AdaptivePlan` silently pushes revision/gym round the day; `CheckIns` asks
   "Done?" only for habits and dated tasks, with no "why" and no consequence.
4. "Important" is not defined anywhere: NEEDS YOU is fed by interventions of every loudness.
5. COSC 434 CAT not ticking: already fixed on integration by 9915f3b (build 636), not touched here.

## What this adds (pure Kotlin, no UI changes)
- `brain/DayPlan` — the one list. Fixed entries (classes, events, routine, timed tasks) stay put; every open task
  and piece of coursework is placed into the best free stretch by a readable score (due-ness, age, coursework,
  starred), quarter-hour aligned, never in the past, never over a class, never over his gaming hours, never past a
  due it must beat. Max 6 placed; the rest are `unplaced` with a reason (never silently dropped). Each placed entry
  says why ("due tomorrow · waiting 6 days") and whether it rings (work for a deadline within 48 h).
- `brain/Important` — what reaches HOME: a deadline within 48 h or overdue, a class/event within 3 h, a deadline's
  work whose slot has started, anything starred. Max 3. `marks()` gives their angles on the 24 h circle.
- `brain/FollowThrough` — a placed entry (or gym/revision) whose slot ended up to 90 min ago and isn't done gets one
  ask: "Skipped: X?" with answers Doing it now / Too tired / No time / Forgot / Not needed, and a concrete
  repercussion (free minutes left before the due vs minutes needed, days since gym, nearest CAT vs hours sat).
  Never at night, never in class, never about a meal. Each answer maps to a small `Lesson` for the planner.
- `ui/OneDay` — builds all three from what HOME already has; `HomeUiState.oneDay` carries it for the UI thread
  (PR #35 / mvp-ui) to draw. No composable was edited.

## Tests
`DayPlanTest`: 14 tests, all green, compiled and run with kotlinc 2.2.21 + JUnit 4 in the cloud (Google Maven is
blocked here, so the full Gradle suite could not run; CI is the gate).

## Not done yet / honest status
- Not built into an APK, not on the phone: the Dell was offline and is not polled.
- The follow-through asks are in state but not yet pushed as notifications; the receiver for their answers
  (`missed:` prefix) and alarms for placed entries are the next commit.
