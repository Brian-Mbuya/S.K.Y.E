#!/usr/bin/env bash
# The "Jarvis" wake word's model (Vosk small English, Apache-2.0) into the app's assets.
# Run once per checkout before a release build; without it the app builds and the wake word stays off.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
dest="$here/android/app/src/main/assets/model-en-us"
[ -f "$dest/uuid" ] && { echo "wake model present"; exit 0; }
tmp="$(mktemp -d)"
curl -fsSL -o "$tmp/m.zip" https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip
(cd "$tmp" && unzip -q m.zip)
mkdir -p "$dest"
cp -r "$tmp"/vosk-model-small-en-us-0.15/{am,conf,graph,ivector} "$dest/"
echo "vosk-model-small-en-us-0.15" > "$dest/uuid"
rm -rf "$tmp"
echo "wake model in $dest"
