# 2026-11-24 — The input bar as an agent: first on-phone bench, four misses fixed

Brian (overnight ask): "from the input bar you can control everything with a line … no predefined commands … test the local model".

## What was measured
`BarAgentBenchTest` (androidTest, new): 30 free-text lines, none of them fixed commands, each with the acts a person
would expect. The phone's Gemma 4 E2B reads each into `BarPlan`'s closed action list; `BarPlan.vouch` keeps only what
the words back. Runs in the debug app on his TECNO; logs only (tag `SkyeAgentBench`). Now runs in batches
(`-e from N -e to M`) because the full set in one process was killed by the phone's low-memory killer.

## First run (18 lines before the crash)
14 of 18 right, about 15 s a line (13–16 s). Misses:
1. "dont let me forget to buy airtime when I get paid" → reminder with no clock → vouched to nothing (want: task).
2. "chilling with the boys at the hostel" → note (want: doing).
3. "studying for 435 in the library" → task (want: doing).
4. "recommend me a thriller for tonight" → question (want: film).
5. "call mum at 8 tonight and remind me to pray at 9" → pray at 09:00; vouch accepted it (want 21:00).

## Fixes (BarPlan.kt)
- Four new few-shot examples: a state with a place is "doing", a revision session is "doing", asking for a film is
  "film", "don't let me forget … when X" is a task.
- `evening()`: a bare morning hour on a line that says tonight / evening / night / usiku / jioni becomes the evening
  hour, only when the line backs that reading too (`timesIn` already gives both).
- A reminder with no clock becomes a task only when the line ties it to something happening (when / once / after /
  before). Otherwise it is still dropped, so the rules ask "When?" as before (CLAUDE.md: an act needs his time).
- Tests: `BarPlanTest` "the 24 Nov bench misses, read the way he meant".

## Also in this commit
- SkyeTasks: the caps coursework footer removed (not on the v3 board).
- MoneyView: payee names in Title Case ("NAIVAS" → "Naivas").

## Safety
Alarms, reminders and their firing stay deterministic; the model only proposes, `vouch` checks every kind, clock and
title against his words, and nothing leaves the phone.

## Still open
- Rerun of all 30 lines after the fixes: the phone dropped off USB during the rerun.
- ~15 s a line is slow for a bar; options are a shorter prompt, a smaller output budget, or routing obvious lines to
  the rules first.
