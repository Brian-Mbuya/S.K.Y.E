# Handoff audit, raw results (2026-11-05, 22:00 to 22:30 EAT)

For ChatGPT's review. Goes with `docs/HANDOFF.md` and `2026-11-05-handoff-detail.md`. Branch `handoff-2026-11-05`, off `films-2026-11-05` (f985c58).

**This commit adds only documents.** The branch also merges `timetable-ocr` (50ad838), reviewed in its own report. All results below were measured before that merge.

Rules kept: no APK built or installed, no container rebuilt or restarted, drivers untouched, no 8B loaded, the other
threads' worktrees untouched, nothing written to the Dell DB or the phone. No secret values or chat lines appear here.

**Not done, and why.** One attempted fix: copying `.signing/android-signing.properties` to `C:\SkyeBackup`. The session's
permission guard refused it as handling a credential. I did not work around it; it is on Brian's list.

Temporary side effects:
- Several API tokens minted inside the server container for read-only calls. Never printed or stored.
- The installed APK pulled once to read its signing certificate, then deleted.

## Summary

| # | Check | Result |
|---|---|---|
| 1 | Docker, server health | OK. `/readyz` degraded only for hosted OCR with no key |
| 2 | Ollama, P4, guardian | OK |
| 3 | Autostart after power cut | **BROKEN for unattended restart**: auto sign-in off, BIOS unknown. Tailscale OK, Docker OK after sign-in |
| 4 | Backups | OK on the Dell. **Signing passwords not backed up, nothing offsite** |
| 5 | Phone link | OK. **Tailscale not forced on, battery read 1%** |
| 6 | OTA | **Not running**: Dell 595, phone 605, no task, no secrets |
| 7 | Git | Pushed. `main` a week behind, CI red on recent branches, three unmerged feature branches |
| 8 | Nightly jobs | OK by evidence. Current image is 6 h old, so no complete scheduled night under it |

## 1. Docker and server

`docker ps -a`:
```
docker-server-1   docker-server            Up 5 hours (healthy)   127.0.0.1:8000->8000/tcp
docker-backup-1   postgres:16-alpine       Up 8 hours             5432/tcp
docker-db-1       pgvector/pgvector:pg16   Up 8 hours (healthy)   127.0.0.1:5432->5432/tcp
```
- No `storage` container exists.
- `docker inspect ... RestartPolicy`: all three `unless-stopped`.
- Server: started 2026-11-05T13:44:13Z, restarts 0. `APP_VERSION=dev`, `PROACTIVE=0`, `USER=brian`, embeddings ollama/embeddinggemma.
- Compose project directory: `B:\Skye\jarvis\docker`.
- `/health` is 404, the real endpoints are:
  - `/healthz` 200 `{"status":"ok","version":"dev"}`, locally and through `https://desktop-fs9m524.tail126952.ts.net/healthz`.
  - `/readyz` 200 `degraded`: database ok, embeddings ok, model_ids "no API key configured for hosted role(s): multimodal_ocr".
- `/learning/p4` 401 with no token, 200 with one:
  - verdict `idle`, Ollama up, guardian fresh at 42 C.
  - days: waiting 0, failed 0, read 16, last_read_day 2026-11-04, last_read_at 2026-11-04T21:13:54Z, last_error null.
  - week: 2026-10-26, read 2026-11-01T16:54Z, no error.
  - records: confirmed 1, rejected 1.
- **What the live image is.** `tar` of `/app/app` from the container, compared with `git archive origin/films-2026-11-05 server/app`,
  ignoring line endings: 0 differences. The live server is exactly that branch's `server/app`.
- Errors in the last 6 h: one task read timed out on Ollama at 13:48 UTC, just after the restart.

## 2. Ollama, P4, guardian

- `ollama ps`: `qwen3:4b-instruct-2507-q4_K_M`, 3.2 GB, 100% GPU, context 4096, 24 h keep-alive.
- `ollama list` includes `qwen3:8b.disabled-bsod` (renamed), not loaded and not used by any role.
- `nvidia-smi`: Tesla P4, driver 551.78, 31 C at the time, 3138 of 7680 MiB, 0% use.
- Telemetry maximum: 63 C on 11-05, 66 C on 11-04.
- Roles in DB `models`: default, extraction, reflect = the 4B instruct; cheap = `qwen3:1.7b`; multimodal_ocr = hosted Gemini.
- Guardian: `Get-CimInstance Win32_Process` shows 1 process (PID 1620, started 13:57:13). The script holds a named mutex.
- Start method: `Startup\Jarvis P4 guardian.lnk`. Not Task Scheduler.
- `B:\JarvisAI\p4\status.json`: fresh, `dell_server ok`, `dell_docker up`, `ollama_up true`, last_heal "14:58:44 copied jarvis-20261105-115811.dump".

## 3. Autostart

| Item | Result |
|---|---|
| `AutoAdminLogon` | Unset, so off |
| Sign-in on 11-05 | Console session logged on at 13:56, one minute after the 13:55:54 boot |
| Docker Desktop | HKCU Run key present. Started 13:57:45 on 11-05. `settings-store.json` `AutoStart=False`, which disagrees |
| Tailscale service | Running, Automatic. Also `Tailscale.lnk` in Startup. `tailscale serve`: tailnet only, `/` → `127.0.0.1:8000` |
| Scheduled tasks | **None** matching skye, jarvis, backup, ollama, guardian, docker or sync. The only non-Microsoft task is `nWizard_{...}` |
| Sleep | AC standby 0, AC hibernate 0 (never). DC values do not apply |
| BIOS AC Recovery | Not readable from Windows: **UNKNOWN** |

Event log, last 14 days:
- Event 41 (unclean stop): the query's limit of 12 was reached, all with bugcheck 0.
- Event 6008 (unexpected shutdown), the recent ones: 11-02 02:26, 11-02 23:19, 11-03 16:47, 11-05 05:34.
- These events are stamped 10-31 18:50 or so because of the clock fault below.

Clock (Kernel-General event 1):
```
old=2026-10-31T15:51:21Z new=2026-11-05T10:56:16Z
old=2026-10-31T15:51:25Z new=2026-11-03T17:14:45Z
```
At each boot Windows starts at a stale date and corrects itself once online.

Runtime Claude dependency: `git grep -iE "anthropic|claude\.ai|claude-"` over `server/app`, `android/app/src/main`,
`scripts/p4`, `docker` on `films-2026-11-05` gives 0 hits. `~/.claude/scheduled-tasks` has nothing listed.

## 4. Backups

`C:\SkyeBackup` newest first:
```
11-05 16:43  4589 KB  jarvis-2026-11-05-before-films-time.dump (manual)
11-05 14:58  4739 KB  jarvis-20261105-115811.dump
11-05 01:35  4682 KB  jarvis-20261104-223549.dump
11-04 21:16  4634 KB  jarvis-20261104-181638.dump
11-04 08:54  1306 KB  jarvis-2026-11-04-before-0038.dump (manual)
11-04 03:14  1280 KB  jarvis-2026-11-04-before-window.dump (manual)
11-03 21:17  1406 KB  jarvis-20261103-181705.dump
11-03 13:30  1191 KB  jarvis-2026-11-03-before-0037.dump (manual)
10-27 01:44     3 KB  release-key.jks
```
- Newest automatic dump is about 7 h old. Pass.
- Dump mechanism: `docker-backup-1` loops `backup.sh` and sleeps 24 h, or retries in 1 h after a failure. After the 11-05 boot its first run failed because the DB was not yet up. The retry succeeded.
- Copy to C: is by `dell-heal.ps1`, called by the guardian every 10 minutes.
- Weekly dump in `docker/backups/weekly`: newest 11-01.
- Disks: B: is a WDC 466 GB HDD (63 GB free), C: an Intel 238 GB SSD (154 GB free). Same machine.
- Restore: **not tested**.

Signing:
- `.signing/release-key.jks` and `.signing/android-signing.properties` exist and are gitignored.
- `C:\SkyeBackup\android-signing.properties` is **missing**.
- `keytool` SHA-256 of the certificate: identical (26:5F:6A:1D...1C:64) for the live key, the backup key, the staged APK and the APK installed on the phone. The stored password opens both keystores. So the backup is the right key.

Phone learning copy (`preferences`, Nairobi time): `phone_memory:events` 11-05 19:16 (399 KB), `lessons` 19:16 (245 KB),
`answers` 19:16 (4 KB), `sensors` 19:16 (3 KB). The server also allows `routine`, `spots`, `places`, `budgets`, which do
not exist as rows. That is expected: `PhoneMemory.gather` sends only these four, and places and routine appear to travel inside them. Restore not driven.

## 5. Phone

- `adb devices`: one device, TECNO. Package `com.jarvis.app`.
- `versionName=0.2.local.605`, `versionCode=1497058`, updated 2026-11-05 18:06.
- Home role holder: `com.jarvis.app`.
- Alarms (`dumpsys alarm`): 13 entries: 1 `ROUTINE_TICK`, 12 `FIRE_REMINDER`. Next 11-06 00:00 (tick), 11-06 06:00, 11-09 12:00, 11-10 06:00. Last 11-18 15:00. Routine tick fire count 162+.
- WorkManager jobs: 3.
- Battery: `deviceidle whitelist` has `user,com.jarvis.app`. Standby bucket 5 (EXEMPTED). `RUN_ANY_IN_BACKGROUND` default allow.
- `dumpsys battery`: **level 1**, status 2 (charging), USB powered, 34.6 C. Read twice with the same result.
- Permissions: notification listener enabled, usage access allowed. Notifications, fine and background location, calendar read and write, activity recognition, Bluetooth connect all granted. No accessibility service. Overlay default.
- Tailscale: VPN connected on `tun0` over Wi-Fi, validated. App version 1.104.4. **Not** in the idle whitelist. Standby bucket 10. `always_on_vpn_app` null.
- Watch (from the link's dump): connected, battery 35, seen 22:11. The step counter was being re-dialled at 21:41.
- Phone health line: worker ok, failed runs 0, finding `UPDATES`: the Dell serves an older build.
- Model reads counter: `dell 0 · phone 77 · waiting on a brain 2`. Film slate: 29 titles, read 27/3548.
- Latest sync seen on the server: `POST /context/events:batch` and `/learning/decisions:batch`, 200, at 2026-11-05T19:07:50Z (22:07 EAT). 241 such POSTs in about 6 h.

Also on the device: `com.jarvis.app.debug.test`. The `com.jarvis.app.debug` app is gone, leaving history in the alarm dump only.

## 6. OTA

- `docker/updates/version.json`: 0.2.local.595, code 1495744, published 11-04. `/app/update/check?version_code=1497058` gives `{"available":false,"status":"server_behind",...}`. `/app/update/latest.apk` with a token: 206 on a range request.
- `docker/updates/releases/`: newest 558 (10-30).
- `scripts/sync-android-release.ps1`: **not scheduled**. `scripts/install-android-update-sync.ps1` would install it. If it were, the unsigned CI asset and its version code would still need checking.
- `gh secret list -R Brian-Mbuya/jarvis`: empty, exit 0. So CI builds unsigned.
- `android-latest` release assets last updated 2026-10-29. Last `android-ota.yml` run: 10-29, on main.

## 7. Git

After `git fetch` (no local branch has unpushed commits):

| Ref | Tip | Note |
|---|---|---|
| `origin/main` | cb366ce, 10-29 | Merge of PR 28 |
| `origin/films-2026-11-05` | f985c58, 11-05 | **Live server** |
| `origin/calendar-sync` | f10256b, 11-05 | films-05 + 1 commit, Android only. CI failed |
| `origin/home-body-onescreen` | a572dd3, 11-05 | films-05 + 1 commit, Android only. CI failed |
| `origin/timetable-ocr` | 50ad838, 11-05 | 1 commit off 6554a8d, not in films-05. CI failed |
| `origin/fixes-2026-11-03` | 32a5115, 11-05 | Contained in films-05 |
| `origin/self-learning` | 6554a8d, 11-04 | Contained in films-05 |

- `B:\Skye\jarvis`: on `films-2026-11-04`, behind 18. Modified `server/app/console/__init__.py`. Untracked `docs/reports/2026-11-03-dell-skye-window.md`, `scripts/dell/`, `server/app/console/skye.html`, `server/app/console/watch.py`, `server/tests/test_console_watch.py`.
- `docker/` and `scripts/p4/` in that checkout are identical to films-05.
- Worktrees: `jarvis-cal`, `jarvis-fixes`, `jarvis-home`, `msg-reading`, one in a Temp scratchpad.
- Open PRs: 33, 32 (dependabot), 31, 30, 29 (dependabot), 27 (dependabot), 26 (dependabot), 25 (dependabot), 23. No PR exists for anything since 11-03.
- Tags: `android-latest` only.
- Rollback images: `skye-live-prev:20261105-films`, `20261104-tasks`, `20261104-self`, `20261104-login`, `20261104-films`, `20261104`.
- Alembic: DB at `0038_films`, equal to the newest migration on all checked branches.

CI on recent pushes (films-05 run 42052192340, home run 42089400124; calendar run 42089174619 failed the same two jobs):
- `server`: `ruff check .` "Found 180 errors."
- `android`: 1088 tests, 1 failed, 1 skipped: `AnnouncedTest` "an extra class announced for a unit with no row that day becomes a block" (`AnnouncedTest.kt:59`). Not diagnosed.
- `main` was last green on 10-29.

## 8. Dell background jobs

All in APScheduler inside the server (`server/app/scheduling/scheduler.py`). Task Scheduler runs none. Logs reach back only to the current container (13:44 UTC), so older runs are read from DB rows.

| Job | Schedule | Last evidence |
|---|---|---|
| reminder tick | 30 s | Fired 1 reminder at 15:30 UTC |
| reflect (days, then self-exam, teacher, group dates) | start + 60 s, every 6 h | Backlog "not started: card climbing (31 to 44 C)" 13:46 UTC, self-exam 9 of 12 at 13:50, teacher 20 readings at 13:52. Last day read 11-05 00:13 EAT |
| week read | Sunday 19:05 Nairobi | 11-01 |
| films judge | every 30 min, only before 08:00 Nairobi | `film_titles.judged_at` by hour: 11-04 09h 18 (hand run), 11-05 01h 1, 02h 3, 04h 1, 05h 3, 11-05 16h 9 |
| films catalogue | every 6 h, start + 5 min | `films.catalog` last changed 11-04 09:00 |
| world news | every 3 h | 7 headlines at 16:49 EAT |
| mobility | every 15 min | Every 15 min, last seen 19:00 UTC |
| trial | 03:30 Nairobi | No log line in this container (it logs only when it scored something) |
| retention, warm, command jobs | Intervals | Running without errors in the logs. Warm: the 4B stays loaded |

DB rows at audit time: `context_events` 17,351 (latest 22:07), `phone_readings` 610 (21:37), `day_digests` 16 (11-05 00:11), `reminders` 33, `tasks` 19, `film_titles` 57,857 with 35 judged, `film_feedback` 0, `knowledge_records` 2, `claims` 0, `memories` 0, `message_vectors` 0, `command_jobs` 0.

`learning.self_harvest` and `llm.understand.labels` last changed 11-04 10:51. I read that as no new verdicts since, not as a failure, but did not prove it.

`/learning/task-read` in the logs: 0. Still not seen from a real message.

## Open

Everything open is in `docs/reports/2026-11-05-handoff-detail.md`, sections 6 and 8.

Tests: none run; no code changed. The "Deploy the server" and "Build the APK" recipes in the detail report were not executed tonight.
