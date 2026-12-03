# 2026-11-24 — Body rebuilt to the v3 board (B1–B6)

Brian: "body also had a redesign … strictly check the artifact and follow it".

- Header: BODY + the watch chip (watch icon, dot, label; tap opens Settings): green "LINKED · 64%" (heard ≤30 min),
  red "NOT SEEN 2H", grey "PHONE ONLY" (`BodyBoard.watch/watchLabel`, `BodyBoardTest`).
- One verdict line: "SKYE Rested, but slept late." (`BodyBoard.verdict`).
- Three tiles SLEEP / STEPS / HEART (value, thin bar, note; HEART has the live dot while linked, "resting 58", or
  the age when lost; with no watch HEART is a dashed "+ Add a watch" to Settings; SLEEP says "estimate"). The chosen
  tile has a 2 dp edge in its colour and picks the chart: Last night strip with "▲ usual 00:40" (median bedtime of two
  weeks, new `Body.usualBed`) + Last 7 nights bars with avg; Steps · 7 days with avg; Heart today line from the watch's
  log (new `Body.pulseDay`) with the resting line dashed, 00:00 … NOW.
- Gym card: "Gym · Upper A · 16:45", "n of 6 done", OPEN ▼ / HIDE ▲, the exercises with ticks; opening hides the
  chart. Nudge: when Skye has a free stretch for the gym today, "Free at 17:00. Move it there?" MOVE → "Moved." UNDO
  (moves back). With no session today but a gym offer: "Gym then?" ADD → UNDO (`HomeViewModel.undoTake`).
- Removed (not on the board): the gauges card, the SKYE · TONIGHT tip, the subhead line.
- Not matched yet: the board's "Skipped twice. Move to Sat 14:00?" wording (needs a count of skipped sessions);
  "Phone until 02:20" shows only when last night was read from the phone.

Render: docs/design/screens/v3/app/Body.png against reference/Body.png. Phone: not installed yet (phone off USB).
