# Skye — 2026-11-05: his calendar, both ways, past this week

Written for ChatGPT's review. Brian, 21:51 his time: "Connect Skye to the calendar then, for actual read and write access
for stuff past the current week". (The UI half of that message is its own branch.)

## What was there before

- Read: `sensors/Calendars` read every synced calendar through `CalendarContract`, but only 15 days ahead, and only into
  the day planner and TODAY. WEEK showed nothing from his calendar at all.
- Write: `control/CalendarWriter` (10-29) wrote one event when he typed one into the bar. Nothing Skye knows (classes,
  CATs, deadlines) ever reached his calendar.
- His Google account (checked 11-05): his primary calendar plus "Holidays in Kenya". One event ahead: DevFest Nairobi,
  Sat 14 Nov, Sarit Expo — invisible in Skye because it is past this week.

## What changed

1. **`brain/CalendarPlan` (pure, tested)**: what Skye keeps in his calendar and the writes to get there.
   - Wants: the classes the group announced this week (as changed; cancelled ones are not wanted) and every CAT,
     assignment or exam with a date up to 180 days ahead. Never a chat's event, a guess or a plan block.
   - A CAT is an hour, busy. An assignment is the half hour before it is due, free. A date with no hour is all-day, free.
   - Every Skye event carries a `#skye <key>` line in its description. Skye only edits or removes events with that line.
   - He wins: an event whose title or time differs from what Skye last wrote is his from then on (never touched again);
     one he deleted is not put back; one of his own on the same day naming the same unit means Skye writes nothing.
   - What is over is never touched. A wanted thing no longer wanted (class cancelled) is removed only if it is still to
     come and still exactly as Skye wrote it.
2. **`control/CalendarMirror`**: runs from the worker's tick (at most every 10 min, or at once when the wants change).
   Writes into his primary Google calendar through `CalendarContract`, so Google syncs it to every device. No network,
   no sign-in. Events have no reminders of their own (Skye already rings; a second ping is nagging). Memory of what it
   wrote lives in prefs `calendar_mirror`; on a reinstall it adopts the `#skye` events it finds. `last` holds a one-line
   summary of the last run for adb.
3. **`sensors/Calendars`** leaves Skye's own `#skye` events out of what it reads, so a class is not counted twice.
4. **WEEK → COMING UP**: past Saturday, the next eight weeks of his calendar plus dated coursework, six lines at most.

## Tests

`CalendarPlanTest` (7): what is wanted; first run inserts each once and a second run writes nothing; his own copy is not
doubled; a group-moved class moves Skye's event but one he moved is his; a deleted one stays deleted; cancelled goes,
past stays, his edit stays; the key round-trips. Run on the Dell with the full unit suite before install.

## Not verified yet / open

- Phone: the grant (READ+WRITE), events appearing in Google Calendar, no default 30-min Google reminder getting attached
  on sync, COMING UP showing DevFest. To be checked over adb after install; this report gets the result.
- Classes are written only once announced (the 11-03 rule), so a class shows in his calendar about a day ahead. If the
  imported timetable becomes "expected" classes (open decision in the timetable thread), they could be written too.
- A taken film offer is not written yet.

## Tests (first run, on the Dell)

- Three test names held a `;`, which Kotlin refuses, so the whole unit test source set did not compile. Renamed.
- `his own copy of the CAT is not doubled` then failed for real: "464 cat" did not match "COSC 464", so his own event would have been doubled. `ownCopy` now also takes the code's number alone, as a whole number of 3+ digits.
- CalendarPlanTest and CalendarEventsTest: 10 of 10 pass. The full suite was not run.
