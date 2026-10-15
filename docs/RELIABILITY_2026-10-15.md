# Backend reliability pass, 15 Oct 2026

Branch `ecosystem`, from `01755a7` to `77c64ce`. Release `0.2.local.449` is staged on the Dell and has not yet
been driven on the phone.

## Done (each one committed and tested)

| # | Milestone | Root cause found in code | Fix | Tests run |
|---|---|---|---|---|
| 1 | Wake alarms | `ClockAlarms.set` reported success when the intent was sent, not when the alarm was stored. A `clock` row was never armed, so if the Clock app ignored the intent, nothing rang. | `ClockAlarms.verify/judge` reads Android's next alarm clock. `LocalReminders.checkClock` runs 4 s after an alarm is set and again on every tick. If the alarm is missing, the row becomes Skye's own exact alarm. That gives one authority per wake-up, so the same alarm never rings twice. | `ClockAlarmsTest`, full phone suite |
| 2 | Message intake | (a) The listener's `runCatching` swallowed intake failures, so the line was lost. (b) On reconnect, notifications were replayed only to `Replies`, never to intake. (c) A line without the app's own time got `stamp = null`, so the same words sent again were dropped as duplicates. | (a) `MessageIntake.handleSafely` keeps a failed line as `FAILED` with its stage and error class, logs `MessageFailed`, and retries it each tick up to 3 times, then marks it `FAILED_FINAL`. (b) Reconnect reads the chat notifications still in the shade; stable ids mean nothing is doubled. (c) Lines without their own time use the notification's `when`. The dump now shows messages by outcome and the last failures. | `MessageIdsTest`, `HardMessagesTest`, `CorpusFixesTest`, full phone suite |
| 4 | P4 observability | Only `/healthz`. You couldn't tell an idle P4 from a broken one. | `GET /learning/p4` shows the revision, the role models, Ollama's state and the loaded model (it never loads one), the guardian's freshness, digests waiting, read and failed (with the last error), the weekly run, records, and a one-word verdict. | `test_p4_status.py`, `test_records.py` |

Also today: a GPU safeguard. The 8B crashed the Dell four times (0x10E). Every role is back on the 4B, the 8B's
manifest is renamed so nothing can load it, and the guardian sets `OLLAMA_MAX_LOADED_MODELS=1` and
`OLLAMA_NUM_PARALLEL=1`.

## Not deployed

The Dell server still runs the build from before the `/learning/p4` route. Per the brief, it is not restarted
without his say. To deploy from this branch:
`JARVIS_DEPLOY_VERSION=$(git rev-parse --short HEAD) docker compose --env-file server/.env -f docker/docker-compose.yml up -d --build server`.
Then check that `GET /healthz` reports that version, and that `GET /learning/p4` (with his token) answers.

## Still to verify on the phone (not done in this session)

1. Say "wake me at 6:30". Then run `adb shell dumpsys alarm | grep -i next` and confirm the Clock app's alarm.
   Turn it off in the Clock app; on the next tick, Skye's dump should show the row became Skye's own alarm.
2. Force-stop Skye while a WhatsApp notification is in the shade, then reopen Skye. The line should appear
   once in the dump's MESSAGES section.
3. Reboot the phone. Skye's own alarms re-arm through `rebuild`; the Clock app keeps its own.

## Backlog, in priority order

1. **Event registration lifecycle (brief §3).** An agreed meeting is already accepted on its own
   (`ChatRead.Agreed`, confidence 0.8); a direct-chat plan or a poster becomes a proposal card; and
   `Consequence.sameEvent` merges announcements across groups. What's missing: checking that an accepted event
   reaches `ClassChanges.apply` and gets a heads-up armed (the reminder after an event is accepted isn't proven
   by any test), and showing the lifecycle state (proposed, accepted, armed) on the card.
2. **Phone-model job states (brief §6).** Turn `JobStore` outcomes and `Gate` reasons into a "why not run"
   line in the dump. Add an explicit "model file missing" state so a model that isn't there is reported as
   unavailable instead of being tried.
3. **The phone reads `/learning/p4`.** The Settings status card and HOME's DELL dot should take its verdict.
4. **Repeating wake alarms.** These go to the Clock app with no row, so the night plan doesn't see them and
   they can't be checked. Keep a row per occurrence, or read the Clock app's next alarm.
5. **`deploy-dell.sh` checks out `main`,** while the work is on `ecosystem`. Make the branch explicit and print
   the version afterwards.
6. **Dead or dormant code.** None was removed. `HudInbox` (the INBOX page) is unused since the redesign but is
   still reachable from the in-app JARVIS page, so it stays for now.

## Limits, plainly

- The P4 safely runs only the 4B instruct (about 3.2 GB) over Vulkan. The 8B crashes the card even when it is
  the only model loaded.
- The phone's 0.6B model labels messages with one word. Code validates the rest and nothing user-facing
  depends on it.
- Android shows Skye only the next alarm on the phone. A Clock alarm hidden behind an earlier one stays
  "unknown" until its turn.
