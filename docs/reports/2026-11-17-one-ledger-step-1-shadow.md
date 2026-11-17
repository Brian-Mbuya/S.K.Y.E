# One ledger, step 1: the shadow (2026-11-17)

Branch `mvp-all` (PR #42). Design: "Skye: one ledger design" (2026-11-16). This is step 1 of 5. Nothing the user can
see changes in this step.

## What was built

- `brain/Things.kt` (pure Kotlin, no Android):
  - `Thing`: the ledger row. Fields: id, type (class, CAT, deadline, meeting, task, reminder, errand, routine, film),
    title, unit, start, end, due, place, status, source (you, message, calendar, Skye), evidence, alarms, slot,
    replaces, plus `from` (which old places hold it), `noDone` and `private`.
  - `Things.ledger(rows, now)`: makes one ledger from the rows of the six old places. Three rules, in one place:
    1. a reminder that names a thing, up to 120 minutes before it, is that thing's alarm, not a thing of its own;
    2. two rows about one subject at one time (30 minutes), or due on one day, from two places are one thing; the
       stronger source's facts stand (you > a message > the calendar > Skye);
    3. what is left over is a finding.
  - Findings: `TWICE` (one thing held in two places), `TWO_ALARMS` (two rings within 10 minutes for one thing),
    `TWO_TIMES` (one routine block at two times on one day), `NO_DONE` (an assessment nothing can tick off), `STALE`
    (a chat's meeting that ended over a day ago and is still open).
  - A finding names a calendar event as "a calendar event", never by its title.
- `brain/ThingsShadow.kt`: reads classes and chat events (3 days back to tomorrow), today's routine, reminders,
  calendar events, tasks, coursework, errands and today's planned slots into `Thing` rows; runs the check once an hour
  on the worker's tick; writes a `LedgerCheck` event only when the set of findings changes; keeps "clean since <day>"
  for step 5's one clean week.
- `brain/Dump.kt`: new section "ONE LEDGER (shadow: nothing reads it yet)" with the counts, every finding and every
  thing. Read over USB with the usual `dumpsys` command.
- `sensors/SensorWorker.kt`: one line, after the day tick.

## One change from the design

The design said step 1 adds the `things` table. It does not, yet. In the shadow every row is derived from the old
places on each check, so a table would hold nothing that is not rebuilt an hour later, and a database migration is
the riskiest part of this work on a phone whose learning lives only in Room. The table arrives with step 4, when
things are first written to the ledger. Step 1's purpose, counting the duplicates and orphans that exist today, is
met without it.

## Tests

- `ThingsTest` (10 tests): the subject of a title; a reminder becomes a class's alarm; a CAT with two sets of
  reminders; an evening-before ring is not a double; one reminder set twice; a timeless task takes its reminder's
  time; one meeting in a chat and the calendar; a dated CAT and its task; the gym at two times; an assessment nothing
  can tick; a chat meeting never closed; the signature is order-free.
- Run locally with a standalone Kotlin compiler (2.2.21) and JUnit: 10 of 10 pass. `ThingsShadow`, the dump and the
  worker line need Android and are checked by CI only.

## Not done, and limits

- Not on the phone. No real count of his duplicates exists until this build is installed and the dump is read.
- The check does not compare against what HOME draws; it compares the old places with each other.
- It does not check that a timed thing has an alarm at all (classes are announced by heads-ups, not reminders, so
  that check would be noise today).
- The task table does not record who made a task, so every task's source is "you" in the shadow.
- Step 2 (replay of 12 Nov and the DevFest Saturday) is next and needs recorded inputs from the phone.
