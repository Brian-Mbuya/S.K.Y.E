# Travel room around classes and events (2026-12-02)

**What Brian said:** "how tf is that going to work … walking to there is like 15 min" — the planner
put a task right up against a lecture or a meeting, as if he could be in two places with no walk.

**What changed:** `DayPlan.build` now keeps 15 minutes (`TRAVEL_MIN`) free before and after anything
he has to go to: a class, an event, or a routine block that names a place. Home, Zoom, Meet and
"online" are not away, so they get no walk. Tasks are placed in what is left.

**Tests:** `DayPlanTest` 24/24. Three expectations moved by the walk: a task after a 10–12 class now
starts 12:15, after a lesson ending 12:30 starts 12:45, and after a 9–10 meeting starts 10:15.

**Not yet:** the walk is a flat 15 minutes. The real time between two named places
(`TravelTimeEstimator` over his trips) is used for the gym already; the planner should use it too
once both ends of a gap have a place.
