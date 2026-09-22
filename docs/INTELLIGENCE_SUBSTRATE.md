# The intelligence substrate (2026-09-22)

The pre-GPU pass that turns Jarvis from a pile of features into one loop:

```
PERCEIVE → UNDERSTAND → PREDICT → PLAN → ACT → OBSERVE OUTCOME → LEARN → UPDATE CONTEXT → REPLAN
```

Everything here is deterministic, on-device, and JVM-tested. No LLM. The future
model plugs in at `JarvisContext.toJson()` and reasons over the structured read
below — it never becomes the source of truth for the timetable, place, money,
watch state or event times.

## What was built (all behind the one context, no second store)

- **UNDERSTAND — `brain/Assessment.kt`.** Fuses screen, place, motion, watch HR,
  time, class and gym signals into a read on **movement / sleep / activity /
  availability**. Every read carries a **confidence** and a **`Provenance`
  (OBSERVED / INFERRED / PREDICTED)** and its evidence — an inference never
  silently becomes a fact. Kills "screen-off = asleep": sleep needs several
  signals to agree, and movement (travel) overrides it. Wired into
  `JarvisContext.assessment` and onto the model boundary (`toJson`).
- **ACT / attention — `brain/Interruptions.kt`.** An intervention must *earn*
  the interrupt against the assessment: urgent always cuts through; asleep →
  only urgent; occupied (class/gym/travel) → only what's about that activity or
  HIGH urgency. Wired into `SensorWorker`; a held nudge is recorded as
  `INTERVENTION_SUPPRESSED` (outcome `made_irrelevant_by_context`).
- **PREDICT — `brain/Predictor.kt`.** Learns next-place from the observed
  place-transition history (daypart-aware, needs samples + a clear favourite),
  as a `PlacePrediction` with confidence. Wired into `SensorWorker` as a loop:
  `PREDICTION_CREATED` each stable state, judged on the next arrival
  (`PREDICTION_CONFIRMED` / `PREDICTION_WRONG`) — so accuracy is measurable and
  a prediction never mutates a fact.
- **Money — `sensors/Mpesa.kt` fix.** A Fuliza-funded purchase counts as
  **spending** (Fuliza is only the funding source); the debt is tracked apart
  from the cash. Fixed the combined-message case that logged the purchase as a
  non-spend Fuliza row.
- **OBSERVABILITY — `brain/Diagnostics.kt`.** An explainable health read
  (signal freshness, watch, link, learning, prediction accuracy) — "Watch data
  stale for 18m", not "watch error". Substrate for a diagnostics screen.
- **Home** surfaces the read as one restrained line ("Reading you as
  travelling · 60%"), shown only for a confident *inference*, never for what the
  kicker already states.

## Invariants pinned by tests (160 JVM tests, all green)

1. No flexible block the planner places overlaps a fixed class (`RoutineConstraintTest`).
2. Asleep/occupied suppresses ordinary interventions; urgent always passes (`InterruptionsTest`).
3. Fuliza spending always counts as spending (`MoneyTest`).
4. Sleep/activity reads require multiple signals and carry confidence (`AssessmentTest`).
5. Travel is never read as sleep (`AssessmentTest`, `SimulationTest`).
6. A prediction never mutates a fact; verdicts drive accuracy (`PredictorTest`).
7. The whole loop is reproducible from a simulated timeline (`SimulationTest`).

## Not done in this pass (honest backlog)

- Rolling adaptive planner that *explains* why a flexible block moved (Phase 8) —
  the planner already protects fixed classes; the "why it moved" narration is owed.
- Travel-time forecasting beyond the existing `TravelTimeEstimator` medians (Phase 6).
- Real Android Activity Recognition / geofencing to replace the inferred movement
  proxy with observed motion (Phase 25) — movement is INFERRED (honest, low-ish
  confidence) until then.
- A dedicated Insights/Diagnostics screen and the broader home redesign (Phase 17/26).
- Day-end memory consolidation with decay (Phase 15).
- Wiring watch BLE HR into the assessment's `heartRate`/freshness end-to-end on device.
