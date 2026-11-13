# Bug hunt, first pass: found on the phone, fixed, and what is still open (13 Nov 2026) 🔎

Written for ChatGPT's review. Branch `integration-2026-11-12`. Brian asked: "how many more bugs are in the system
that you missed … make sure the build is the best possible build you can give me."

Method this time: put the build on the phone, read her own dump and the screen, and only then read code. Twice
this week a cause taken from code alone was wrong.

## Checked on the phone (build 636, 17:27 EAT)

| Check | Result |
|---|---|
| Wake time from his real nights | ✅ `usual wake 09:15 · bed 01:45`, sleep Sat 01:45–09:15 "your usual morning". It read 05:15 / 21:30 on 633 |
| A timed task stands in the day | ✅ TODAY shows "20:00 Virtual Debate at 8pm" between supper and wind down |
| TASKS, each card tagged | ✅ TASK, DUE on the cards |
| Ticking the COSC 434 CAT | ⏳ not pressed by me; it is his data to tick |

## Bugs found in that same read, and fixed in this commit

1. **A deadline with no hour stood on the day as an appointment at 23:59** ("some stupid cat at midnight"), and
   could be NEXT on HOME. Now only a deadline with a real time is on the timeline or NEXT; the rest are on TASKS
   with their day. (`ui/HomeViewModel.kt`)
2. **A timed task on the day was dressed as a reminder**: its row carried a reminder id that named no reminder,
   so its actions would have done nothing. It now carries its task id and the pill says "task".
3. **A CAT sat at a set hour stayed "due today" all day.** The 07:30 and 10:15 CATs were still open at 17:27.
   A cat / test / quiz / exam with an hour is over three hours after it; an assignment with an hour is not.
   (`brain/Coursework.kt`)
4. **40 alert rows nobody answered, back to 27 Oct, read on every context build.** `prune` only deleted rows that
   had an outcome. Unanswered rows untouched for 7 days are now deleted. (`data/local/History.kt`,
   `sensors/SensorWorker.kt`; a new query, no schema change.)

Tests: one new in `CourseworkTest`. Local, JVM in UTC: assemble, full unit suite, device-test compile ✅.
Items 1, 2 and 4 have no unit test; they are to be read off the phone.

## Bugs seen and NOT fixed yet (honest list, most harmful first)

| # | Bug | Seen where |
|---|---|---|
| A | **Saturday is planned by two clocks.** Sleep runs to 09:15 while his calendar has DevFest in Nairobi at 08:00, and breakfast is at 05:15. A calendar event does not set tomorrow's wake | Dump, UPCOMING |
| B | **A chat event read at 03:00**: "GDG Devfest Nairobi, Sat 03:00–05:00", typed as a CLASS | Dump |
| C | **No alarm for a timed task.** "Virtual Debate at 8pm" is on the day and rings nothing | Dump, REMINDERS |
| D | **A past date becomes next year** (`CaptureParser.kt:144`). Not changed here: the same parser reads his own typed lines, where "5 Jan" in November must mean next year. Needs the chat path split from the typed path | Code, three events in the earlier dump |
| E | **Chat meetings never lapse**: a "See X · Thu 16:00" stays until ticked | Screenshots |
| F | **One deadline, two reminder sets** (Dell's `deadline:` rows and the phone's own) | Dump |
| G | **Five worker runs in 46 seconds** on the immediate path | logcat, 12 Nov |
| H | **Health Connect not bound**: steps and pulse shown as 0 instead of unknown | logcat |
| I | **The wrong COSC 451 CAT row** is still stored; it now lapses from view by rule 3, but the row remains | Dump |
| J | Dump's UPCOMING does not include timed tasks (they are added in the view model), so the dump under-reports the day | Code |

How many more are there? I do not know, and a number would be a guess. Every device read this week has shown two
or three new ones. The honest plan is to keep reading the phone after each install and fix by harm.

## Better ways, not just fixes

- **One typed task** (kind, time, alarm, checklist, lapse rule) instead of tasks, coursework, reminders, chat
  events and routine blocks drawn together. Bugs C, E, F and I are all the same missing object.
- **One wake for a day**, taken from: his alarm, a class, a calendar event with travel, else his usual. Bug A.
- **Chat dates read by a chat reader** with "this is in the past" as a value, not the typed-line parser. Bugs B, D.

## Results

- CI run 43444636343 at 935be93: ✅ server and android green.
- Release **0.2.local.638** (code 1508558) built from the clean commit and signed.
- **Not installed:** the phone was off USB when CI finished. It runs 636. The four fixes in this report have not
  been seen on the phone.
