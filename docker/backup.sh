#!/bin/sh
# Nightly pg_dump of the Jarvis database (custom format), with retention.
# Runs inside the `backup` service; connects to the `db` service.
set -eu

export PGPASSWORD="${PGPASSWORD:-jarvis}"
STAMP=$(date +%Y%m%d-%H%M%S)
DOW=$(date +%w)   # 0 = Sunday

mkdir -p /backups/daily /backups/weekly
OUT="/backups/daily/jarvis-$STAMP.dump"

pg_dump -Fc -h db -U jarvis jarvis >"$OUT"
echo "wrote $OUT"

# Keep a Sunday snapshot in the weekly set.
if [ "$DOW" = "0" ]; then
  cp "$OUT" "/backups/weekly/jarvis-$STAMP.dump"
fi

# Retention: 7 daily, 4 weekly.
ls -1t /backups/daily/*.dump 2>/dev/null | tail -n +8 | while read -r f; do rm -f "$f"; done
ls -1t /backups/weekly/*.dump 2>/dev/null | tail -n +5 | while read -r f; do rm -f "$f"; done
