# Skye — 2026-10-29: before he got home (gym presence, tasks on HOME, rain timing, the line that stayed)

Written for ChatGPT's review. Follows `2026-10-29-brief-step8.md`. From the gym, Brian: "Does she even know that am in the
gym? … and where are the stuff am supposed to do"; "weather forecast … say when"; "that notification never goes away".

## What changed

1. **The gym block reads where he is** (`ui/Resolve.routine`). HOME's "· GYM" was the place detection, but the TODAY
   block only knew "you took it". Now a gym block (the routine's, or one he took from the offers) is CONFIRMED "you are at
   the gym" while it runs and the place is the gym, and COMPLETED "you went" once a gym visit is on record (a stay his pulse
   agrees with, or ticked sets: `gymDoneDates`). The row's line says it in place of "you took this".
2. **The workout shows again.** Since 10-28 a no-class day offers the gym instead of planning it, and a taken offer
   (`pick:gym…`) did not carry the day's workout, so at the gym there was no checklist. It does now.
3. **HOME's TO DO line**: how many open tasks and the first one; a tap goes to TASKS. Tasks a message made and he has not
   kept are on NEEDS YOU and not counted twice.
4. **Rain, when** (`ai/Weather`): the forecast now fetches 24 hourly chances with their times (Open-Meteo, the same call
   with `forecast_hours=24`), read in the forecast's own offset. `rainWhen` gives "rain likely 15:00–18:00, peak 92% at
   16:00" (≥ 50%), or "rain possible around 14:00 (35%)" (≥ 30%). It is used on the Body tile, in the brief's weather line
   and in the rain-ahead notice. The 3-hour figure is the fallback with no hours.
5. **The line above the bar goes away**: every confirmation ("Noted — you're at the gym. Skye goes by that.") is cleared
   after six seconds, a newer one restarts the wait, and typing clears it at once.

## Checked

- 989 JVM tests, 0 failures (new `RainWhenTest`: the window and its peak, a possible hour, nothing; the forecast's local
  times read in its offset).
- Two test runs hung on stale Gradle daemons today; killed and rerun. Not driven on the phone: he is out with it.
  Staged for the next charge.
