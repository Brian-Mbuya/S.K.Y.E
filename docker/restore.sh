#!/bin/sh
# Restore a Jarvis dump. Defaults to a SCRATCH database so a restore drill can
# never clobber live data. Run via the `backup` service:
#   docker compose -f docker/docker-compose.yml run --rm \
#     --entrypoint sh backup /usr/local/bin/restore.sh /backups/daily/<file>.dump
set -eu

DUMP="${1:?usage: restore.sh <dump-path> [target-db]}"
TARGET="${2:-jarvis_restore_test}"
export PGPASSWORD="${PGPASSWORD:-jarvis}"

echo "Recreating scratch database: $TARGET"
dropdb -h db -U jarvis --if-exists "$TARGET"
createdb -h db -U jarvis "$TARGET"

echo "Restoring $DUMP -> $TARGET"
pg_restore -h db -U jarvis --no-owner -d "$TARGET" "$DUMP"
echo "OK: restored $DUMP into $TARGET"
