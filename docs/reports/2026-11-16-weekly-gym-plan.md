# A normal gym week, loaded into Skye (2026-11-16)

Written for ChatGPT's review. Branch `mvp-gym`, off `integration-2026-11-12` (phone build 638). Not built
into an APK, not installed. Brian (2026-11-15): "gym, just give me the normal gym workout for a week, this is
the only thing you load in it and i don't know how".

## What he gets

A four-day **upper/lower split**, each half of the body trained twice a week. It is the standard
recommendation for someone past the first months of lifting: twice-weekly frequency per muscle, 3-4 sets per
exercise, 6-15 reps, compound lifts first, isolation after.

| Day | Workout | Exercises (sets x reps) |
|-----|---------|-------------------------|
| Mon | Upper A | Bench press 4x8, Seated row 4x8, Seated shoulder press 3x10, Lat pulldown 3x10, Barbell curl 3x12, Triceps pushdown 3x12 |
| Tue | Lower A | Squat 4x8, Romanian deadlift 3x10, Leg press 3x12, Calf raise 4x15, Plank 3x45 s |
| Thu | Upper B | Overhead press 4x8, Incline dumbbell press 3x10, One-arm dumbbell row 3x10, Lat pulldown 3x10, Lateral raises 3x15, Hammer curl 3x12 |
| Sat | Lower B | Deadlift 3x6, Bulgarian split squat 3x10, Leg curl 3x12, Calf raise 4x15, Hanging knee raise 3x12 |

Wednesday (Rotaract evening), Friday (his no-gym day since 2026-10-07) and Sunday (church) are rest days.
About 70 minutes a session.

## How it works (no new screens)

The plumbing already existed: `Routine.gymCycle`, `RoutinePlanner.workoutOn` (a missed day carries forward to
the next gym day) and the workout card in TODAY whose steps are the exercises (`HudDays`, `GymSession`). Only
the plan itself was missing. Changes:

1. **`RoutineSeeds.weeklyGymPlan()` / `stated20261115()`** (`sensors/Routine.kt`). The four workouts, loaded
   once into the routine as a cycle.
   - A split or cycle he typed himself is never touched.
   - Skye's own 2026-09-22 Push/Pull/Legs proposal (Mon-Fri at 06:00, an hour he never rose for) is replaced.
   - His own gym days, start hour and length stand. Defaults apply only where he has none: Mon, Tue, Thu, Sat;
     17:00; 70 min.
   - A day he marked no-gym is never added.
2. **`SensorWorker.seedWeekly`**. Runs the seed once (pref key `stated_2026_11_15`) and writes a
   `RHYTHM_ADJUST` event. This is the same pattern as the 09-28, 10-01, 10-07, 10-10 and 10-19 seeds.
3. **`RoutinePlanner.gymWindow` bug fix**. A stated hour outside the gym's own hours made the whole day drop.
   For example, 17:00 on a Saturday open 9-13 gave no gym at all. Now the session moves inside the opening
   hours: never before opening, finished by closing.

Unchanged: the gym never goes over a class (the existing `gymWindow` class logic moves it after the class, at
least 30 min clear of the next). The plan can still be edited in Settings → GYM → Split, which now shows it.

## Tests

`WeeklyGymPlanTest` (new, 9 cases):
- the plan's shape;
- every exercise has a target;
- his plan stands, and the old proposal is replaced;
- his hours and days stand;
- Friday stays empty;
- the JSON round-trips;
- Saturday fits in 9-13;
- a class at 16:00-18:00 moves the gym after it;
- a missed Monday carries Upper A to Tuesday.

**Not run here.** This cloud container can't reach Google's Maven, so Gradle can't build. CI on the
branch is the first gate, and then the phone.

## Still to prove on the phone

- After the update, the routine has the cycle.
- Settings → GYM shows the split text.
- Monday's TODAY shows "Gym — Upper A" with six ticking steps.
- The block moves after a class announced over 17:00.
