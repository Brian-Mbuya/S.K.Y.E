# Skye: handoff (2026-11-05)

For Brian and ChatGPT. Measured 22:00 to 22:30 EAT. Detail: `docs/reports/2026-11-05-handoff-detail.md`, raw results: `docs/reports/2026-11-05-handoff-audit.md`.

**Server state:** live server = `films-2026-11-05`. This branch also merges `timetable-ocr`, but that is **not live until the rebuild below is run**. Afterwards: server = films-2026-11-05 + timetable-ocr, rollback tag `skye-live-prev:20261105-pretimetable`.

## Runs by itself (once Windows is signed in)
- Nothing Skye runs depends on Claude. The phone keeps working without the Dell (`docs/DELL_OFF.md`).
- The 3 containers restart themselves (`unless-stopped`). Docker Desktop starts at sign-in. The P4 guardian (Startup folder, 1 copy) keeps Ollama and the containers up.
- Tailscale is an Automatic service. There are no scheduled tasks: jobs run inside the server, and the backup container dumps the DB daily (last 11-05 14:58). The guardian copies dumps to `C:\SkyeBackup`.
- Seen working: phone sync, daily copy of phone learning, P4 reading days, self-exam, teacher. No failure was forced, so self-healing is unproven until the next power cut.

## Manual, or Brian's job
1. **Auto Windows sign-in is off.** After a power cut nothing starts until someone signs in. Run `netplwiz`.
2. **BIOS AC Recovery → Power On** (not checkable from Windows). The Dell had 4 unexpected stops 11-02 to 11-05; on 11-05 it was down 05:34 to 13:55.
3. **The Dell's clock resets at each boot** (likely CMOS battery).
4. **Copy `B:\Skye\jarvis\.signing\android-signing.properties` to `C:\SkyeBackup`** (a guard refused me), and copy `C:\SkyeBackup` off the Dell. Nothing is offsite.
5. **Phone:** Tailscale always-on VPN + unrestricted battery. The phone read 1% while on USB.
6. **OTA is manual:** the Dell serves 595, the phone has 605. After each install, copy the APK and `version.json` to `B:\Skye\jarvis\docker\updates`.
7. **`main` stops at 10-29** and CI is red on recent branches (ruff 180 errors, 1 Android test). Unmerged: `home-body-onescreen`, `calendar-sync`, this branch.

## Key commands (PowerShell)
**Traps:**
- `B:\Skye\jarvis` is on a stale branch: a build from there ships old code.
- Do not run `scripts/deploy-dell.sh` (it goes to `main`).
- Do not run `scripts/stage-android-release.sh` without `.signing/`: it makes a new key the phone refuses.
- Never load an 8B model: it blue-screens the Dell.
- Never uninstall the app, or let an empty Dell DB sync to the phone.

Deploy (build from a checkout of the wanted branch, start from the live project; `--no-deps` because `storage` is not used):
```powershell
cd <checkout>
docker tag docker-server:latest skye-live-prev:<date-label>
docker build -f docker/Dockerfile -t docker-server:latest .
cd B:\Skye\jarvis
docker compose --env-file server/.env -f docker/docker-compose.yml up -d --no-deps --no-build server
curl.exe http://127.0.0.1:8000/healthz
```
If a branch adds a migration, also run: `docker exec docker-server-1 uv run --no-sync alembic upgrade head`

Rollback: `docker tag skye-live-prev:20261105-pretimetable docker-server:latest`, then the `up` line. Older: `skye-live-prev:20261105-films`.

Model profile: `docker exec docker-server-1 uv run --no-sync python -m scripts.model_profile p4-instruct`

## Where things live (paths only)
Secrets `B:\Skye\jarvis\server\.env` · key and passwords `B:\Skye\jarvis\.signing\` · backups `B:\Skye\jarvis\docker\backups\`, `C:\SkyeBackup\` · models `B:\JarvisAI\` · OTA `B:\Skye\jarvis\docker\updates\`

## Not salable yet
- Single user: Dell jobs are hard-wired to "brian", and code holds personal facts.
- Needs this Dell and its P4; no hosted option or known cost per user.
- Onboarding is by hand: Tailscale, pasted token, sideload, about 10 permissions.
- Play Store policy is likely a fight: reading notifications, self-update, background location, exact alarms (not checked against current policy).
- Privacy: it reads other people's messages without their consent; no deletion or export; no encryption at rest.
- One signing key, no crash reporting, tested on one phone, no restore test.
