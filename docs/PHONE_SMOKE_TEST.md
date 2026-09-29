# Phone smoke test — Spark 10 Pro

## v10: the device pass (2026-09-29)

Run on the phone over USB this time, not only in CI. Found and fixed on the device:

| what the phone showed | cause | now |
| --- | --- | --- |
| SIGABRT at 00:23 in `ContextEngine.build` | 122,114 dex code units: too big to compile ("Method exceeds compiler instruction limit"), run in the interpreter, and a tick cancelled mid-build aborted there | nine small phases, main-safe; ticks never cancelled (KEEP + rerun), one at a time |
| Jarvis the top CPU user, 6% of a core for 10 h | the home rebuilt every 30 s for days with the screen off; an "alive" dot and the ring's breath drew 60–120 fps | ticks only while home is seen; the dot blinks every 1.4 s; the ring breathes 20 s |
| 4 ANRs on 28 Sep, one dropping Jarvis as the home app | a nudge swipe waited on the sleeping Dell inside the receiver | receivers finish in 7 s; the Dell gets it from a worker |
| "the update check has not succeeded" all morning | a cancelled check filed as a failed one | cancelled is not failed |
| three GATT links to the watch at every start | parallel dials; the watchdog "relinking" 0.2 s in | one dial at a time; a dial under 10 min is not "down" |
| "Gym — Push underway" until 11:15, every exercise ticked at 09:53 | ticks meant "started", never "finished" | all decided or ended = DONE |
| three gym sessions "under way" at midnight | a session never finished stayed open | closed 15 min after the last sign |
| "Osborne: Calling…" in HEARD | call notifications read as messages | calls, roll-ups and "deleted" skipped |
| COSC 435 CAT 1, COSC 434 CAT: nowhere | no notification reached Jarvis for one; a dateless CAT was dated the day it came | COURSEWORK, the HOME line, the brief, revision, the class card |

Measured after: the context build's threads ≈ 0%; with home idle on screen RenderThread ≈ 1%, main ≈ 0.2%
(were 21% and 8.6%). 5/5 device tests pass on the phone. Jarvis holds one GATT link.

To check on the phone after 0.2.local.307:

1. **Coursework.** HOME shows "2 CATS OPEN · COSC 435 · COSC 434". The JARVIS page has COURSEWORK with both.
   Hold one → "When is it due?" → a date. Expect a reminder the evening before (19:00) and on the day.
2. **The morning brief** names what is open.
3. **Self-update.** Settings → App → Update. Android asks once. After that, updates install by
   themselves while the phone charges with the screen off (Settings → App → "Install updates by itself").
4. **The watch face.** Settings → Watch → "Put this week's face on the watch": oraimo health opens, and the
   face is the newest picture in your photos (Pictures/Jarvis).
5. **Places from the map.** Somewhere new, tap the place tile → "Here: …" saves it. Or Settings → Places →
   "Name where I am from the map". Staying half an hour somewhere named on the map saves it by itself.

## v9: the pre-LLM hardening checklist (2026-09-28)

Everything in the 2026-09-28 pass was proved on the JVM, under Robolectric, or in CI. **None of
it has run on the phone yet.** This list is the device half. Run it after `main` has published
the build and the Dell has synced it (Settings → Check for updates names a newer version).

Write down the date, the version code, and pass or fail per line. Take a screenshot of any
failure. A failure is a bug report, never a "probably fine".

### A. The update keeps his data (Room 9 → 10)

1. **Update over the installed Jarvis.** Do not uninstall first.
   - Expect: HEARD still lists earlier messages, travel times still read "learned", and WEEK
     still shows the week so far.
   - If they are empty, the migration wiped instead of migrating. Stop and report it: that is
     the one failure that loses data.
2. **The device tests** (optional; needs a computer with the Android SDK and USB debugging on).
   - Run `cd android && ./gradlew connectedDebugAndroidTest`.
   - Expect 5 passing:
     - the 9 → 10 migration on the phone's own SQLite;
     - the Keystore-sealed recovery snapshot reads back;
     - a damaged snapshot is refused;
     - Jarvis resolves as a home app;
     - a Maps share reaches him.
   - They install `com.jarvis.app.debug` beside his Jarvis and never touch his app or data.

### B. The launcher feels like a phone

3. **Home button.** Settings → Apps → Default apps → Home app → Jarvis. Home from any app lands
   on HOME. Pressed on the JARVIS page, it goes back to HOME.
4. **Back.** It closes the drawer or the page first, and never leaves home.
5. **The drawer.**
   - Swipe up to open it. Pages go side to side, search sits at the bottom, and the keyboard
     comes only when search is tapped.
   - Install or uninstall any app. The drawer updates without a restart.
6. **Holding an app** gives its shortcuts, App info and Uninstall.
7. **Swiping down** anywhere on home opens the notification shade.
8. **Cold start.** Reboot with the Dell switched off. Home draws with the day on it within a
   second or two, from Room.
9. **Badges.** An app with unread notifications shows a count.

### C. WhatsApp → consequence → surface (what went wrong on 28 Sep)

10. **A listing.** The group posts "COSC 435 1-4pm S303" and "COSC 434 4-6pm SRPR 403".
    - Expect HEARD: COSC 435 **13:00–16:00** in S303, and COSC 434 **16:00–18:00**.
    - It is wrong if COSC 434 reads 16:00 as its start and 435's end became a start.
11. **"No 1pm class cosc 434"** is a cancellation card, not "group work".
12. **A group-work chat saying "meeting online at 8"** reads as "COSC 434 group meeting
    (online)", not as an online class with a 07:50 alarm.
13. **The same message twice** makes one card. HEARD marks the second one "duplicate".
14. **Urgency follows time.** A change to a class 20 minutes away pushes loudly (URGENT). A change
    for next week is a card with no push. An unsure reading says "Unconfirmed:".
15. **Privacy.** Settings → PRIVACY → "The Dell reads unclear messages" off. Messages the rules
    cannot place now stay unread, and nothing is sent.

### D. Classes

16. **Skip any class** from TODAY, even one hours away. It leaves the hero, and no "leave now"
    comes for it.
17. **Correct a wrong record.** Tap a class marked missed and choose "I was there" or "It didn't
    happen". WEEK and COSTS change to match.
18. **Where are you?**
    - When the GPS is wrong, tap the class and choose "I'm here", or say where you are. The class
      moves to in class.
    - What you said holds for 90 minutes, unless the phone clearly sees you somewhere else.
19. **Class mode.** In class, the ringer goes to vibrate and reminders buzz the watch. After
    class the ringer comes back, but only if Jarvis was the one who switched it.

### E. Places and errands

20. **Maps.** In Google Maps: Share → "Save place in Jarvis". It shows up under YOUR OWN PLACES
    with its name.
    - A short link (maps.app.goo.gl) needs the network. Offline, expect "No position in that
      link…" and nothing saved, never a wrong pin.
21. **Here.** Settings → YOUR OWN PLACES → name where you are standing.
22. **A place errand.** Type "buy a charger in town" in the line on home.
    - It becomes a row in TODAY.
    - Arriving in town gives **one** push, and the row shows HERE.
    - There is **no** NEEDS YOU card for it.
23. **A window errand.** "print the notes by Friday" sits in TODAY until Friday and speaks once
    as the window closes.

### F. His week

24. **Weekly blocks.**
    - Sunday church (10–13) and Wednesday Rotaract (19–21) are in TODAY on their days, and
      nothing is planned over them.
    - On Saturday, gym is only planned 9–13.
25. **Editing them.** Settings → EVERY WEEK: change a time and TODAY follows.
26. **Proposals.** After four weeks of arriving 15 minutes or more off a block's time, a
    proposal (Adjust / Keep) appears. It never appears before then.

### G. Consequences

27. **COSTS.**
    - Sleep: the line appears only after 3 measured nights. "In bed by" comes from the wake
      time.
    - Classes, gym and revision are counted against what was planned.
    - Phone: the line appears only after 4 days of screen time, and only when today is an hour
      or more over the usual.

### H. Honesty when things break

28. **Dell off for an hour.**
    - Home still draws everything.
    - Settings health shows the sync failing.
    - The update check says it couldn't check. It must **not** say "up to date".
29. **WHY** (Settings) lists:
    - what Jarvis thought;
    - why he spoke and why he held back;
    - what he predicted and how it turned out;
    - what he changed.

    A fix he only attempted reads "tried, it did not take". It never reads "fixed".

### Launcher adoption: what is there and what is not (audit, 2026-09-28)

**There:**
- the HOME role, with Home returning to HOME;
- Back swallowed;
- the wallpaper behind home;
- One UI's paged drawer with search;
- live package add and remove (`LauncherApps.Callback`);
- dock pins and hidden apps;
- app shortcuts, App info and Uninstall;
- notification badges;
- gestures (up: drawer, down: shade, hold: options);
- a cold start from Room that needs no network.

**Not there, and why:**
- **Third-party widgets.** Home leads with one thing (the v7/v8 decision). Hosting widgets
  would grow it back into a dashboard. Jarvis's own widget sits on other launchers.
- **Folders and icon packs.** Not asked for. The drawer is alphabetical and searched.
- **Work-profile apps.** Only this user's apps are listed. Brian has no work profile.

---

## History: the chat-era checks (0.1.x)

The checks below come from before v5, when chat and the study tower were mounted. They apply
again only if the tower is remounted.

Run **after** `main` has published an APK and the host has been deployed. Doing
it before either means testing the old build against the old backend, which is
how "it looks fine" was reached last time.

Preconditions, in order. Each one gates the next:

1. `main` contains the execution-lane work (`docs/adr/0009`, migration `0027`).
2. The Android OTA workflow has run on `main` and published a build whose
   version code is **greater than the one installed** (was `100022` / `0.1.22`).
3. `scripts/sync-android-release.ps1` has copied and signed that build into
   `docker/updates/` (the scheduled task does this every 5 minutes).
4. `scripts/deploy-dell.sh` has run on the host, `alembic` is at `0027`, and
   the API answers.
5. For step 10 only: `JARVIS_DIAGNOSTICS_ENABLED=1` is in `server/.env` and the
   stack has been restarted since.

---

## 1. Update the app

- Settings → **Check for updates**.
- Expect the panel to name a version **greater** than what is installed, and a
  headline reading `Version 0.1.N is ready`.
- Tap **Update Jarvis** → allow install from this source if prompted → Install.

If it says **Up to date**, the OTA build did not publish or the host did not
sync — do not proceed; the rest of the list will test the old build.
If it says **Server is behind this app**, the release sync on the host is dead.
If it says **Not a published release**, something non-`main` reached `/updates`.

## 2. Confirm installed and backend versions

- Settings → App updates.
- **Installed** shows the version name and code you just installed.
- **Backend** shows a short git SHA — **not** `0.1.0`. `0.1.0` means the deploy
  did not hand `JARVIS_DEPLOY_VERSION` in, so the server is not the build you
  think it is.
- **Channel** reads `main`.
- **Last successful check** shows a timestamp from a minute ago.
- **Backend features** reads "all expected features served". If it lists
  missing tools, the host is behind the phone — deploy again.

## 3. Complete and undo a task

- Today → tick a task's **checkbox** (do not tap the card).
- The row shows as done and an **Undo** appears for six seconds.
- Tap **Undo** → the task returns to its original position.

## 4. Confirm the task stays restored after refresh

- Pull to refresh Today.
- The undone task is still present and still not completed. (This is the
  `reopen_task` path; if it vanishes, the server 404'd the undo.)

## 5. Today's reminder count

- Today → the reminder count is **reminders left to fire today**, not every
  repeat armed in advance. Compare against Reminders.

## 6. Back navigation from a unit

- Study → open a unit → press **Back** → you land on Study, not out of the app.

## 7. Back navigation from paper questions

- Study → unit → a past paper → its questions → **Back** → the unit.
- **Back** again → Study.

## 8. Setup lives under Settings

- Settings → **Semester** → "Units, timetable and semester dates".
- There is no Setup button beside Library any more.

## 9. Watch progress during a normal slow question

- Chat → ask something that needs retrieval, e.g.
  *"What did my notes say about the topics with the most marks last year?"*
- While waiting, the status line names stages — "Searching your notes and
  memory", "Running <tool>", "Writing the reply" — rather than "thinking".

## 10. The durable-job diagnostic

Requires precondition 5. In a chat, send:

> Run the durable execution self-test.

Then:

1. Jarvis replies **quickly** with an acknowledgement that the work was queued —
   wording begins "That needs more time than a single reply allows, so I've
   queued it". This reply is only sent after the job row is committed.
2. **Close or background the app** (swipe it away is fine).
3. Reopen it and return to the same conversation.
4. The job and its progress are still there — stages read
   `Self-test stage N of 4`.
5. When it finishes, the answer appears **in the original conversation** and
   contains the marker `DURABLE SELF-TEST COMPLETE`.
6. Pull to refresh, or reopen the chat: the result appears **once**, not twice.

The job touches nothing: no reminder, no file, no message to anyone, no network
call. It only sleeps and reports.

If Jarvis says diagnostics are disabled, precondition 5 is not met.
If Jarvis answers the question conversationally instead of queueing anything,
the tool is not being offered — check `DIAGNOSTICS_ENABLED` reached the
container (`docker compose exec server env | grep DIAG`).

---

## What this does not test

Restarting the host mid-job, and side-effect replay after a crash, are covered
by `server/tests/test_execution_lanes.py` — they restart the persistence path
for real (fresh session, fresh worker call) rather than simulating it. Do not
power-cycle the host to test this by hand; the automated evidence is stronger
and does not risk the database.

---

## Added in 0.1.24 — check these too

**11. Today builds its own plan.** Open Today on a day you have not planned.
A plan should already be there; you should never see "Build today's plan". If
the day genuinely has nothing to schedule, the button reads "Rebuild today's
plan" and is quiet, not loud. Open Today again — the plan must not change under
you, and a block you pinned must still be pinned.

**12. Jarvis knows what he is.** Ask, in chat:

- *"What version are you running?"* — must quote a build id like
  `android-latest-111-gf7247a9`, not "0.1.0" and not a paraphrase.
- *"Are you healthy?"* — must name `ready` or `degraded`, and if degraded, say
  which check failed rather than reassuring you.
- *"Has anything gone wrong recently?"* — must distinguish "nothing recorded"
  from "nothing failed".
- *"What did you change recently?"* — must cite short SHAs and dates.
- *"Can you reopen a task?"* — must answer from `get_capability`, not memory.
  This is the one that was broken: the capability table was empty, so Jarvis
  could not confirm a single ability.

**13. What comes up most.** In a unit with verified past papers, ask *"what
comes up most in this unit?"*. It must rank by marks and say how many papers
the claim rests on. With no verified papers it must say there is no evidence
yet — **not** that the topics are unimportant, and never dressed up as "what
you are weak on", which is a different question about you rather than about
the papers.
