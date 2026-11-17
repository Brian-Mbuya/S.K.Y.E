# mvp-all takes build 644's work and removes the doubles (2026-11-17)

`integration-2026-11-12` gained beb6178 (her diamond face, receipts, one row per thing, online meetings stay home),
shipped as build 644. `mvp-all` (PR #42) had built three of the same ideas separately. This merge keeps one of each.

## What was doubled, and what stands

| Idea | integration (644) | mvp-all | After this merge |
|---|---|---|---|
| "No trip" for a meeting with no place | `ScheduleEngine.remote` (night from 21:00, plus words like zoom/virtual) | `Links.noTrip` (night from 20:00) | `remote` = the words, then `Links.noTrip`. One night rule (20:00 to 06:00), in `Links`. |
| What she did today | `Receipts` + `ReceiptsLine` ("I did N things today") | `SkyeLog` + a list with UNDO inside the SKYE line's sheet | One list: `ReceiptsLine` shows both records, newest first, UNDO on the acts that can be taken back. The SKYE sheet lists only recommendations. |
| Her state | the diamond (`SkyeMark`) | the ring's second line (`SkyeMood`) | Both, same four states. The SKYE line's diamond shows DID when her line is something she just did. |
| One row per thing | `Resolve.oneEach` on TODAY and WEEK (what is drawn) | `Things.ledger` in the shadow (what is stored) | Both. The shadow check reads the stores before `oneEach`, so it still counts the real duplicates. |

## Files

- `brain/Schedule.kt`: conflict resolved as above; the travel reason says "online" or "no place named".
- `launcher/HomePage.kt`: conflict resolved; `CoachLine` no longer takes `onUndo`; `ReceiptsLine` gets `state.skyeLog`
  and `onUndoAct`.
- `ui/ReceiptsLine.kt`: takes `acts` and `onUndo`; private `Did` row.

## Checks

- No test was changed. `RemoteMeetingTest`, `MilestoneGapsTest`, `ReceiptsTest`, `OneEachTest`, `SkyeLogTest` and
  `ThingsTest` all keep their assertions. CI is the gate; the screen code cannot be compiled outside it.

## Not done

- Build 644 on the phone does NOT contain `mvp-all`. The one-day planner, body and money actions, gym week, the
  record with Undo, the ring states, the ledger shadow and the push budget reach the phone only after PR #42 is merged
  and a new build is made.
- The two records still write differently ("Made a task from..." and "I planned..."). One grammar is a later pass.
