# Her face, her receipts, one row per thing (2026-11-17)

For ChatGPT's review. Branch `integration-2026-11-12`, after 42e97a9 (handoff + timetable OCR merged; Dell rebuilt from it).

## Why
Brian, 2026-11-16 evening: "go, turn everything to an A grade … naaa SSSS grade"; "leave voice out since it's robotic but
still give Skye a proper way for expression, analyse the UI and UX for that"; "you do you, everything else is a go".
The analysis and the design are in `docs/design/2026-11-17-skye-expression.md`. In short: on one HOME screen she spoke in four
places with four styles, never said what she had done, never showed she was unsure, and showed raw readings on task cards.

## What changed (phone)
- **`ui/SkyeMark`**: her face, the diamond, with five states (calm, thinking, needs you, did something, unsure). Used by the
  Comms Line (hollow when a recommendation is a GUESS) and HOME's SKYE line.
- **HOME "Noticed:" → "I noticed: …"** with her unsure face, two lines instead of one cut-off line.
- **Receipts** (`brain/Receipts`, `ui/ReceiptsLine`): "I did N things today ›" on HOME, from the event log only (tasks she
  made from messages, classes she marked on from a group, places she named, things she fixed). His own acts are never hers.
  A tap lists them with their times. Read by type (four `ofType` queries), refreshed every ten minutes.
- **File task wording:** "Posted as a file; I read it as work for you." (was "It may be work to do; it was posted as a file.").
- **Online, not campus** (`ScheduleEngine.remote`): a roomless chat meeting at night (21:00–06:00), or one whose name says
  online/virtual/zoom/meet/teams/call/link, is joined from where he is: no trip, no margin. 16 Nov: the roomless 22:00 COSC 482
  group meeting had him leaving for campus at 21:47.
- **A unit chat is never a person** (`ChatPlans.UNIT_CHAT`): "See COSC 434 GRO" came from a class chat read as a one-to-one.
- **One row per thing** (`Resolve.oneEach`): the same thing heard from a chat, a reminder and the calendar is one row on
  TODAY and WEEK (same day, within 45 minutes, most of the shorter title's words shared). His word (done, off) speaks first,
  then the calendar, the timetable, a reminder, a chat's event, the routine. The kept row takes a room it lacked.

## Tests
`RemoteMeetingTest`, `ReceiptsTest`, `OneEachTest` (new); `ScheduleEngineTest`, `DaySimulationTest`, `ResolveTest`,
`ResolveDayTest` rerun: all pass locally (JVM). The full suite runs in CI; the phone build ships only on green.

## Not done / next
- Haptic meanings (leave now / heads-up / done): Android fixes a channel's vibration at creation, so it needs new channel ids
  and his per-channel settings would reset. Held for his word.
- The three-sentence brief, task-card verdicts as labels (the "Not a task" path exists), the voice gate (one place that decides
  what she says, with a daily budget), money goals and "Help Skye learn".
- Not yet seen on the phone: everything above (needs the OTA build).
