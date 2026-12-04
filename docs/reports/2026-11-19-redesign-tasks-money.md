# 2026-11-19 · Redesign drops 2 and 3: TASKS calendar, MONEY v2

Canvas "Skye UI Redesign", pages "Tasks · Calendar" and "Money · v2". HOME unchanged (Brian). Page order BODY ‹ HOME › TASKS › MONEY.

## TASKS (ui/TasksPage.kt)
- Header: month name (tap = MONTH) and DAY | WEEK | MONTH.
- DAY: Sun–Sat strip (dot = something known that day), the progress strip, then:
  - today = the existing live TODAY (now, schedule, clash "keep one", tasks, brief) plus each free stretch from now to bed
    (`Advisor.freeWindows`, ≥ 30 min) as a dashed row with + ADD;
  - any other day = what `HomeUiState.calendar` holds for it.
- WEEK: today + 6 days, empty runs folded to "… · FREE", then later dated things under their month.
- MONTH: grid with a bar per thing (school orange, people violet, health teal, due outlined), picked day listed, "Open day ›".
- `calendar` (HomeViewModel.calendar): 1st of month to max(month end, +21 days): classes via ClassChanges.resolveDay
  (cancelled kept, struck), his phone calendar (Calendars.read, Skye's copies skipped), dated coursework, tasks with a due
  check-in, gym (done = gymDoneDates, planned = routine.gymDays), Kenya holidays. Nothing guessed.
- + (bottom right, above the Comms Line) opens quick add: EVENT / TASK / REMINDER, title, day (today + 6), time stepper,
  Skye's suggestion = today's first free stretch. Save = `HomeViewModel.quickAdd`: task → outbox + local task + due check-in
  (same as the bar); reminder → LocalReminders (armed on the phone); event → CalendarWriter into his phone calendar.
- Category chips from the mockup were not built: tasks have no category field yet.

## MONEY (ui/MoneyPage.kt, sensors/MoneyLabels.kt)
- OVERVIEW | TRANSACTIONS | HABITS (HABITS = the existing habits/saving view).
- OVERVIEW: safe to spend today = today's budget − today's spend (PREDICTED), M-Pesa balance + time (ACTUAL), Fuliza owed,
  month IN / SPENT / FEES, daily spend bars for the month (red over the daily budget, dashed budget line, dotted = his
  usual day for the days left), month-end estimate, where it went by category (% of the month), top spot, and
  "Help Skye learn" (one unlabelled payment at a time, count left).
- TRANSACTIONS: this month's ledger by day with day net, filters ALL / OUT / IN / FEES / FULIZA; a spending payment opens
  the label sheet.
- Label sheet: amount, time, kind, code, payee as the SMS gave it, category, "Always label <payee> as this" (rule, applies
  to earlier payments). Stored on the phone (`MoneyLabels`, SharedPreferences). Unlabelled stays "Unlabelled".
- Only `Money.isSpend` payments count (the 10-29 send rule).
- NOT built yet: PLAN (per-category monthly budgets, recurring bills, savings goals). They need numbers only Brian can give.
