# Skye — 2026-10-28: "no classes" is done, wake follows his mornings, NEEDS YOU holds chat tasks, MONEY filled in

Written for ChatGPT's review. Follows `2026-10-28-tabs-scaffold.md` (bc17204). Brian's message at 01:05, from his phone:
he told Skye "no classes tomorrow" and the classes were not crossed off; Skye told him to sleep because he had to be up
for a 06:00 gym ("I've never even woken up that early, is Skye even learning"); the day should be replanned with no
classes; "See Peggy" sat at the bottom of TODAY's To do; MONEY was bare; and the tab strip should go.

## What his phone showed (USB dump, 01:05)

- `task 336b2fad pending «no classes»`: the line was saved as a task. Only the phone's model could read a "not going to
  class" line, and it gave no label in time, so the rules saved it.
- Routine: gym MON–FRI 06:00, wake target 06:30 — the seeded default routine, not times he stated. The plan read
  `sleep 22:10–05:40 · up at 05:40 (the 06:00 gym)`, and a 05:40 "Wake up" alarm was in his Clock app.
- Two SLEEP_NOW nags at 23:40 and 00:50 ("Bedtime was 22:10").

## What changed

1. **"No classes tomorrow" is done at once, with no model** (`brain/NotGoing.plainly`, `capture/CaptureViewModel`). Only
   the unmistakable shapes: "no classes …", "skip/cancel my classes …", "not going to class …", "I won't attend
   classes …", "hakuna masomo …". A unit named ("no class 428") is a class change and goes the old way; a question
   ("is there no class tomorrow?") is not this. Each class gets his Skip, which writes CANCELLED, so it is crossed off
   with Undo. Lines the rules cannot place still go to the model and are asked back.
2. **The days read exactly** (`NotGoing.days`). "Tomorrow" is tomorrow alone; before, it was today..tomorrow and would
   have skipped today's classes too. "On Friday" is Friday alone; "until/by/this week" still run from today. The day
   base is `DayReference.baseFor`, so "tomorrow" said after midnight while still up is the coming morning.
3. **The wake follows his real mornings** (`sensors/Routine.kt`, `RoutinePlanner.keeps`). A stated wake target, or a
   gym hour, more than 45 minutes before when he really gets up (`usualWake`, the watch and the screen over a fortnight)
   no longer sets the wake. The gym moves to half an hour after his real morning, and it sets the wake only on a class
   day; on a day with no class it is an offer, never a reason to be up early. A class still sets the wake. Rhythm's
   "Move your wake to …?" proposal is unchanged.
4. **Tasks read off a message wait on HOME** (`launcher/HomePage.needEntries`, `notifications/KeptTasks`). Each task
   with a message origin is a NEEDS YOU card ("FROM A MESSAGE", who and when) with **Keep** and **Not a task**. Keep
   takes it off NEEDS YOU and leaves it on his list; Not a task deletes it and records the reading as wrong.
5. **MONEY** (`sensors/MoneyInsight.kt`, `ui/HudDays.HudMoney`): under the balance and the week's budget bar, from the
   last 28 days of his ledger: the last seven days as bars (a day over the daily budget in red), his usual day (the
   middle half of his days with messages, and the median), when he spends (morning/afternoon/evening/night shares and
   the peak hour), where it goes (top three, and fees), and tips. Each tip names its number and is said only when
   the number holds: a part of the day with ≥45% of spending, small buys under KSh 100 that are ≥25% of it, fees ≥ KSh
   50 (a till costs him nothing), Fuliza used twice or more, today above his usual range, one payee taking ≥30%.
   Reversals and one-offs over 10× the daily budget are left out, as the budget does.
6. **Tab strip removed** (Brian: "i know what goes where"); `SafeArea.Top` back to 64dp. The four pages stay.
7. The USB dump's NOW line also prints his usual wake, to check the wake rule on his phone.

## Checked

- 959 JVM tests, 0 failures (4 new: `NotGoingTest` plain lines and day spans, `MoneyInsightTest` × 3).
- Release 0.2.local.520 built and signed.

## Not yet checked

- **Not installed or driven on his phone.** The Dell restarted at 12:16 (power) and Docker did not come back, so
  staging failed, and the phone was not on USB. Owed: typing "no classes tomorrow", the wake line in the dump, a
  chat task on NEEDS YOU, MONEY with his real ledger.
- His usual wake may be null after the reinstall (few mornings recorded); then rule 3 has nothing to compare with and
  the 06:30 target still applies. The dump will say.
- The 05:40 alarm already in his Clock app is his to switch off; Skye cannot remove a Clock app alarm.
- A day with no classes still plans revision as a block rather than an offer; not changed here.
- The "no classes" task from last night is still on his list.

## Follow-up, driven on his phone (0.2.local.521/522, 13:20–13:40)

- The Dell had restarted at 12:16 and Docker Desktop stayed off; started it, the server came back healthy.
- HOME: no tab strip; "See Peggy" showed under NEEDS YOU as FROM A MESSAGE with Not a task / Keep.
- "no classes today" answered at once, but the classes were only skipped, not crossed off: the bar's Skip went
  through `InterventionReceiver` only. Fixed: both Skip paths now write his CANCELLED through one `crossOff` helper.
  On 0.2.local.522 COSC 428 and 435 show struck through with Undo on HOME.
- "delete no classes" went to the message reader and came back as two "Unconfirmed: … no class?" cards. Any
  "delete/remove X" is now an edit (reminder by name, else the task); it answered "Deleted — no classes".
- MONEY on his ledger: the week bar, last 7 days (Tuesday over budget in red), when he spends (evening 58%, peak
  17:00), where it goes and fees. His usual-day range is hidden: the ledger holds two days since the reinstall.
- The dump says `usual wake null`: too few mornings since the reinstall, so tonight still plans up at 06:30 (the
  seeded target) until a few mornings are recorded.
- Still open: with no classes the day was replanned as fixed blocks (gym 13:39, revision after it). Brian wants a
  no-class day to hold offers he approves; not built yet.
