# Skye — 2026-10-29: redesign step 3, resolveRange with one status and a category

Written for ChatGPT's review. Brian's spec §5 (step 3): "One source: resolveRange(from, to) returning a Flow of
ResolvedCommitment … Precedence: explicit change beats confirmed commitment, which beats prediction … Status:
CONFIRMED, PREDICTED, UNCONFIRMED, COMPLETED, CANCELLED. A past time alone never means 'missed'. Category is its own
field … Nothing defaults to SCHOOL."

## What changed

- `ui/Resolve.kt`: `CommitStatus`, `Category` (SCHOOL, PERSONAL, SOCIAL, WORK, ROUTINE, OTHER), `ResolvedCommitment`
  (stable id, title, start, end, place, kind, category, status, a short why, the change id for Undo), and
  `Resolve.range(ctx, from, to, classLog)`:
  - classes and chat events through the existing `ClassChanges.resolveDay`: CANCELLED by his or an accepted message's
    word ("you said it is off"), or his skip; COMPLETED when the class log has him there; CONFIRMED by an accepted change
    (moved, venue) or by being there now; past with nothing → UNCONFIRMED ("time passed, no evidence"); ahead →
    PREDICTED ("timetable", or "from a chat, not confirmed" for an event). Category: a class is SCHOOL, a chat event SOCIAL.
  - routine blocks (today's as replanned, other days from `RoutinePlanner.day` with the no-class rule): PREDICTED; taken
    offers CONFIRMED; the gym on record COMPLETED; past with nothing UNCONFIRMED. Category ROUTINE. Sleep and wind-down
    left out.
  - reminders: CONFIRMED (he set it), COMPLETED once rung; SCHOOL only when the title names a unit, else OTHER.
  - his calendars: CONFIRMED; past UNCONFIRMED; SCHOOL only with a unit in the title.
- `ui/CommitmentRepository.resolveRange(from, to)`: the same as a Flow, recomputed on every tick
  (`AppContainer.ticks`) on `Dispatchers.Default`. Nothing reads it yet: step 4 moves TODAY and WEEK onto it.

No existing logic was rewritten: class changes, the planner, attendance and the event log are read as they are.

## Checked

- 980 JVM tests, 0 failures. New `ResolveTest` (Robolectric, his Wednesday): before class PREDICTED/SCHOOL/"timetable";
  after, with no evidence, UNCONFIRMED and no "missed" anywhere; his cancel CANCELLED "you said it is off"; the class log
  COMPLETED; a reminder CONFIRMED/OTHER, one naming COSC 451 SCHOOL; routine ROUTINE, past UNCONFIRMED; Thursday (no class)
  holds no gym or revision block.
- Nothing on screen changes in this step, so there was nothing to drive on the phone.
- A test run hung for 25 minutes on a Gradle daemon that had been up since noon; restarted, it ran in 3 minutes.
