# 2026-11-24 — Tasks to the v3 board, Monday weeks, "Not going" on chat events

Brian: "i've already done task redesign just follow the artifact FULLY, my week starts on monday … why can't i cancel
with Tracy after i already moved it to 9, and why are there like 3 of them".

## Prototype
The 591-row zip (30 boards) replaces docs/design/prototype-v3; GAP notes carried over only where the row's prototype
text is unchanged (51 rows). Checker before this commit: 1/591.

## Tasks (board Tasks, K1/K2/K5) — `ui/skye/TasksBoard.kt` (pure) + `SkyeTasks.kt` (drawing)
- TODAY: SCHEDULE = classes, gym, events only, one line each (time · title · place); the next one marked with the
  accent bar and "in N min"; gym shows "1/6 ›" and opens Body; the clash is one row "Two events clash — pick one" with
  two short choices, then "<kept> · other declined" + Undo (same EventDrops path as Home).
- TO DO = only what is due today, once each by task id; checkbox, unit tag ("COSC 435"), title, "BY 13:00" (red within
  3 h) or "TODAY"; ticking strikes it, moves it down and completes it; "+ Add task" opens a field whose line goes
  through Tell Skye's reader. Header "THU 19 NOV · N LEFT".
- WEEK = eight days from today, folded, up to three squares (class / other / deadline), one phrase; tap opens.
  ANYTIME = undated tasks ("NO DATE") and place errands ("AT NAIVAS").
- Removed from Tasks: the "Skye read N messages" feed, the coursework section, free-time lines, chips.
- Not built yet: K4 check-in card, K3 plan card wording (ADD BOTH), tap-scene renders for WEEK.

## "See Tracy" ×3
A task, its own 21:00 ring and a chat "maybe" event ("With Tracy") were three rows. Now the task and its ring are one
to-do at the ring's time (`TasksBoardTest#aTaskAndItsRingAreOneTodo`).

## Cancelling "With Tracy"
It is a "maybe" event read from a chat; it had no edit sheet, so a tap did nothing. A tap now opens "Not going":
`HomeViewModel.notGoing` drops it from his day by its key (EventDrops, any EVENT row, not just calendar), with Undo;
the day's commitments skip dropped keys. The chat itself is untouched.

## Monday weeks
MoneyPlan's week and fortnight (anchor Mon 5 Jan 2026) and Money.weekStart start on Monday. The board's numbers agree:
1,760 of 2,600 by Thursday with 4 days left → 210 a day ("CAP AT 210/DAY"). Fixture ledger moved to Mon–Thu.
Tests updated: MoneyPlanTest, MoneyTest.

## Checked
TasksBoardTest (6), PrototypeParityTest render: Tasks 18/49 literal items on the default scene (rest are tap scenes,
the check-in and the plan card). Phone: not installed, the phone is off USB.

## Later the same day (builds 715–719, driven on his phone)
- **"See Tracy" kept coming back**: `ChatPlans.catchUp` re-reads the last 18 h of one-to-one chats once per build, and the
  "once" check only looked at pending tasks, so a plan he had cancelled or moved was made again on every install (his
  times: 10:45, 21:00, Wed 08:00). Now a plan from a chat is remembered by chat and words for two weeks and made once.
- **"With Tracy" (a maybe from his chat)**: a tap opens Going / Not going / Move. Going and Not going answer the
  proposal (decideMaybe); Move opens Tell Skye with "move With Tracy to " and the move now reaches a maybe too (his yes
  at the new time). Checked on the phone that the row opens its three choices.
- **Clash**: the two clashing events are no longer rows of their own beside the clash row (G6).
- **Gym cancelled in the morning**: cancelling the ring of a taken offer now hands the offer back
  (`DayOptimizer.untake`), so the day can offer it again in a later free stretch. Before, the pick stayed taken and the
  day counted the gym as done.
- **Money**: the listener is bound and heard today's M-Pesa (KSh 20 paybill, KSh 35 send); the week's bars show nothing
  Fri 20 – Mon 23, which is when it was not hearing. Rebind-on-disconnect and catch-up are in.
