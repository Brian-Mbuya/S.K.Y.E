# Tasks redesign: task cards (2026-10-29)

Brian: compact task cards with a checkbox, title, progress, details that open in place, and quick actions; checklists and
structured tasks, the workout first. No new task system.

## What changed
- `ui/TaskCards.kt` (from the WIP commit): `TaskCard`, `TaskStep`, `TaskCardActions`, `checklistSteps`, `workoutSteps`,
  `timedSeconds`. A step with a timed target ("3 × 45 s") gets a countdown on the card.
- `Row.steps`: a task row carries its checklist (`Checklists.of`, same store as before), filled where task rows are built.
- `HomeActions`: `step`, `addStep`, `later`, `skip`, wired to the existing `tickItem`, `addItem`, `editTask` (date →
  tomorrow, time cleared, notes kept) and `skipTask`.
- TODAY's TO DO draws each task as a `TaskCard`. Coursework with a worked-out day keeps its Confirm / Change row. Coursework
  gets its kind as the tag and no Tomorrow / Skip / Add a step. Done still goes through the "Done / Not yet" confirm.
- The gym row is a `TaskCard` with the workout as steps: tap a step for done (tap again to undo), "Skip step", open by
  itself while the gym is live. Done and Edit open the gym's own sheet (the gym row is a fixed block, not a task).
- Colour tokens in `ui/Hud.kt` (bg #050505, orange #FF791A, text #F2EEE8, muted #96918B, lavender #B69AFF).

## Found on the phone and fixed
Ticking one gym step before the gym had started took the whole gym block (and its card) off the day: any ticked
exercise counted the day's gym as done. `ContextEngine` now counts a session that has started but not ended as under way,
not done. Checked on the phone (0.2.local.558): tick → the card stays at 1/5; untick → 0/5.

## Storage, offline, restarts
Nothing new is stored. Steps are the existing Checklists file, keyed by title; tomorrow and skip are the existing task
edit and skip. All of it is local.

## Tests
`TaskCardsTest`: timed targets in seconds and minutes, reps not timed; the first open checklist item is the current step.

## To check on the phone
Tick a task; open a card, add a step, tick it; Tomorrow; Skip; the workout's step done / undo / skip and the timer; kill
the app and reopen: steps kept.
