# 2026-11-19 · Redesign drop 1: BODY one screen

Canvas "Skye UI Redesign", page "Body · Health" (BodyToday). Page order unchanged: BODY ‹ HOME › TASKS › MONEY.

What BODY now shows, and where each number comes from:
- Header: date, watch battery and minutes since it last sent anything (`ctx.watch`), or WATCH NOT LINKED.
- Three rings: SLEEP = last night's minutes vs `SleepCard.TARGET_MINUTES` (7 h); TRAIN = today's ticked exercises
  of `ctx.workout` (only on a gym day; "Rest day" otherwise); MOVE = today's steps (watch + phone) vs `Body.stepsGoal`.
- LAST NIGHT tile: bed → wake, time past 23:00, WATCH (measured) / EST (from phone use) / NONE tag, bar vs 23:00–06:00.
- HEART tile: newest pulse today, LIVE only under 10 min, today's range and sitting pulse, today's line from `BodyLog.pulse`.
- GYM card (gym day only): name, planned time, ticks; opens to every exercise with its stated target. Tick/untick =
  existing `gymMark`/`gymUndo`. Move = the edit sheet on the gym block; Skip today = `blockNotToday`.
- LAST 7 DAYS: each night placed on the 20:00–12:00 axis (band = healthy 23:00–07:00), steps per day from
  `BodyLog` watch hours + phone samples (kept 14 days), trained = `ContextEngine.gymDoneDates` (now on `JarvisContext`).
  Tap a day for its numbers. A day with nothing read stays empty; nothing is filled in.
- Foot: phone battery, screen time, FIND WATCH (or LINK WATCH when not linked).

Dropped from the mockup because nothing real backs them: SAMPLE plan exercises, "[goal] steps".
The Comms Line under it is unchanged (spec §8).
