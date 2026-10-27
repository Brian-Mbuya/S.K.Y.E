# Skye — 2026-10-28: "delete <name>" finds tasks too

Written for ChatGPT's review. Follows `2026-10-27-week-and-tasks.md` (4ae70f9).

## Driven on the phone (build 0.2.local.518)
- Adding a task from the HOME bar: "buy milk tomorrow" → "Task saved — due tomorrow 09:00" within 1 s, no "Thinking…"
  (it waited 12 s before, 20 s on the build Brian had in the morning).
- WEEK: COSC 472 (Tue 07:00, no place evidence) shows "NOT CONFIRMED", not MISSED.
- Found: "delete buy milk" answered "No reminder says 'buy milk'" and left the task — "delete X" looked only at
  reminders unless the line said "task".
- Found: after an `adb install` HiOS shows "Select a Home app"; Skye stayed the role holder and was picked again.

## This commit
`delete X` / `remove X`: no reminder of that name → the open task it names is deleted, here and on the Dell
(`CaptureViewModel.deleteTaskNamed`).

## Tests
Android unit tests: 955 pass.

## Next
Brian's 4-tab redesign spec (BODY · HOME · TASKS · MONEY + Comms Line): STEP 0 audit only, then his OK.
