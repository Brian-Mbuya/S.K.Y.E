# Body and money drive actions (branch mvp-body-money, 2026-11-16)

Brian, 2026-11-15: "body and money data don't do a thing and the recommendations are hidden on their pages and they
never come up on the home screen." 2026-11-12: "Money and body must DRIVE actions, not be decoration."

## What was wrong (read in code, integration-2026-11-12 / build 638)

1. **Nothing body or money said ever reached HOME.** `Recommendations.place` puts only `critical` items on HOME
   (severity x urgency x certainty >= 4). Severity is `level - 1`. A short night, low steps or home-all-day notice is
   level 1 (severity 0), a large spend or low runway is level 2 / HIGH (1 x 2 = 2). Only "over this week's budget"
   (level 3) could ever score 4. Money tips are severity 1, urgency 0, so they score 0. Result: every body and money
   item sat in its tab's Comms Line, exactly what Brian saw.
2. **No act.** Every body notice and every money alert had only "Dismiss". Nothing he could tap changed the day.
3. **The planner ignored both.** `DayOptimizer` offered the gym after a 3-hour night and trips to the market or
   town with a day of money left. Sleep debt never moved tonight's bed.

## What changed

- `brain/LifeSignals.kt` (new, pure): one reading of body + money -> `Effects`: `shortNight`, `veryShortNight`,
  `bedTonight` (tonight's bed pulled forward by half the debt, 15-60 min, never before 21:30), `lowMoney` (runway
  under 2 days, or the week's budget gone), `dayCapKes` (what he has / 3, within his daily budget, floor KSh 50),
  and `why` with every number. `attach()` gives the alerts their acts.
- `JarvisContext.life`: **the interface for the day-planner thread (mvp-day-planner)**. Read `ctx.life`, never
  recompute sleep debt or money state.
- Two new answers, `CAP_TODAY` ("Cap today") and `EARLY_BED` ("Bed early"), on the short-night notice and on large
  spend / low runway / budget used up / over. Tapped from HOME or the notification, `InterventionReceiver.respond`
  saves them in `brain/LifeActions.kt` for that day only:
  - the cap becomes today's budget in `ContextEngine.money()`, so pace bands, runway and HOME follow it;
  - the earlier bed replaces tonight's bedtime in the context (only ever earlier), so wind-down and the evening move.
- `DayOptimizer`: a very short night (< 4h30) drops the gym offer and offers a walk instead; thin money drops trip
  offers to places where money goes (`World.Kind.spends`: market, town, eatery, stage).
- `Recommendations.place`: body/money get **one seat of their own on HOME** beside the two critical ones, when the
  item has an act or is serious and timely (severity >= 1 and urgency >= 1). Tips and guesses stay in the tab.

No UI files touched (the UI thread owns HomeScreen/HudPages/NeedsYou). HOME's existing `recEntries` already renders
`state.recs.home` with the acts as buttons.

## Research behind it

JITAI design (Nahum-Shani et al. 2016, Ann Behav Med, PMC5364076): an intervention is decision point + tailoring
variable + one option, delivered when the person is receptive. So: the signal (sleep debt, runway) is the tailoring
variable, the act (cap, earlier bed, walk not gym) is the option, and it lands on HOME, not in a tab he must open.

## Tests

- `LifeSignalsTest` (new): short / normal / yesterday's night, cap maths and floor, taken acts not re-offered, acts
  attached only to the right alerts, cap only lowers, bed only earlier (incl. a past-midnight bed).
- `RecommendationsTest`: a money item with "Cap today" gets the HOME seat; a dismiss-only low notice stays in BODY.

Not run here: this container has no Android SDK (dl.google.com is blocked by the proxy). CI (`ci.yml`, every push)
is the compile and test gate. Not built or installed on the phone: the Dell was offline.

## Gym: the normal week (second commit)

Brian: "just give me the normal gym work out for a week, this is the only thing you load in it". With no split of his,
`ctx.workout` was null, so a gym session opened with no exercises. `Routine.STANDARD_WEEK` (Push / Pull / Legs + Core
twice, Sunday rest, 8-12 reps: each muscle twice a week) now fills any day his own split or cycle does not cover, in
`RoutinePlanner.workoutOn`. His own split or cycle still wins. Test: `RoutineFormTest` (+1).

## Open

- Steps/pulse acts and a progress view are not in this branch yet.
- Sleep before bed: an "Earlier bed" does not yet move the wake alarm (the alarm stays his).
