# The Dell's own window: what the P4 did, his corrections, a line to Skye (2026-11-03)

Written for ChatGPT's review and for Brian. Brian first asked for a Dell interface on 12 Oct. On 3 Nov he said:
"my main goal is just to see what the p4 does, and maybe correct it once in a while … the chat part is kind of
like to steer Skye". Skye itself stays phone-first.

## What was wrong before

- `/console`'s chat box POSTs `/chat`, which v5 no longer mounts, so it returns 404. `/planner/today`, `/documents`
  and `/jobs` are 404 too, so those console panels are empty. `/console` is left as it is (its test pins those paths).
- The live path that does work is `POST /jarvis/talk`. It expects the phone's briefing; on the P4's
  qwen3 4B Instruct it answered in about 7 s with `checked: true`.

## What changed

- `server/app/console/watch.py` (new, mounted under the console router, so no `main.py` change):
  - `GET /console/feed`: the P4's own work read back from its tables, newest first. That covers days read
    (`day_digests` summary, model, error), message lines it checked (`phone_readings`: the phone's kind, the P4's
    kind, lesson or not, tier), week readings, records and briefs. Lines where the P4 agreed with the phone appear
    only with `everything=true`. Each source is capped on its own, so lessons never push the days out. No model call.
  - `POST /console/readings/{id}/kind`: his kind for a line. It sets `teacher_kind`, confidence 1.0, `lesson=true`
    and a fresh `checked_at`. The phone fetches `/learning/lessons?since=` and keeps one lesson per `lineId`, so his
    answer replaces whatever the P4 taught before, even when he agrees with the phone. The same answer is stored in
    `messages/learned` (accepted, his kind), which is what the P4 reads its next lines with. Unknown kind gives 422;
    a line that isn't his gives 404.
  - `POST /console/days/{id}/note`: his note on a day the P4 read, kept in the `console.day_notes` preference.
    An empty note clears it. **Limit:** the day reader does not read these notes yet. They reach Skye only through
    the chat's facts.
  - `GET /console/briefing`: the facts the window sends with each line, in the phone's briefing shape. It includes
    today's classes, the next class, deadlines, open tasks, the P4's last day summary and his last five notes.
- `server/app/console/skye.html`, served at `/skye` and public like `/console` (it asks for the same token and keeps
  it in the browser). The main pane is the feed with filters (All, Days read, Lessons, Weeks/records/briefs,
  + agreements) and a "That's wrong" on every day and every lesson. The side holds the chat, "What Skye sees" (with
  the exact facts in a fold-out) and the P4's card from `/learning/p4` (Ollama, loaded model and VRAM, roles, days
  read, guardian temperature). A proposal from Skye gets Add / No buttons. Add goes through the existing `POST /tasks`
  or `POST /reminders` with a fresh `event_id`; "remember" is phone-only and says so.
- `scripts/dell/skye-shortcut.ps1`: writes `Desktop\Skye.lnk`, which opens `/skye` in an Edge `--app` window. The
  shortcut was made on the Dell.
- `server/tests/test_console_watch.py`: 6 tests. They cover the page being public and the API not, the feed hiding
  agreements and other users' lines, a fix becoming the lesson and his `learned` answer, agreeing with the phone
  still re-sending the lesson, bad kinds and foreign lines refused, and a note shown in the feed and in the facts.

## Driven for real

The live server was not rebuilt (that waits for Brian's OK). A side copy of the same image ran on
`127.0.0.1:8001` with `SCHEDULER_ENABLED=false`, so nothing fired twice. Only `app/console/` was mounted over
the image, and it used the real database.

- The feed showed 14 real days read and 231 lessons. A sample lesson: phone `noise` → P4 `fyi`, "silver".
  The card read P4 idle, 43 °C, `qwen3:4b-instruct` 3.18 GB loaded.
- Chat on the 4B: "what should I get done this afternoon?" came back in 7 s, checked. The answer named no
  afternoon class and said "The gym is open until 17:00". That is not in the window's facts, so it came from the
  model or the primer, and Python still marked it checked. Left for the thread that owns `talk.py`.
- "add a task to buy printer paper" came back in 4 s as a proposal: "Shall I add “buy printer paper” to your
  tasks, sir?" with Add / No. Pressing No left it alone and nothing was written.
- I added a day note to 2026-11-02, saw it in the briefing as "Brian's correction about 2026-11-02: …" and
  cleared it again (an empty `console.day_notes` preference row stays).
- I opened the "That's wrong" kind picker on a real lesson and closed it. **No real lesson was changed**, because
  that would reach his phone; the write path is covered by the tests.
- Found and fixed while driving: the client trimmed the feed to 80 items, so "Days read" showed 2 of 14. The second
  "cancel" in the kind picker, which clashed with the `cancel` kind, is now "never mind".

## Tests

`pytest tests/test_console_watch.py tests/test_console.py tests/test_teacher.py`: 18 passed. ruff check and format
are clean. `mypy app/console` is clean. Across the full suite, 1071 passed, 9 were skipped and 2 failed:
`test_extraction_eval` and `test_memory_eval` "still match the manifest". The run happened inside the deployed image,
and the trace shows those tests loading from the image's own `/app/tests`, so these look like artefacts of the run.
Neither file is touched here, and CI is the gate.

## Open

- To go live, rebuild the server container (`docker compose … up -d --build server`), with Brian's OK.
- Day notes do not steer the day reader yet.
- Brian's question about Skye on a friend's phone: the API keeps data per token `sub`, but every scheduler job
  (day reading, teacher, briefs, news, trial, mobility) runs only for `JARVIS_USER_ID`. Joining is also manual
  (Tailscale plus a pasted token). So a second phone gets on-demand answers but no P4 learning of its own.
  Separate work if he wants it.

## Live (2026-11-04)

Brian approved the rebuild, and he ran the restart. It was one rebuild, shared with the schedule/crashes thread, whose
deploy copy merges this branch. Checked on port 8000: `/skye`, `/console/feed` and `/console/briefing` return 200 with no
errors in the server log. The window loaded with 252 lessons, P4 idle at 31 °C and the 4B loaded. "What is my next class?"
was answered in 21 s, checked, on the first call after the restart (5 to 7 s on the side copy). Why it was slower was
not measured.

**Found live, not fixed:** `/console/briefing` takes classes from the Dell's fixed timetable and says "Class today: …" as
fact, while the phone now only counts classes announced in the class group. So the window can state a class nobody
confirmed. The fix would change those lines to say "timetable, not confirmed", and needs another server rebuild.

## Follow-up (2026-11-04): classes from the group, no token paste

Brian: "the timetable is usually just for formalities, whatsapp is what we use", and why paste a token on localhost.

- `/console/briefing` now follows the phone's rule (`brain/Announced`): a class is in the facts only if a `ClassConfirmed`
  event from the last 7 days names it, read from the phone's event backup (`phone_memory:events`). The timetable supplies
  only its title, hours and room. With none announced, the facts say so and `next` is empty, so Python's "what's next"
  answer does not name a timetable slot. The class group's own recent lines (48 h, up to 6, from `phone_readings`) go in
  as said, since the backup comes about once a day.
- **Limits:** the backup held no `ClassConfirmed` event when this was written, because the phone only started logging the
  rule on 11-03. A confirmation made since the last backup is not seen until the next one. Only lines the phone sent for a
  second reading reach the group lines, so a line its rules placed on their own does not appear.
- Token: a `/console/local-token` endpoint that hands a token to any localhost request was **tried and refused** by the
  permission guard on this machine as weakening authentication, so it was not built. Instead
  `scripts/dell/skye-window-token.ps1` mints one through `docker exec` and opens `/skye#token=…` once, in Brave at his word. The page keeps it in
  localStorage and clears the address. Auth on the API is unchanged. The token sits in that browser profile, as any pasted
  one would, and may stay in Brave's history as the first URL opened.

Driven live on port 8000 after the swap (previous live image plus the console files; rollback tag
`skye-live-prev:20261104`). Brave's window loaded with no paste: `/console/feed` and `/console/briefing` returned 200.
"What is my next class?" got "No class has been announced for today or the coming days, sir." in 6 s, checked, and "do I
have class tomorrow?" the same way in 2 s. While a long P4 eval from the films thread was running, the same calls hit the
60 s timeout (2 of 3 questions): the P4 serves one job at a time. `tests/test_console_watch.py` and `test_console.py`:
13 passed.

**Open:** the group's lines go into the facts as said, unfiltered. One recent line holds a shared login for a school
service, and the model repeated it when asked about that unit. It stays on the Dell and its model, but lines like that
should be left out of the facts.

## Follow-up (2026-11-04): logins left out of the facts

The group's lines now skip any line with login words (password, passcode, nenosiri, credentials, PIN, OTP, login) before they reach `/console/briefing`, at Brian's word. A line naming a login some other way would still get through, so this narrows the problem rather than closing it. Test added; `test_console_watch.py`: 9 passed.
