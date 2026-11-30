# Audit fixes (2026-12-01)

Fixes for the 30 Nov audit, on `claude/skye-final-design`. Evidence for every bug is the phone's own dump on build 746
(Mon 30 Nov 23:19) and the Dell's database.

## Money: the period is learned from when money comes in

Brian, 1 Dec: "Skye should learn by himself where money comes in." His money arrives from one person on no fixed day
(27 Oct, 31 Oct, 9-11 Nov, 14-16 Nov, 28-30 Nov), so neither a Monday nor a Sunday week fit him.

- New `sensors/MoneyPeriod.kt` (`MoneyPeriods.of`): his main source is whoever sent the most over 90 days; their sends
  of at least half his weekly budget (never under KSh 500) are pay-ins; pay-ins within 2 days are one arrival. The period
  starts the day the latest arrival came and runs for the median gap between arrivals (3-31 days). His budget is spread
  over those days. Fewer than 3 arrivals: his plan's own window stands. Late money runs the period on day by day.
- On his real data: source John Kamau, arrivals 27 Oct, 31 Oct, 9 Nov, 14 Nov, 28 Nov, gap 7 days, this period
  Sat 28 Nov to Fri 4 Dec, budget 1,200.
- `MoneyView` (Money page and HOME) and `Money.summary` (the alerts) now count the same period. They had counted
  Sun-Sat and Mon-Sun.
- One budget card at a time: the period's card, else the day's (a HIGH "over today's budget" card fired every day 24-30 Nov).
- SAFE TO SPEND's "LEFT OF" line has its own row (it was clipped to "LEFT OF"), and says "M-PESA HAS KSh N" when the
  balance is below what the budget says is left.

## A moved class moves the night around it

COSC 472 moved to Tue 10:30 (accepted), but Skye planned bed 22:15 and wake 05:45 off its old 07:00 slot, and kept the
Dell's "COSC 472 at 07:00" ring.

- `ClassChanges.applyWeek`: the context's day slots now carry every accepted change for the coming week, not only
  today's. Tomorrow's wake in `HomeViewModel`, `DayTick` and `Why` reads the day with its changes.
- `MovedClassRings.reconcile` now runs every worker tick outside the Dell's try block. A failed Dell call (Tailscale off
  28-30 Nov) had skipped it.

## Clash card

- Events read from a chat carry their change's id as their key (`event:<id>`). Picking the other event of a clash now
  declines that change (status ignored) so the plan, rings and tabs drop it together; Undo accepts it again.
- The card says what happened: "is off your day", or "is a class, so it stays on your timetable". "From your calendar"
  only when both events are.

## Chat readings

- A model's event reading needs a clock time in the line itself and a day from today to 60 days on
  (`MessageIntake.eventBacked`). An Instagram link had become "Their Coffee Time fellowship" Tue 13:00.
- A yearless date that passed in the last 90 days stays this year (`CaptureParser.upcoming`): late-read posts had become
  events in 2027.

## Quieter

- The charge nag holds after two dismissals in six hours, even at a socket, until the battery drops a band
  (10 charge nags in one day; all 137 rewarded nudges of this kind negative since October).
- No "last night" dated today before 05:00, and a watch night that ended under an hour ago waits for the rest of its
  sync (`BodySense.nights`). Body said "last night 2h27" at 01:58 from a half-synced watch night.
- HOME's ring says "Bed now · it was 01:50 · up 09:20" once bedtime has passed, not "Bed 01:50" at 01:56.

## Places

- A Wi-Fi print names a place only with a clear lead (twice the next place's agreeing access points, or 4 more), and holds
  5 minutes like a spot. GYM, ROTARACT and HOSTEL had swapped every 6-30 minutes, logging gym visits.

## The Dell out of reach

- The Tailscale and sync findings are now the first card on HOME (priority 3, "SKYE · THE DELL"); they sat eighth.

## Dead code

- Removed `server/app/selfdev/` (722 lines, 0 imports) and its test, `brain/Receipts.kt`, `ui/TaskKinds.kt` and their
  tests. `ui/CommitmentRepository.kt` stays: `ResolveTest` uses it.

## Not done here

- The one ledger (`Things`, steps 2-5) is still the structural fix for "13 planners". This round fixes the paths that
  broke last week; it does not switch readers over.
- The server change (selfdev removed) needs no redeploy: nothing imported it.

## Tests

- `MoneyPeriodTest` (8): his real pay-ins, late money, small sends, new arrivals, too little history, loans, monthly plan,
  page and alerts agreeing.

## On the phone (build 747), and what 748 adds

Build 747 on the phone showed tomorrow's wake right (09:15-09:20, no more 05:45), the money period from Sat 28 Nov
(KSh 3,180 of 1,200 spent since the money came in), and the P4 chip ON again. Two things were still off:

- "bed 22:15" for tonight: `ContextEngine` worked tonight's bedtime from the unresolved slots in two places. Both now
  read the week with its changes (`com.todaySlots`).
- "COSC 472 at 07:00" came back after the class moved: the Dell's reminder window re-sends its class ring on every
  sync. `ReminderSyncWorker` now runs `MovedClassRings.reconcile` right after each sync. The root is on the Dell (its
  class rings come from the fixed timetable); changing that needs a server redeploy and is left for Brian's go-ahead.

## Build 749

- All settings tiles now follow the loaded values (they kept their first empty ones: "0 units", "nothing stated", "0 spots", "0 of 6 on"); the MONEY tile shows his plan.
- "Charge your phone" leaves HOME once the phone is charging.
- Copies of one reminder are removed every tick, Dell or not.
- The Money header shows the period's day ("DAY 4 OF 7"), not the cut-off calendar line.

Not driven on the phone after 749 (usage limit).
