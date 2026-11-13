# A class filed as a CAT, and Skye working out his mornings herself (13 Nov 2026) 🩹

Written for ChatGPT's review. Branch `integration-2026-11-12`. From Brian's message of 12 Nov 23:45 and his five
screenshots on build 631. He was angry, with cause. No chat lines are quoted; test lines are made up in the same
shape.

## What he showed, and what was true

| He said | What was true |
|---|---|
| "There's a class tomorrow yet look at what's in schedule" | The class group forwarded the conference invite for COSC 451, Fri 07:30. Skye filed **"COSC 451 CAT/test Friday 07:30"**: a CAT on his list, no class on his day |
| "you want me to give you when I sleep … that is Skye's job" | I had asked him for a bedtime and wake time. She has the data to work it out |
| "What does this open even do?" | The coursework card in NEEDS YOU had one button, Open, which only opened another page |
| "Since Sunday?!! who cares" | The coach tip "Finish what's carried over: X (since Sat), Y (since Sun)", daily |
| "supper at 19:00" at 23:39 | The meals tip named supper after supper had passed |
| "strip the to do stuff, just make everything task" | TO DO mixed meetings, deadlines, events and tasks with no label, most with no time or alarm |
| "did you even do anything with money and body" | No. Nothing in these three days touched them |
| "what about training the models" | Nothing has been trained. She has 13 labelled examples |

**The fix for the class did not reach his phone before 07:30.** The session ran out before it was built. That
miss is mine.

## What changed

1. **A meeting invite is the class, not a test** (`brain/ClassChanges.kt`). The reader's assessment rule fires on
   `cat | test | quiz | exam | assignment`. Read from the Dell's copy of the notification, the invite carried the
   unit, "When: Fri Nov 13 07:30:00 2026", and conference boilerplate. Now: a line that is an invite (`INVITE`:
   "join meeting", "you are invited", "web conferenc…", "meeting name", …) and only says "test" is the class at the
   time it gives (MOVED, or EXTRA on a day with no row). A word that can mean nothing else (CAT, quiz, exam) still
   makes it an assessment. A unit + a time + "use this link" is also the class (`LINK_CUE`).
   - *Honest note:* I did not see the invite's full text (the copy is cut at 400 characters), so "test" in its
     boilerplate is my inference. The test uses an invite of that shape. I did not confirm the new test fails on
     the old code.
   - A first version of this rule was too wide and broke two existing online-class tests; it was narrowed so lines
     without an assessment word go the way they always did.
2. **She learns his mornings from the phone** (`brain/Rhythm.kt`, `trusted`). A watch night under 3 hours is not a
   night. His watch held 83- and 169-minute copies ending 00:58 and 02:41 on five dates; those won over the phone
   and put "usual wake" at 04:55–05:15 while the phone saw 07:45–11:17. Used by `usualWake` and `proposals`.
3. **Three things removed** (`brain/Coach.kt`, `launcher/HomePage.kt`): the "carried over" tip; supper named after
   supper; the coursework card in NEEDS YOU.
4. **TO DO → TASKS, each card tagged** (`ui/HudDays.kt`, `ui/TaskKinds.kt`): MEET, DUE, TIMED or TASK, read from
   what the card already says. **This is a label only.** It gives no task a time or an alarm it did not have.

## Tests

- New: `MeetingInviteTest` (3), `WatchNightTrustTest` (4), `TaskKindsTest` (1). `CoachTest` updated: an old task is
  no longer a tip.
- Local, JVM in UTC: assemble, 1,126 unit tests, device-test compile: ✅ BUILD SUCCESSFUL.

## Measured on 631 before this change (battery fix from 12 Nov)

`batterystats`, 13:55 → 15:04 Fri: Skye 20 worker runs and **2 min 59 s of CPU in 69 minutes** (about 2.6 minutes
an hour; it was about 14). Screen-off drain 102 mAh an hour (was about 195). One short window with the screen
mostly off; a full day is still owed.

## Still wrong, not fixed here

- **The wrong rows are still on his phone**: "COSC 451 CAT Friday 07:30" and "COSC 472 CAT Friday 10:15". The code
  fix stops new ones; it does not remove these. He has been asked whether 472 was a real CAT.
- **Bedtime** still reads 21:30. With a true wake it should move, but that is unproven until it is on the phone.
- **Tasks are not yet typed objects** with their own time, alarm and editing. That is the next piece of work.
- **Money and body** still drive nothing.
- She has no picture of his term beyond dated deadlines and calendar events.

## Results

- CI run 43426858567 at ccbd7ce: ✅ server and android green.
- Release **0.2.local.633** (code 1508438) built from ccbd7ce and signed.
- **Not installed:** the phone was off USB when the build finished. It still runs 631. Nothing in this report has
  been seen on the phone yet.

## Correction, same day: the wake fix did not work on the phone, and why

633 was installed at 15:56. Her dump still read **`usual wake 05:15`, bed 21:30**. The watch-night rule was real
but was not the cause.

With the watch set aside, `usualWake` falls back to `wakePerDay`: "the screen first lit at or after 04:00". On the
nights he is still up at 04:00 his screen is lit, so that proxy reads about five. Meanwhile the nights she already
keeps from his touches (`BodyLog` "phone") had it right on the same dump: up at 09:16, 10:05, 07:43, 06:05.

**Fix:** `RhythmAnalytics.witnessed` gives one night per date, a believable watch night first, else the phone's
night, and `ContextEngine` passes that to `usualWake`. The screen proxy is now only the last resort for a date with
neither. Test added that reproduces 633's 05:15 and expects 09:15 from the witnessed nights.

Brian also answered: **COSC 472 Friday 10:15 was a real online CAT.** She read that one correctly. Only the COSC
451 row was a misread.

Lesson for me: I reported a root cause from reading code and one dump, and built on it without reproducing it.
The phone disproved it in one read.
