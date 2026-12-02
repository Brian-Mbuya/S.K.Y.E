# Trust in TASKS before the ECCU demo (2026-12-03)

**Brian:** "Skye is just making up random tasks, two meetings, wtf did the p4 agree to this … there was only the cosc 451
cat, due that night … does the learning in task making still work".

## What made the junk (read off his phone and the Dell, not guessed)

| On TASKS Thursday | Made by | From | Why it was wrong |
| --- | --- | --- | --- |
| Meeting 08:30, Meeting 08:40, See Isaac Kahura by 08:30 | the chat-plan reader, **the phone's Gemma** (the Dell was not asked at 19:54) | Isaac, Wed 19:54 "w'll start at 8:30", 20:06 "tunaanza 8:40" | a bare 8:30 said in the evening was taken as 08:30 and put on the next morning |
| Leads Hangout 20:15, See GDG Core Team 26/27 20:15 | the chat-plan reader, **the Dell's P4** (kept=True at 23:01 and 23:46) | "before builders jam at 8:15 p.m." Wed 19:10, and Fran's joke "I propose a Leads Hangout on this Note 😂" | the day was taken from the chat's last line (23:19), so Wednesday's 20:15 became Thursday's; a group chat came in flagged as a direct chat |
| (missing) COSC 451 assignment due Wed night | nothing | the rep, 20:12 "send the assignment here tooedna4@gmail.com", 20:15 "submit today" | "submit today" names no work and no unit; the line before did |

The P4 also said **no** to the Isaac meeting four times (kept=False); the phone took the raw reading anyway.

## Fixed

- The day and the half of the day come from **the line that says the time**: a bare clock is the next one after that line
  (8:30 at 19:54 is 20:30), and a time already gone is no plan. Phone (`ChatPlans.vouch`) and Dell (`plans.vouch`) alike;
  "p.m." at the end of a line is now read on both.
- The **Dell's "no" stands**; Gemma reads only when the Dell does not answer.
- A chat where other people speak is a **group**, whatever the notification says; groups make no plans unless a working
  group with a supervisor.
- Lines said laughing (😂 🤣) name nothing; one plan per chat per time.
- **Deleting a plan's task or ring teaches its chat**: one deletion → that chat needs the Dell's sure yes; two in 30 days →
  no plans from it until he keeps one (`ChatPlans.rejected`, `strictness`). Before, deleting taught nothing.
- On first run of this build, every chat plan made in the last three days and still ahead is taken down and the chats are
  read again with these rules.
- "submit today" after "send the assignment here <address>" is coursework **due 23:59 that day**, its unit from the
  lecturer whose name is in the address ("tooedna4" ↔ "COSC 451 … edna saf", the day before), "send to <address>" in its note.
- One thing told twice is one row (same start, same building): the exhibition in his calendar and on a poster; a poster's
  "🎟 Free entry" is no longer the event's name; clash cards ignore the pair.
- Posted-file tasks are short ("COSC 482 — read the end of semester project documentation"), where it came from in the note.
- "N to-dos open. Do 25 minutes … now" only in the day and only with a deadline.

## Lag

`dumpsys gfxinfo` on his phone, 795, one evening: 128,057 frames, 87.6% late, p50 38 ms. The shared HUD frame breathed its
top bar with an infinite animation read inside the full-screen canvas, so the grid, glow, outline and rotated labels were
redrawn 90 times a second whenever HOME was up. The bar is still now.

## Tests

`ChatPlansDayTest` (5), `SubmitTodayTest` (2), `OneOfEachTest` (3), Dell `test_message_plans.py` (+2). Full suite before commit.

## Found on 796: Skye did not know its own version

The dump said "SKYE 0.1.0 (unknown)" on 0.2.local.796; the Dell logged `update/check?version_code=1` 49 times in two days and
answered "update available: 0.2.local.693". BuildConfig's constants are inlined where they are used, and incremental local
builds kept the first copies. So every "once per build" step (the chat re-read, the class catch-up, and this build's
cleanup of the junk) ran once ever, Settings showed 0.1.0, and the update check believed the phone was version 1 (Android
refuses the downgrade, so nothing was installed). `AppVersion` now reads the installed package; 797 is a clean build.
