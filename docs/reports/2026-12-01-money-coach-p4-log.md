# 2026-12-01 — Money from what to save, a gym he moves stays gym, the P4 keeps a log

Brian: "rebuild Finances coz currently its no helping … it should learn between normal daily spend average, if
there's a big spend adjust accordingly that day to something feasible and if not tell me to maybe prepare to be broke
… instead of the amount i want to spend rebuild it with the amount i should save … tried to move gym and it was set as
a reminder … analyze what the p4 even does in the background, make sure it keeps log".

## Money (phone)

`sensors/MoneyCoach` (new, exact code, no model), read from his M-Pesa ledger:

- **His usual day**: the median spend over the days the ledger heard from in the last 28 (a quiet day counts), from 7
  days on. Median, not mean, so one big day does not move it.
- **What to save**: what came in this period less his usual days until the next money (learned from his pay-ins), at
  most half of it; his own figure wins. Never more than the balance can spare after his usual days.
- **Today's money**: (balance at the start of today − what is still to save) ÷ days to the next money. A big day
  (≥ 2× usual and ≥ usual + 300) lowers every day after it; the page then leads with "FROM TOMORROW · KSh X a day"
  instead of a red minus.
- **Broke, said early**: when the balance at his usual day runs out before the next money — "Prepare to be broke by
  Wed 2. KSh 516 left, next money about Sat 5." — on MONEY and as a Home card.

MONEY page: the typed-budget hero is gone. Hero = left today (or the feasible day after a big one), status line,
"SAVE THIS PERIOD saved / target ✎" (nothing spare is said with why, not an empty bar), the days to the next money as
blocks (lit while the balance covers a usual day), the last 7 days against his usual-day line. The insight tip that
repeated the big day is dropped. Home's save card asks for the coach's figure. `ContextEngine.money()` feeds the
coach's daily figure and period budget to the rest of the context.

Tests: `MoneyCoachTest` (usual day and target; a big day lowers the days after; broke with the day; his own saving
wins). Seen on his phone (build 765): usual day 475, a 2,830 day, 516 left, broke by Wed 2 — the page now shows
"FROM TOMORROW · TO SAT 5 — KSh 172 a day" (build 766).

## Gym moved by hand (phone)

Cause: `AdaptivePlan.replan` drops gym blocks that start after his usual latest gym start, and `DayTick` turns a late
gym pick into a ring. A gym he dragged to 21:00 was dropped from the plan and left as a reminder. `brain/HandMoved`
records blocks he moved himself (`HomeViewModel.moveBlock`); on such a day the latest-start rule is off and DayTick
leaves it alone.

## The P4 keeps a log (Dell)

There was no record of what the P4 does: the server's container log is empty, and the guardian's telemetry only says
how busy the GPU was (last 8 days: 3–28 % average utilisation, busy > 10 % in 5–38 % of samples).

`server/app/p4log.py` writes one JSON line per event to `B:\JarvisAI\p4\logs\p4-<date>.jsonl`:

- `call`: every model call through `BrainProvider` (reason / reason_structured / reason_schema): role, model, which
  part of the server asked, ms, tokens, ok or the error class. Never the prompt or the answer.
- `job`: every scheduled job (proactive, job, retention, mobility, reflect, world, films catalog/judge, trial, warm):
  name, ms, ok or the error.

Installed at startup (`main.py`), jobs wrapped in `scheduler.py`. The compose file gives it its own writable mount
(`/p4logs`); `/p4` stays read-only. Self-tested in a throwaway container. **Not live until the server container is
recreated on the new image** — waiting on Brian's OK (rollback image `skye-live-prev:20261201`).
