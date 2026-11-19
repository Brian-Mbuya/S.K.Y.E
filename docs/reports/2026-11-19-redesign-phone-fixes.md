# 2026-11-19 — redesign: fixes from the on-phone check (build 695)

Build 695 (Body, Tasks, Money redesign) was installed on Brian's phone and screenshotted. No crash. Five layout faults, all fixed here:

- Tasks: the month title wrapped ("NOVEMB/ER"). One line now, and DAY|WEEK|MONTH is 156dp instead of 168dp.
- Money: the TRANSACTIONS tab wrapped. `Segmented` keeps every label on one line, tightening labels longer than 8 letters.
- Body: the arrow between bed and wake times is not in the bundled font and showed as a stray glyph. Now an en dash (Last night tile and the week strip's day detail).
- Tasks: the + button covered the last row. Every Tasks view ends with 72dp of room.
- Money: a long payee ran into its amount. The amount has 10dp before it and never wraps.

No data or logic changed.
