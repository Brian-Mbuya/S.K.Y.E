#!/usr/bin/env bash
# Fails when one of Skye's methods is too big for ART to compile (CLAUDE.md, "Hot methods stay compilable").
#
# ART will not compile a method past 10,000 dex code units: it runs in the interpreter every time. On 2026-12-02 the
# test phone's log said so for SensorWorker.sensePlace (17,794) — the place step of every tick — and DayTick.tick and
# MessageIntake.handleLine were over the line too. This reads the built APK and lists every com.jarvis.app method over
# LIMIT (default 9,000, a margin under ART's 10,000).
#
#   scripts/method_sizes.sh android/app/build/outputs/apk/release/app-release.apk [LIMIT]
#
# Dump.write is let through: it runs once, over USB, when someone asks for the dump.
set -euo pipefail
apk="${1:?usage: method_sizes.sh <apk> [limit]}"
limit="${2:-9000}"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
dexdump="$(ls -d "$sdk"/build-tools/*/ 2>/dev/null | sort -V | tail -1)dexdump"
[ -x "$dexdump" ] || [ -x "$dexdump.exe" ] || { echo "dexdump not found under $sdk/build-tools" >&2; exit 2; }
[ -x "$dexdump" ] || dexdump="$dexdump.exe"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
unzip -q -o "$apk" 'classes*.dex' -d "$work"
big="$(for dex in "$work"/classes*.dex; do
  "$dexdump" -d "$dex" 2>/dev/null | grep -E "Class descriptor|^      name|insns size"
done | awk -v limit="$limit" '
  /Class descriptor/ { cls = $4 }
  /^      name/ { name = $3 }
  /insns size/ { if ($4 + 0 > limit && cls ~ /com\/jarvis\/app/) print $4, cls, name }
' | grep -v "brain/Dump;' 'write'" || true)"
if [ -n "$big" ]; then
  echo "Methods over $limit code units (ART will not compile past 10,000):"
  echo "$big" | sort -rn
  exit 1
fi
echo "No com.jarvis.app method over $limit code units."
