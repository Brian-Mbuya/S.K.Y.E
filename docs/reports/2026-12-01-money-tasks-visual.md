# 2026-12-01 — Money and Tasks, drawn instead of told

Brian: "take screenshots of the money tab, that thing is terrible, that ui is terrible … what is up with the tasks,
there are a lot of stuff clashing, like why is something starting from now till a certain time but there's still stuff
inside, did you approve this in the p4 logs?"

## Tasks: where the clash came from

His phone's plan for Wed 2 Dec (from the phone's own dump): COSC 464 16:00–19:00 listed twice; the Boxing Team event
15:00–17:00 over it; Rotaract 19:00–21:00 with a reminder at 19:20, GDG 20:00–22:00, supper 21:15 and wind-down 21:30
inside it. All one column, so a three-hour class looked like a heading with other things "inside".

Not the P4: the P4 log (first evening) shows 36 message readings, 16 task readings, 5 chat plans and no plan placing.
The day plan is the phone's planner (`DayPlan`, `AdaptivePlan`), deterministic.

Fix: `PlanTimeline` draws the plan as a day — each block at its hour, as tall as it lasts; overlapping blocks side by side
in lanes; two fixed things that cannot both happen outlined red; a row seen twice drawn once; sleep left out.

## Money

The overview is now: a ring of the days the balance covers at his usual day with today's figure (or, after a big day,
the feasible daily figure from tomorrow) inside; one chip only when something is wrong ("BROKE BY THU 3", "BIG DAY");
three tiles (M-Pesa with Fuliza, usual day, saving with its bar — tap to change); a block per day to the next money,
weekday letters under it; the last seven days against the usual-day line (days over it in red); bills as chips; one tip
line, the rest a tap away.

## Also

- `FirstWeek` never applies on his own build or a phone ever linked to his server (a reinstall had hidden his plan).
- "Broke by Tue 1" on the day itself now reads "Less than a day of money left"; HOME's money label shows the
  feasible daily figure instead of a minus.
- README rewritten for the public repo, with emulator screenshots (made-up data only).

Before/after screenshots from his phone were sent to him directly and are not committed: they show his own money and
classes.
