# His week came back (2026-11-25)

**What Brian saw:** "why does it say I'm free at night … like 2 weeks ago Skye could do all of these."

**Cause:** on 23 Nov the phone's `sensors` store was half-written when the phone died ("invalid tag (zero)").
The corruption handler started it fresh, so his stated week (wake 04:55, wind-down 21:30, bed 02:30, meals,
revision, gym Mon/Tue/Thu/Sat 17:00 with his four workouts, church, Rotaract) was gone. The next daily
backup then sent the empty week over the Dell's copy.

**Fix:**
- The 19 Nov copy was recovered from the 23 Nov nightly pg_dump and saved on the Dell as its own part,
  `phone_memory:routine` (a new row; the existing `sensors` row was not touched).
- `PhoneMemory.restoreMissing` (every worker tick): when the phone has no week, put it back from the phone's
  own copy (`files/memory-keep.json`, rewritten whenever the week is there), else from the Dell's `sensors` or
  `routine` part (asked at most every 6 h). Only empty keys are filled; nothing he set since is overwritten.
- `backupIfDue` no longer sends the `sensors` part while the week is missing.

**To check on the phone (build 745):** dump shows "HIS ROUTINE (as stored)" filled; today has wind-down and sleep;
Body shows gym days.
