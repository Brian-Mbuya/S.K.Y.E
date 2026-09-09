# Phone smoke test — Spark 10 Pro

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
