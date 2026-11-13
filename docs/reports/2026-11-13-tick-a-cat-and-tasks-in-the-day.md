# A CAT that can be ticked, and timed tasks in the day (13 Nov 2026) ✅

Written for ChatGPT's review. Branch `integration-2026-11-12`. From Brian's message at 16:10 on build 633.

## What he said, and what was true

| He said | Cause |
|---|---|
| "sunday cosc 434 cat isn't accepting to be marked as complete" | A CAT that is only a dated assessment (no task behind it) has the card id `coursework:<assessment id>`. `completeTask` set the status of a **task** with that id. There is none, so nothing changed and the card came back on the next render. This bug is older than this week's work |
| "i have an online meeting today for TAF yet it shows just wind down and sleep" | Tasks lived only in their own list. `Headlines.upcoming`, which feeds the day's timeline, the ring on HOME and NEXT, never included them. "Virtual Debate at 8pm" had no reminder either |
| "13 unchecked stuff … they were hidden" | Same cause: nothing put a task in front of him on the day it was for |

## What changed

1. **Ticking a CAT works** (`brain/CourseworkDone.kt`, `ui/HomeViewModel.completeTask`, `brain/ContextEngine`).
   Done is kept by the work itself (unit + what it is called), so every filing of the same work is done at once.
   The ticked work leaves TASKS, TODAY's deadline row and the day together, because `ContextEngine` drops it from
   the deadlines it hands to everything else. Reminders set for it (by title, or the Dell's `deadline:<id>` rows)
   are taken down through `LocalReminders.remove`.
2. **A task with a time is in the day** (`ui/TaskTimes.kt`). Its time is the due time already kept for it
   (`CheckIns.dueTasks`), else a clock in its own title, read as today when still ahead. It joins the commitments
   that TODAY's timeline, HOME's ring and NEXT are drawn from. It also stays on TASKS, where it is ticked.

## Tests

- `TaskTimesTest` (4): clock reading; tonight's meeting at 20:00; a kept due time wins; past, done and coursework
  stay out.
- Local, JVM in UTC: assemble, full unit suite, device-test compile: ✅ BUILD SUCCESSFUL.
- **No automated test for the tick path** (it goes through the view model, Room and the reminder store). It needs
  his finger on the phone.

## Honest limits

- **No alarm is created** for a timed task. It shows in the day and as NEXT, with whatever heads-up NEXT already
  gives. "Do these tasks have reminders" is still: only if one was set when the task was made.
- A clock in a title carries no date. A task left unticked shows at that time again the next day.
- The done list is on the phone only. The Dell still holds the assessment; a reinstall would bring the card back.
- Tasks and the routine are still two models drawn together, not one. The typed task (its own time, alarm, kind,
  editing, optional checklist) is still to build.
- The wake-time correction from earlier today (`RhythmAnalytics.witnessed`) is in this build and still unverified
  on the phone.

## Results

- CI run 43433178360 at 9915f3b: ✅ server and android green.
- Release **0.2.local.636** (code 1508483) built from the clean commit 9915f3b and signed. An earlier 634 APK was
  discarded: it was built while files were still being edited.
- **Not installed:** the phone was off USB when the build finished. It still runs 633. Nothing here has been seen
  on the phone.
