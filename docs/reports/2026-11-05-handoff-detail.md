# Skye: final handoff (2026-11-05)

> Full detail behind `docs/HANDOFF.md`, measured before the timetable merge. Where they differ, `docs/HANDOFF.md` wins.

For Brian and for ChatGPT, who maintains this from GitHub from now on. Measured on the Dell and the phone on
2026-11-05, 22:00 to 22:30 EAT. The raw results are in `docs/reports/2026-11-05-handoff-audit.md`.

**The short answer.** Nothing Skye runs depends on Claude. While the Dell has power and someone is signed in to
Windows, it keeps working and learning alone, and the phone works without the Dell. The biggest gap is the
restart: after a power cut, nothing on the Dell starts until a person signs in, and possibly until a person
presses the power button. The Dell lost power or hard-stopped at least 4 times from 2 to 5 November.

Status words used below:
- **PROVEN ON PHONE**: seen working on the real TECNO phone.
- **PROVEN ON DELL**: seen working on the live server, with logs or database rows.
- **CODE ONLY**: built and maybe unit-tested, never driven for real.
- **NOT INSTALLED**: pushed to a branch, not on the phone at audit time.

---

## 1. What Skye is

Skye (package `com.jarvis.app`, formerly Jarvis) is a personal assistant for one person. The LLM is only the
reasoning layer. Plain software owns storage, scheduling, alarms and permissions (`CLAUDE.md`, "Non-negotiables").

```
 TECNO phone (the home launcher)                     Dell OptiPlex (Windows 11)
 ┌───────────────────────────────┐                   ┌────────────────────────────────────┐
 │ Skye app: Kotlin, Compose,    │  HTTPS on the     │ tailscale serve → 127.0.0.1:8000   │
 │ Room, WorkManager             │  tailnet          │ Docker Desktop:                    │
 │ Alarms, plan, rules, outbox   │ ────────────────► │  docker-server-1 FastAPI+APScheduler│
 │ On-device small model         │ desktop-fs9m524.  │  docker-db-1     Postgres+pgvector │
 │ Notification reader, sensors  │ tail126952.ts.net │  docker-backup-1 daily pg_dump     │
 │ Watch over BLE                │ ◄──────────────── │ Ollama 0.33.3 (portable, Vulkan)   │
 └───────────────────────────────┘  update check,    │  on the Tesla P4 (8 GB)            │
                                    reflections,     │ P4 guardian (PowerShell, at logon) │
                                    lessons, films   └────────────────────────────────────┘
```

**Phone modules** (`android/app/src/main/java/com/jarvis/app/`):
- `launcher`, `ui`, `surfaces`: the BODY · HOME · TASKS · MONEY screens.
- `brain`, `cognition`, `reasoning`, `ai`: rules, the plan, the on-device model.
- `sensors`, `places`, `capture`: notifications, location, usage.
- `control`, `notifications`: alarms, calendar, phone settings.
- `data`: Room, sync, outbox.
- `updates`: OTA. `watch`: the BLE watch.

**Dell modules** (`server/app/`):
- `learning`: day reading, self-exam, teacher, task reading.
- `films`, `world_news`, `academics`, `tasks_api`.
- `phone_memory`: a daily copy of what the phone learned.
- `console`: the `/skye` window. `scheduling`: every background job. `app_updates`: OTA.

**Design rule:** the phone must stay whole without the Dell. `docs/DELL_OFF.md` lists each feature's fallback.
Writes wait in the phone's outbox. Finished days wait as `digest:YYYY-MM-DD` and the Dell reads the backlog on start.

**The P4 runs** `qwen3:4b-instruct-2507-q4_K_M` for the `default`, `extraction` and `reflect` roles, and
`qwen3:1.7b` for `cheap`. `multimodal_ocr` still points at hosted Gemini, and there is no key.

**The model must not change to an 8B.** Loading an 8B model blue-screens the Dell. The file is renamed
`qwen3:8b.disabled-bsod`, so do not rename it back or load it.

**The 4B writes blanks under any JSON schema here.** Use plain JSON mode (found 11-05; check this for any new role).

---

## 2. What works, and how sure we are

| Thing | Status | Evidence and date |
|---|---|---|
| App running as home launcher, build 0.2.local.605 | PROVEN ON PHONE | `dumpsys`, role holder, 11-05 |
| Alarms armed on the phone | PROVEN ON PHONE | 12 reminders + 1 routine tick in `dumpsys alarm`, 11-05. Arming only: I did not watch one ring tonight |
| Routine tick fires in the background | PROVEN ON PHONE | Fire count 162+ in `dumpsys alarm`, 11-05 |
| Reading notifications and chat lines | PROVEN ON PHONE | Listener enabled, the link dump shows today's lines handled, 11-05 |
| Watch link | PROVEN ON PHONE | Connected over BLE with pulse readings today, 11-05. Its step counter link was re-dialling at 21:41 |
| Phone → Dell sync (events, decisions, readings) | PROVEN ON DELL | Last 22:07 EAT, 241 POSTs in about 6 h, 11-05 |
| Daily copy of phone learning to the Dell | PROVEN ON DELL | 4 parts saved 19:16 EAT, 11-05 |
| Restoring that copy onto a fresh install | CODE ONLY | `PhoneMemory.restoreIfFresh`. Not driven tonight, no report shows it on a real reinstall |
| Task from the bar reaches the Dell, "done" closes it | PROVEN ON PHONE | 10-27. Not re-driven since |
| Gym hours from the bar, with Undo | PROVEN ON PHONE | Build 595, 11-05 (`2026-11-04-bar-model.md`) |
| First real film offer | PROVEN ON PHONE | 11-05 18:08, build 605, notice posted |
| Films: his answers moving the next offer | CODE ONLY | `film_feedback` has 0 rows |
| Films: P4 judging plots at night by itself | PROVEN ON DELL, partly | 8 titles between 01:00 and 05:59 on 11-05, then the Dell went down. No full night yet |
| P4 reads each finished day | PROVEN ON DELL | 16 days read, 0 waiting, 0 failed. Last read 11-05 00:13 EAT |
| P4 reads the week (Sunday 19:05) | PROVEN ON DELL | Last run 11-01. Next 11-08 |
| Self-exam on his verdicts | PROVEN ON DELL | 9 of 12 right, 11-05 16:50 EAT. Only 12 verdicts, so a thin exam |
| Teacher checks the phone model's readings | PROVEN ON DELL | 20 checked, 11-05 16:52 EAT |
| P4 forms and names tasks from a real message | CODE ONLY | 0 `/learning/task-read` calls in the current container's logs (about 6 h). Never seen from a real message |
| News, mobility predictions | PROVEN ON DELL | 7 headlines 16:49 EAT, mobility every 15 min, 11-05 |
| `/skye` window on the Dell | PROVEN ON DELL | Page answers 200, shortcut present; earlier use 11-04 |
| Daily DB dump, copied to the second disk | PROVEN ON DELL | 11-05 14:58 EAT |
| Restoring a DB dump | CODE ONLY | `docker/restore.sh` exists. **Not tested tonight, and I found no test on record** |
| Self-heal of containers and Ollama | CODE ONLY for the failure path | Guardian is running and reports healthy. I forced no failure. Its Docker start was written after a real incident on 10-28/29 |
| Calendar both ways, past this week | NOT INSTALLED | Branch `calendar-sync`, 11-05 |
| HOME and BODY fit one screen | NOT INSTALLED | Branch `home-body-onescreen`, 11-05 |
| Timetable import reading pictured PDFs | NOT INSTALLED or unknown | Branch `timetable-ocr`, in no other branch |
| Dell OCR of photographed pages | Broken by config | `/readyz` says degraded: the role is hosted and has no API key |

**What Skye has actually learned is still thin.** On the Dell, `claims`, `memories` and `message_vectors` have
0 rows and `knowledge_records` has 2. The real learning is in the phone's prefs and files, with its daily copy on the
Dell, and the older lessons are mostly the lowest confidence tier (audit of 11-04). The phone's counter read
`model reads: dell 0 · phone 77`, so today the phone's small model read messages first and the P4 only checked
afterwards. I did not establish whether that counter is lifetime or since the app last started.

---

## 3. Every connection and its status (11-05, about 22:10 EAT)

| Link | Status | Measured |
|---|---|---|
| Phone → tailnet | UP | VPN connected on `tun0`, validated |
| Phone → Dell `/context`, `/learning` | UP | Latest POST 22:07 EAT, all 200 |
| Dell `tailscale serve` → :8000 | UP | `/healthz` 200 through the tailnet name |
| Server → Postgres | UP | `/readyz` database ok, migration 0038 |
| Server → Ollama (`host.docker.internal:11434`) | UP | `/learning/p4` lists the models, 4B loaded, verdict idle |
| Server → guardian (`B:/JarvisAI/p4/status.json`) | UP | Fresh within 30 s |
| Server → object storage | **ABSENT** | No `storage` container. The pinned image gave 401 on 10-27 and it was never started |
| Server → Gemini | **ABSENT** | No key. Affects the OCR role only |
| Server → FCM push | Not checked | Second path only; phone alarms do not need it |
| Phone → watch (BLE) | UP | Connected, seen 22:11 |
| Phone → notifications, calendar, location, usage | Granted | Dumped 11-05. No accessibility service is used |
| Phone OTA check → Dell | **UP, but offers nothing** | Returns `server_behind`: Dell has 595, phone has 605 |
| GitHub → Dell OTA sync | **NOT RUNNING** | No scheduled task. No repo secrets |
| `gh` on the Dell → GitHub | UP | Logged in as Brian-Mbuya |

---

## 4. Self-healing and autostart

| After... | What brings it back | Status |
|---|---|---|
| Power returns | Depends on the BIOS "AC Recovery" setting | **UNKNOWN.** Cannot be read from Windows. On 11-05 the Dell was down from 05:34 to 13:55 |
| Windows boots | Someone must sign in: `AutoAdminLogon` is unset (off) | **MANUAL. The main gap.** Docker Desktop, Ollama and the guardian all need a signed-in user |
| Tailscale | Windows service, Automatic | OK, starts without sign-in. It has also a Startup shortcut for the tray icon |
| Sign-in → Docker Desktop | HKCU Run key, confirmed by the 11-05 boot (Docker at 13:57). The guardian also starts it if it is not answering | OK. Docker's own `AutoStart` setting reads `False`, which disagrees with the Run key. It worked, but a Docker update could drop the key |
| Sign-in → guardian | `Jarvis P4 guardian.lnk` in the Startup folder. Not Task Scheduler | OK. Exactly 1 running, with a mutex against a second copy |
| Guardian → Ollama | Starts it, restarts it after 3 failed checks | OK when I looked; restart not forced tonight |
| Guardian → containers | Every 10 min: starts any of the 3 that stopped, restarts an unhealthy server | Same |
| Docker → containers | `restart: unless-stopped` on all 3 | OK |
| Server → missed reminders | Reconciles on start | Code |
| Hot card | Guardian unloads the model at 85 C, cuts power at 90 C (the latter needs elevation) | Max today 63 C, 66 C on 11-04. Not triggered |
| Phone reboot | `RECEIVE_BOOT_COMPLETED`, app is battery-exempt, standby bucket EXEMPTED | Settings OK; not rebooted tonight |
| Tailscale on the phone | Nothing forces it | **Weak.** No always-on VPN and no battery exemption. HOME shows a "Tailscale is off" card after an hour |

Scheduled tasks: **there are none** for Skye. All Dell background work is in APScheduler inside the server or in the
guardian.

Sleep on AC is off (never), which is right.

**Fix the sign-in gap** (Brian, at the Dell, because it stores the Windows password in the registry):
run `netplwiz`, untick "Users must enter a user name and password", and enter the password. If the box is missing,
turn off "Only allow Windows Hello sign-in" in Settings → Accounts → Sign-in options, or use Sysinternals Autologon.
The trade-off is that anyone with physical access gets in.

---

## 5. Maintenance cheat-sheet

### Read this first: three traps

1. **`B:\Skye\jarvis` is on a stale branch.** It is on `films-2026-11-04`, 18 commits behind, with uncommitted edits.
   It still matters, because the guardian, `server/.env`, `.signing/`, `docker/updates/` and `docker/backups/` all live
   there. Building the server from it **would ship old code**.
2. **Do not run `scripts/deploy-dell.sh`.** It checks out `main` (10-29) and runs `up -d --build` on every service,
   including the storage image that would not pull.
3. **Do not run `scripts/stage-android-release.sh` in a checkout without `.signing/`.** It silently **creates a new
   signing key**, and the phone refuses any APK signed with a different one. Recovering means a reinstall, and a
   reinstall can lose phone-only learning.

**Never** let the Dell DB overwrite the phone, and never uninstall the app. The phone's reminder sync replaces its list
from a Dell with a valid token, so an empty or old Dell DB plus a token can wipe it. Restore the DB first and check it.

Dell-only notes: the host has no Python or uv, so run server tools inside the container. Ollama started from a tool
shell dies with that shell; let the guardian own it.

### Check everything

```powershell
docker ps -a
curl.exe http://127.0.0.1:8000/healthz
curl.exe http://127.0.0.1:8000/readyz
ollama ps
nvidia-smi
type B:\JarvisAI\p4\status.json
dir C:\SkyeBackup
adb shell dumpsys package com.jarvis.app | findstr versionName
docker logs --since 1h docker-server-1
```

`/readyz` showing `degraded` only for `multimodal_ocr` is the known state.

Token for an authenticated call (for example `/learning/p4`):

```powershell
docker exec docker-server-1 uv run --no-sync python -m scripts.mint_token
```

### Deploy the server

I did not run this tonight. It follows from the live state: the image's `app/` matches `films-2026-11-05` exactly while
the compose project's directory is the stale checkout.

```powershell
git -C B:\Skye\jarvis fetch origin
git -C B:\Skye\jarvis worktree add --detach B:\Skye\build-server origin/<branch>
docker tag docker-server:latest skye-live-prev:<YYYYMMDD-label>
docker exec docker-backup-1 sh /usr/local/bin/backup.sh
docker build -f B:\Skye\build-server\docker\Dockerfile -t docker-server:latest B:\Skye\build-server
cd B:\Skye\jarvis
docker compose --env-file server/.env -f docker/docker-compose.yml up -d --no-deps --no-build server
docker compose --env-file server/.env -f docker/docker-compose.yml exec -T server uv run --no-sync alembic upgrade head
curl.exe http://127.0.0.1:8000/healthz
```

`--no-deps` matters: the server's `depends_on` includes `storage`. The shorter `docker compose up -d --build server`
builds from whichever checkout you are in and also tries to bring up `storage`.

Any new deploy must contain `films-2026-11-05` or a later branch made from it.

### Model profile

The Dell host has no uv, so use the container:

```powershell
docker exec docker-server-1 uv run --no-sync python -m scripts.model_profile
docker exec docker-server-1 uv run --no-sync python -m scripts.model_profile p4-instruct
```

The first shows the table, the second applies. Check the profile names in `server/scripts/model_profiles.json`
and refuse anything that loads an 8B.

### Run the server tests

```powershell
docker run --rm -v B:/Skye/jarvis:/repo -v skye-testvenv:/venv -w /repo/server -e UV_PROJECT_ENVIRONMENT=/venv docker-server:latest uv run --no-sync pytest
```

From Git Bash, set `MSYS_NO_PATHCONV=1` first. Point the first mount at the checkout you actually mean to test.

### Build, sign and install the APK

Build in a fresh worktree of the right branch, with a temporary copy of the signing folder:

```bash
git -C /b/Skye/jarvis worktree add --detach /b/Skye/build-apk origin/<branch>
cp -r /b/Skye/jarvis/.signing /b/Skye/build-apk/.signing
cd /b/Skye/build-apk && bash scripts/stage-android-release.sh
```

Then make it available over the air, and remove the key copy:

```bash
cp /b/Skye/build-apk/docker/updates/jarvis-latest.apk /b/Skye/build-apk/docker/updates/version.json /b/Skye/jarvis/docker/updates/
rm -rf /b/Skye/build-apk/.signing
```

Or install over USB. A direct `adb install` has dropped the USB link on this phone, so push first:

```bash
adb push /b/Skye/jarvis/docker/updates/jarvis-latest.apk /data/local/tmp/skye.apk
adb shell pm install -r /data/local/tmp/skye.apk
```

After an install the phone (HiOS) may ask "Select a Home app". Pick Skye.

Tests: `cd android && ./gradlew testDebugUnitTest`. JDK and SDK are at `B:/JarvisAI/android/`.

### Roll back

**Server:** `skye-live-prev:20261105-films` is the image before the current one (built about 26 h before the audit).

```powershell
docker tag skye-live-prev:20261105-films docker-server:latest
cd B:\Skye\jarvis
docker compose --env-file server/.env -f docker/docker-compose.yml up -d --no-deps --no-build server
```

Older: `skye-live-prev:20261104-tasks`, `-self`, `-login`, `-films`, `skye-live-prev:20261104`. Migrations are not rolled
back by this. All of them are at or below 0038 on the current DB, so check before going far back.

**APK:** Android refuses a lower version code on a release build, so you cannot simply reinstall an old APK, and
`docker/updates/releases/` stops at build 558 anyway. To go back, rebuild the old commit: the version code comes from
the clock, so it installs as newer.

### Where things live (paths only)

| What | Where |
|---|---|
| Server secrets | `B:\Skye\jarvis\server\.env` (gitignored) |
| Signing key and its passwords | `B:\Skye\jarvis\.signing\` (gitignored) |
| Key backup | `C:\SkyeBackup\release-key.jks`. **Its passwords are not there yet** (see section 8) |
| DB dumps | `B:\Skye\jarvis\docker\backups\daily`, `...\weekly`, and the last 7 at `C:\SkyeBackup` |
| Phone learning copy | Postgres, `preferences` rows `phone_memory:*`, so also inside each DB dump |
| Models and Ollama | `B:\JarvisAI\models`, `B:\JarvisAI\Ollama` |
| P4 telemetry | `B:\JarvisAI\p4\telemetry-YYYY-MM-DD.csv` |
| OTA folder | `B:\Skye\jarvis\docker\updates` |

The DB user and password in compose are the fixed `jarvis`/`jarvis`, published on loopback only.

---

## 6. Known weak spots

1. **Power.** Event logs show unexpected stops at 11-02 02:26, 11-02 23:19, 11-03 16:47 and 11-05 05:34. All recorded
   bugcheck 0, so no recorded crash code: a power cut or a hard hang. I cannot tell which. There is no UPS.
2. **The Dell's clock resets at every boot.** On 11-03 and 11-05 Windows booted believing it was 10-31 15:51 UTC, then
   jumped forward when it reached a time server. This looks like a dead CMOS battery, though I cannot confirm that from
   software. If there is no internet at boot, the clock stays days behind. That risks wrong "now" in jobs, and TLS and
   Tailscale trouble.
3. **All backups are in one box.** B: and C: are two disks in the same Dell. A theft, fire or surge loses everything:
   DB, learning copy, key. Nothing is offsite. The phone is the only other copy of its own learning.
4. **The signing key's passwords have no backup.** Lose B: and the key in `C:\SkyeBackup` cannot be used.
5. **OTA is effectively manual.** See section 3. The Dell serves 595 and the phone has 605. The phone's health check
   says so itself. Nothing updates `docker/updates` unless someone copies it there. The CI route is unused: no signing
   secrets, last run 10-29, and the sync task is not installed.
6. **`main` is a week behind.** It stops at 10-29. The live code is on `films-2026-11-05`, and everything since 10-29
   sits on branches. Anyone reading `main` sees an old product.
7. **CI is red on every recent branch, and has been ignored.** Server: `ruff check` reports 180 errors. Android:
   `AnnouncedTest` "an extra class announced for a unit with no row that day becomes a block" fails in CI at
   `AnnouncedTest.kt:59`, while local runs reported 0 failures on 11-05. I did not diagnose it. `main` was last green 10-29.
8. **The Dell checkout is a trap.** See section 5.
9. **Message understanding is still weak.** The held-out gate for her self-learning is not built, so examples from his
   verdicts are not checked against a golden set. Junk chat phrases can still become events. Two reports on 11-05
   record events from a chat taking up his evening.
10. **Film judging is slow.** 35 titles judged in two days, and the phone counts 27 of 3,548. At 8 a night the list
    would take over a year. It is enough to fill the slate (29 usable), not to read the catalogue.
11. **Long P4 evals make `/jarvis/talk` time out at 60 s**, and one task read timed out on a cold card just after today's
    restart. The phone falls back.
12. **No failure was forced tonight.** "Self-heals" means the code and the running state look right, and not that I
    pulled the plug. The first real test is the next power cut.
13. **Other software on the Dell:** uTorrent Web and Free Download Manager start at sign-in. Both can eat the bandwidth
    the phone needs.
14. **Docs drift.** Many older docs still say Jarvis, or describe v4 features. `docs/DELL_OFF.md` says the Dell is
    switched on by hand. `/console` has dead panels (`/chat`, `/planner/today`, `/documents`, `/jobs` were 404 on 11-03).
15. **Leftover on the phone:** the test package `com.jarvis.app.debug.test`. Harmless.

---

## 7. What separates this from a product you could sell

Honest order, biggest first. This is my reading of the code; I did not check the current wording of any store policy
or law tonight, so confirm those before relying on them.

1. **Single user by construction.** API rows are scoped by the token's subject, but all Dell background jobs run for
   `settings.jarvis_user_id` (default `brian`; 13 uses in `scheduling/scheduler.py`). A second phone gets on-demand
   answers and no learning. `CLAUDE.md` says "single user" as a rule.
2. **Personal facts in the code.** Cron in `Africa/Nairobi`, class-group names and rules for one Kenyan university
   course, Brian's film tastes (`LOVED`), M-Pesa parsing, English and Swahili habits. Those need to become data.
3. **Needs one specific computer.** A Dell with a Tesla P4, Windows, a pinned driver (551.78), portable Ollama 0.33.3
   and a guardian. A customer has none of it. You need a hosted model service and a real per-user cost, or a phone-only
   product, and the cost per user is not known.
4. **Onboarding is manual.** Install Tailscale, join a tailnet, paste a hand-minted JWT, sideload an APK, then grant about
   10 special permissions by hand. There is no account system, sign-up, reset or revocation.
5. **Google Play would be a hard fight.** Likely problems:
   - Reading all notifications (other people's private messages) needs a justified core use.
   - `ACCESS_BACKGROUND_LOCATION`, `USE_EXACT_ALARM`, `USE_FULL_SCREEN_INTENT`, health permissions: each needs a
     declaration or a narrow category.
   - `REQUEST_INSTALL_PACKAGES` and `UPDATE_PACKAGES_WITHOUT_USER_ACTION` with its own OTA: Play apps must update through Play.
   - `REQUEST_DELETE_PACKAGES`, `WRITE_SETTINGS`, `EXPAND_STATUS_BAR`, and being a launcher.
   - Sideloading avoids this, but costs reach and trust.
6. **Privacy and law.** The app reads third parties' messages who never agreed to it, plus location, health, money and
   calendar data. For sale this needs consent, a privacy policy, retention, deletion and export, encryption at rest,
   and a look at the Kenya Data Protection Act and GDPR. Today the DB password is `jarvis`, loopback only.
7. **Signing and release.** One key, on one machine, with passwords in a plain file. Release is by hand with no staged
   rollout and no real rollback.
8. **Reliability engineering.** Red CI, no crash reporting or monitoring beyond the machine itself, no restore test, and
   no offsite backup.
9. **Device coverage.** Tested on one phone (TECNO, HiOS). Other Android makers kill background apps differently, and
   that is the hard part of this product.
10. **Proof it helps.** One user, a few weeks. Learned behaviour is thin (section 2), and no outcome has been measured.
11. **Name.** The package and much of the code say Jarvis, which likely has trademark trouble. Check this.

---

## 8. Waiting on Brian

### Needs Brian physically

1. **Auto sign-in on the Dell** (`netplwiz`, section 4). The biggest single fix.
2. **BIOS: AC Recovery → Power On.** Press F2 at the Dell logo, usually under Power Management. Otherwise the Dell may
   stay off after a cut.
3. **Copy the signing passwords to the backup.** I tried and the permission guard refused it, correctly leaving a
   credential decision to Brian:
   ```powershell
   copy B:\Skye\jarvis\.signing\android-signing.properties C:\SkyeBackup\
   ```
4. **Copy `C:\SkyeBackup` off the Dell** to a USB stick or encrypted cloud, and keep the signing password in a password
   manager. Repeat monthly at least.
5. **Phone: Tailscale always on.** Android Settings → VPN → Tailscale → Always-on, and set Tailscale's battery use to
   Unrestricted.
6. **Phone battery.** It read **1%** while on the Dell's USB (status charging). Let it charge, and don't rely on this USB
   port to keep it up. If it dies, it needs a person to start it again.
7. **CMOS battery** (a coin cell, usually CR2032), to stop the clock resetting. And a **small UPS** if the budget allows.
8. **Docker Desktop:** Settings → General → "Start Docker Desktop when you sign in" on, so it agrees with the Run key.
9. Optional: turn off uTorrent and Free Download Manager at startup.

### Needs a decision

10. **Merge plan.** Unmerged at audit time, each on its own branch:
    - `home-body-onescreen` (a572dd3), Android only.
    - `calendar-sync` (f10256b), Android only.
    - `timetable-ocr` (50ad838), Android and server, based on an older commit.
    - This `handoff-2026-11-05`.
11. **Move `main` forward** once the combined build has proved itself, so GitHub shows the real product. Open PRs #33,
    #31, #30 and #23 are all contained in or overtaken by newer branches (#33's branch is in `films-2026-11-05`; check the
    others) and #32, #29, #27, #26, #25 are dependabot bumps.
12. **OTA after tonight's install:** copy the new APK and `version.json` into `B:\Skye\jarvis\docker\updates`, so the
    Dell stops being behind the phone.
13. **Signing in CI, yes or no.** Putting the key in GitHub secrets lets a maintainer ship a signed build with the Dell
    off, but it puts the key on GitHub. Without it, every release needs the Dell.
14. **A real restore drill.** Restore a dump into a throwaway container once. Do not touch the live DB. This is the
    only way to know the backups work.
15. **Gemini key or local OCR** for the OCR role, or accept it stays off.

### Worth watching on the first days alone

- `/learning/p4` days `waiting` stays near 0, `last_read_day` moves on each morning.
- First `POST /learning/task-read 200` in the server logs.
- `film_feedback` gaining rows, and Sunday 11-08's week read.
- New `jarvis-*.dump` daily in `C:\SkyeBackup`.
