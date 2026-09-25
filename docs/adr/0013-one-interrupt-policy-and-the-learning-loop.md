# 0013. One interrupt policy, and the loop it learns from

Date: 2026-09-24
Status: accepted (implemented on `claude/jarvis-autonomous-engineering-4j4i6q`)

## Context

By 2026-09-23 the phone decided on its own, with two voices and two
gatekeepers: interventions (class, gym, budget, brief) passed an attention
check that read only the fused assessment; the phone's nudges (battery,
sleep, money) passed cooldown gates that never looked at what he was doing.
Neither learned from how he answered. Predictions (next place only) were
logged and scored but changed nothing. A held intervention was lost: its
state was stored as seen, so it never came back. Watch data was taken on
trust — a Health Connect read counted as "the watch was seen", and a heart
rate from the morning could be read at night as current.

Brian's brief of 2026-09-24 asks for one personal system that perceives,
understands, predicts, plans, acts, observes the outcome, learns and replans
— deterministically, with no model and no GPU, the future model sitting
above it and never becoming the source of truth.

## Decision

1. **One policy for interrupting** (`brain/Policy.kt`). Both voices go
   through `Policy.decide`: ACT / WAIT / SUPPRESS with the rule named. It only
   ever holds back; what may be said at all (permissions, confidence floors,
   the nudge gates, "stop this") is decided before it and is not weakened.
2. **The push is gated, not the pull.** A held intervention stays on the
   screen; a held nudge stays a card and is recorded locally as its action
   with `spoke = false, suppressedBy = "held:<why>"`. To the Dell it is sent
   as `DO_NOTHING` with `suppressed_by = "attention"` and the withheld action
   in the reasons — the Dell's own convention for silence. Held nudges do not
   spend the nudge cooldowns until he answers the card.
3. **Held is owed.** An intervention the policy holds is logged
   (`InterventionDeferred`) and weighed again every tick until said or
   overtaken.
4. **Every interruption is an experiment** (`brain/Outcomes.kt`), its result
   read from the event store, behaviour outranking taps. The landing rate by
   hour and attention state feeds the policy, only on six or more judged
   episodes; his own nags are never learned away.
5. **Forecasts change when Jarvis speaks, never facts.** A departure habit
   brings the heads-up forward; the leave time stays the plan. Every
   prediction names its kind and is judged (`brain/PredictionLedger.kt`).
6. **Watch readings keep their measurement time** (`brain/WatchFusion.kt`);
   `WatchState.connected` means the BLE link.
7. **Self-healing is bounded** (`brain/Watchdog.kt`): three tries an hour per
   recovery, doubling backoff, verified on the next run, escalated to SYSTEMS
   at most every six hours.
8. **The model boundary is two closed shapes**: `JarvisContext.toJson()` in
   (no Wi-Fi name, coordinates or message text) and `capture/Commands` out.
   A model's command outside the list is refused; its tier comes from the
   command, never the model.
9. **No Room schema change.** The database still migrates destructively,
   which would wipe the event log all of the above learns from. New state is
   new event types, DataStore keys, or in memory, until real migrations exist.

## Consequences

- One place to reason about "why did Jarvis say that / not say that": the
  verdict's rule and trail are in the event context.
- The Dell's decision log shows held nudges as silence with the gate named;
  its reward logic is unchanged.
- The learners need weeks of logging before they speak; until then the
  deterministic rules run exactly as before.
- Adding a table (for example a durable deferral queue) waits on real
  migrations.
