# Runbook

Operating notes for the single-user Docker deployment on the desktop host
(`desktop-qprbui9.tail126952.ts.net`).

---

## Two different protections

They solve different problems and neither replaces the other.

| | Protects against | Granularity | Who uses it |
|---|---|---|---|
| **Undo / soft delete** | Ordinary mistakes — deleting the wrong unit, mistyping a time | One change | The user, from the app |
| **Backups** | Disaster — disk failure, corrupted volume, a bad migration | Whole database | You, from a shell |

An ordinary mistake should never require a restore. Restoring rolls the whole
database back to last night, which loses everything since; undo reverses exactly
one change and leaves the rest alone.

---

## Undo and change history

Every academic mutation writes a `change_log` row containing a plain-language
summary and enough information to reverse it. Deletes are **soft**: the row gets
a `deleted_at` timestamp and disappears from every read, but it is still there.

- `GET /academics/changes?limit=20` — recent changes, newest first
- `POST /academics/undo` — reverse the most recent, or `{"change_id": "..."}`
- In chat, Jarvis offers `[Undo]` after a change it made

Undoing a unit deletion restores its timetable slots and deadlines too, in one
step, because the change log recorded which ones went with it.

Soft-deleted rows are retained indefinitely. There is no purge job: this is one
student's semester, and the storage is negligible against the cost of losing
something. If a purge is ever added it must exclude anything referenced by a
change log entry that has not been undone.

---

## Backups

Nightly `pg_dump -Fc` from the `backup` service in
`docker/docker-compose.yml`, writing to `docker/backups/` on the host.

**Schedule.** Every 24 h from container start (not a fixed wall-clock time). A
failed run retries in 1 h rather than waiting a full day.

**Retention.** 7 daily, and a Sunday snapshot kept for 4 weeks in
`docker/backups/weekly/`. Older dumps are pruned automatically.

**Every dump is verified before it counts.** It is written to a `.partial`
file, checked for non-zero size, listed with `pg_restore --list` to prove it is
readable, and only then moved into place. This matters: before 2026-09-08 the
script wrote straight to the final path, so a `pg_dump` that failed left a
0-byte file that retention happily treated as a backup. Three of the seven
dumps on this host were empty and would not have restored anything.

Check the state of backups:

```bash
ls -la docker/backups/daily docker/backups/weekly
```

```bash
docker compose -f docker/docker-compose.yml --env-file server/.env logs backup --tail 20
```

A healthy run logs `wrote /backups/daily/jarvis-<stamp>.dump (<n> bytes)`.
Any `backup FAILED:` line means no dump was kept for that run.

### Restore drill

`restore.sh` defaults to a **scratch database**, so a drill can never clobber
live data. Run one after any change to the schema or the backup pipeline.

```bash
MSYS_NO_PATHCONV=1 docker compose -f docker/docker-compose.yml --env-file server/.env run --rm --entrypoint sh backup /usr/local/bin/restore.sh /backups/daily/<file>.dump
```

(`MSYS_NO_PATHCONV=1` is only needed in Git Bash on Windows, which would
otherwise rewrite `/usr/local/bin/...` into a Windows path.)

Then confirm the restored copy actually holds the data:

```bash
docker compose -f docker/docker-compose.yml --env-file server/.env exec -T db psql -U jarvis -d jarvis_restore_test -c "select (select count(*) from courses) units, (select count(*) from timetable_events) slots, (select count(*) from assessments) deadlines;"
```

Drop the scratch copy when finished — it is a full second copy of personal data:

```bash
docker compose -f docker/docker-compose.yml --env-file server/.env exec -T db dropdb -U jarvis --if-exists jarvis_restore_test
```

**Last verified drill:** 2026-09-08 — restored `jarvis-20260908-054538.dump`
(397 KB) into `jarvis_restore_test`; 7 units, 1 timetable slot, 1 semester,
1 profile, 6 documents present; schema at `0013_semester_setup`. Scratch
database dropped afterwards.

### Restoring for real

Only for disaster recovery, and it loses everything since the dump.

1. Stop the API so nothing writes during the restore:
   `docker compose -f docker/docker-compose.yml stop server`
2. Restore into a scratch database first and check it (above).
3. Rename or drop the live database, then restore into `jarvis` by passing it
   as the second argument to `restore.sh`.
4. Start the server; it applies any pending migrations on boot.
5. Open the app and force a sync so the phone's cached window matches.

---

## Uploaded originals

Originals live in the `jarvis_objects` Docker volume, served by the `storage`
(MinIO) service. **They are not in the nightly `pg_dump`** — that covers the
database only, so a restore brings back the rows describing a document while
its original file stays wherever the volume is.

Back the volume up alongside the database:

```bash
docker run --rm -v docker_jarvis_objects:/data -v "$PWD/docker/backups:/backup" alpine tar czf /backup/objects-$(date +%Y%m%d).tar.gz -C /data .
```

Restoring it:

```bash
docker run --rm -v docker_jarvis_objects:/data -v "$PWD/docker/backups:/backup" alpine sh -c "rm -rf /data/* && tar xzf /backup/objects-<date>.tar.gz -C /data"
```

If an original is lost but its rows survive, the text is still there and still
answers questions — only the ability to check a transcription against the page
is gone. `/documents/{id}/source` reports that honestly rather than pretending.

## Off-host copies

`docker/backups/` is gitignored and lives on the same disk as the database, so
it survives a bad migration but **not** a disk failure. Copy the weekly
snapshots somewhere else periodically.

The Android release keystore (`.signing/release-key.jks`) is not in this set and
exists only on this machine. Losing it means the phone can never take another
update of the same app.

## After every deploy: refresh Jarvis's memory of itself

```bash
cd server
uv run python -m scripts.ingest_system_changes          # last 200 commits + capability sync
uv run python -m scripts.ingest_system_changes --all    # first run, or after a long gap
```

Idempotent on the commit SHA, so running it twice is free and running it after
every deploy is the intended usage. It also re-syncs `capabilities` from the live
tool registry, which is how "can you read my notifications?" gets a true answer
instead of a prompt-shaped one.

Skipping it is visible rather than silent: `GET /self/state` reports
`history_ingested: false`, and the system prompt requires Jarvis to say no
history has been loaded rather than claiming nothing changed.

Record the release itself so there is a way back — the Dell is the only host:

```bash
curl -sX POST http://localhost:8000/self/deployments \
  -H "Authorization: Bearer $JARVIS_TOKEN" -H 'Content-Type: application/json' \
  -d '{"git_sha":"'"$(git rev-parse HEAD)"'","app_version":"0.1.0","health":"ok",
       "rollback_target":"'"$(git rev-parse HEAD~1)"'"}'
```

A deploy with no recorded `rollback_target` is a deploy that can end the
assistant.
