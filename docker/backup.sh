#!/bin/sh
# Nightly pg_dump of the Jarvis database (custom format), with retention.
# Runs inside the `backup` service; connects to the `db` service.
#
# Every dump is written to a temporary file, verified, and only then moved into
# place. The previous version wrote straight to the final path, so a failed
# pg_dump (database restarting, disk full) left a 0-byte file that counted as a
# backup — and retention then rotated the last good dump out in favour of it.
# Three of seven backups on this host were empty before this was fixed.
set -eu

export PGPASSWORD="${PGPASSWORD:-jarvis}"
STAMP=$(date +%Y%m%d-%H%M%S)
DOW=$(date +%w)   # 0 = Sunday

mkdir -p /backups/daily /backups/weekly
FINAL="/backups/daily/jarvis-$STAMP.dump"
TMP="/backups/daily/.jarvis-$STAMP.partial"

# Clean up the partial file on any failure, so a broken run leaves nothing that
# could be mistaken for a backup.
trap 'rm -f "$TMP"' EXIT

if ! pg_dump -Fc -h db -U jarvis jarvis >"$TMP"; then
  echo "backup FAILED: pg_dump returned non-zero" >&2
  exit 1
fi

if [ ! -s "$TMP" ]; then
  echo "backup FAILED: dump is empty" >&2
  exit 1
fi

# A dump that cannot be listed cannot be restored. This catches truncation and
# corruption, which a size check alone would not.
if ! pg_restore --list "$TMP" >/dev/null 2>&1; then
  echo "backup FAILED: dump is not readable by pg_restore" >&2
  exit 1
fi

mv "$TMP" "$FINAL"
trap - EXIT
echo "wrote $FINAL ($(wc -c <"$FINAL") bytes)"

# Keep a Sunday snapshot in the weekly set.
if [ "$DOW" = "0" ]; then
  cp "$FINAL" "/backups/weekly/jarvis-$STAMP.dump"
  echo "kept weekly snapshot"
fi

# Retention: 7 daily, 4 weekly. Only verified dumps are ever in these
# directories, so this can no longer discard a good backup for a broken one.
ls -1t /backups/daily/*.dump 2>/dev/null | tail -n +8 | while read -r f; do
  rm -f "$f"
  echo "pruned $f"
done
ls -1t /backups/weekly/*.dump 2>/dev/null | tail -n +5 | while read -r f; do
  rm -f "$f"
  echo "pruned $f"
done
