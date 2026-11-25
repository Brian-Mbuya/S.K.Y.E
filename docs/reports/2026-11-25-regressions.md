# 2026-11-25 — Brian's regression report: fixes (build 740)

Brian: "2 months of my data and you say no gym days … two tasks at 7pm … the 464 CAT announced in the morning is now
overdue … gym at 9pm … Home should show what to use today".

## Fixed, checked on his phone (13:12)
1. **COSC 464 CAT "overdue"** — caused by build 730's weekday guess ("CAT/test Wednesday" → today 08:00). The guess is
   gone; a CAT's due date now comes from the class's ASSESSMENT change ("Cosc 464 cat 2nd dec" → 2 Dec), in DayTick.build.
   Today's plan no longer has an overdue 464 block.
2. **Gym at 21:00** — COSC 464 (16:00–19:00) and the fellowship (19:00–21:00) displaced his 17:00 gym and the replan put
   it at the next free slot, 21:00. Now `AdaptivePlan.replan` never moves the gym past his latest gym start (his usual
   time + 90 min, never after 20:00): it is off today instead, and DayTick hands back a taken gym already placed later
   (ring removed). Today Skye offers "15:00 Gym" before the class instead.
3. **"No gym days set" after two months** — new `GymPattern`: his gym days and time from 8 weeks of real gym stays
   (`GymConfirm.visits`): a weekday counts with ≥3 visits (or a quarter of the weeks), the time is the middle arrival.
   Body says "Usually Mon, Thu around 17:30" (or how many visits it has seen) and "Gym day · usually HH:MM" on his days.
   Tests: `GymPatternTest`.
4. **Two things at 19:00** — the fellowship and "COSC 428 — assignment is due tomorrow" (a Dell deadline ring for work he
   handed in at 08:00). `MovedClassRings.reconcile` now removes a delivered unit's "due" rings after the class.
5. **Home money** — Home shows today only: "KSh 67 left today" (today's share of what the week had this morning, less
   today's spends); the week's sums stay on Money.

## Not yet
- Teacher lessons still 0 on the phone after the fetch fix (next tick with the Dell).
- Regression comparison with Skye of 2–3 weeks ago, and the simulations (next).
