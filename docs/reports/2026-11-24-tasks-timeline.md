# 2026-11-24 — Tasks: from a list of boxes to the v3 timeline (K1)

Brian, looking at build 709: "why is tasks so dead".

## What was wrong (screenshot from his phone, 12:04)
- Every row was the same grey box: nothing said what is on now.
- "See Tracy" twice: once at 21:00, once undated.
- Tags cut off with planner notes: "Routine · until 14:30 · libr…", "PLANNED 10:45…".
- The bottom half was the open coursework list, not today.
- The clash card sat after the list, not at its time, with only "Noted".

## Now (SkyeTasks.kt)
- The current item (on now, else the next one ahead) has a light edge and a light chip, as on the board.
- His routine rows that are not on now or soon (Supper) are plain lines, no box.
- `tidy()`: an undated row with the same title as a timed one is dropped; same title at the same time is one row.
- `shortMeta()`: one short tag, never "PLANNED …"; "until HH:mm" only while a non-class row is live.
- The gap line says how long it is: "45 min free — Skye suggests …".
- The clash sits in the timeline at its time: "Two events clash · Pick the one you are going to", two choices, then
  "Clash solved · Kept …" with Undo and Done (the same `collisionEntry` and `EventDrops` as Home).
- Coursework moved under WEEK.

## Checked
Robolectric render of the prototype world (docs/design/screens/v3/app/TasksDark.png) matches the board's rows.
Build 710 is signed; the phone was off USB when it was ready, so it is not installed yet.

## Still open
- K4 quick check-in ("Did yesterday's COSC 434 block happen? Yes / Partly / No") is not built.
