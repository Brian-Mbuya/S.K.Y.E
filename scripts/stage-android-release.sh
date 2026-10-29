#!/usr/bin/env bash
# Build, sign and stage the Android app on the Dell, with no GitHub in the loop.
#
#   bash scripts/stage-android-release.sh            # from the repo root
#
# Why this exists: the wireless-update design has CI build an unsigned APK and
# the Dell's sync task pull, sign and stage it. That needs the `gh` CLI and a
# signing key that lived on a machine which no longer exists. This does the
# same job from the working tree: Gradle builds the release, zipalign and
# apksigner sign it with the local-only key in `.signing/` (created on first
# run, gitignored, never printed), and the signed APK plus its manifest land in
# `docker/updates/`, which the server container serves to the phone at
# /app/update/check and /app/update/latest.apk.
#
# The first install after a new key is by hand — Android refuses an update
# whose signer changed — from https://<dell>/app/update/latest.apk. Every
# build after that arrives over the air.
#
# Version: minutes since 2024-01-01 UTC — the same scheme as CI's wireless
# release (.github/workflows/android-ota.yml), so whichever machine builds, the
# newer build has the higher code. (It was 100000 + the commit count here and
# 100000 + the run number in CI: the Dell's 100245 outranked every CI build,
# and Android never installs a lower code over a higher one.)
set -euo pipefail
cd "$(dirname "$0")/.."

: "${JAVA_HOME:=B:/JarvisAI/android/jdk}"
: "${ANDROID_HOME:=B:/JarvisAI/android/sdk}"
export JAVA_HOME ANDROID_HOME
BUILD_TOOLS="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)"
SIGNING=".signing"
KEYSTORE="$SIGNING/release-key.jks"
CREDENTIALS="$SIGNING/android-signing.properties"
DEST="docker/updates"

# --- the key: created once, kept out of git, never echoed ---------------------
if [[ ! -f "$KEYSTORE" ]]; then
    echo "==> No signing key yet; creating one in $SIGNING/ (this stays on the Dell)"
    mkdir -p "$SIGNING"
    # One password for both: a PKCS12 store (the JDK 17 default) seals the
    # key with the store password and silently ignores a different key one.
    store_pass="$(openssl rand -hex 24)"
    key_pass="$store_pass"
    "$JAVA_HOME/bin/keytool" -genkeypair -v \
        -keystore "$KEYSTORE" -alias jarvis -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass "$store_pass" -keypass "$key_pass" \
        -dname "CN=Jarvis, OU=Dell, O=Brian Mbuya, C=KE" >/dev/null 2>&1
    printf 'keyAlias=jarvis\nstorePassword=%s\nkeyPassword=%s\n' "$store_pass" "$key_pass" > "$CREDENTIALS"
    chmod 600 "$CREDENTIALS" "$KEYSTORE" 2>/dev/null || true
    echo "    key created. Back up $SIGNING/ somewhere that is not this disk: losing it means a reinstall."
fi
key_alias="$(grep '^keyAlias=' "$CREDENTIALS" | cut -d= -f2-)"
export JARVIS_STORE_PASS="$(grep '^storePassword=' "$CREDENTIALS" | cut -d= -f2-)"
export JARVIS_KEY_PASS="$(grep '^keyPassword=' "$CREDENTIALS" | cut -d= -f2-)"

# --- the build --------------------------------------------------------------------
count="$(git rev-list --count HEAD)"
sha="$(git rev-parse HEAD)"
export JARVIS_VERSION_CODE=$(( ($(date -u +%s) - 1704067200) / 60 ))
export JARVIS_VERSION_NAME="0.2.local.${count}"
echo "==> Building ${JARVIS_VERSION_NAME} (${JARVIS_VERSION_CODE}) from ${sha:0:12}"
unsigned="android/app/build/outputs/apk/release/app-release-unsigned.apk"
# A failed build must stop here (2026-10-09: the old `|| true` signed the previous APK and staged it under
# the new version name, so the Dell offered "372" that was 371 and the phone would fetch it again and again).
rm -f "$unsigned"
if ! (set +eo pipefail; cd android; ./gradlew --no-daemon -q :app:assembleRelease 2>&1 | grep -v -E '^\s*$|^Warning: SDK processing'; exit "${PIPESTATUS[0]}"); then
    echo "!!  the release build failed; nothing staged" >&2
    exit 1
fi
[[ -f "$unsigned" ]] || { echo "!!  no APK at $unsigned" >&2; exit 1; }

# --- sign ------------------------------------------------------------------------------
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
# apksigner is a .bat: it gets Windows paths, not MSYS ones.
w() { cygpath -m "$1"; }
"$BUILD_TOOLS/zipalign.exe" -f 4 "$(w "$unsigned")" "$(w "$tmp/aligned.apk")"
"$BUILD_TOOLS/apksigner.bat" sign --ks "$(w "$KEYSTORE")" --ks-key-alias "$key_alias" \
    --ks-pass env:JARVIS_STORE_PASS --key-pass env:JARVIS_KEY_PASS \
    --out "$(w "$tmp/jarvis-latest.apk")" "$(w "$tmp/aligned.apk")"
"$BUILD_TOOLS/apksigner.bat" verify "$(w "$tmp/jarvis-latest.apk")"
echo "==> Signed and verified"

# --- stage ------------------------------------------------------------------------------
digest="$(sha256sum "$tmp/jarvis-latest.apk" | cut -d' ' -f1)"
size="$(stat -c %s "$tmp/jarvis-latest.apk")"
published="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
notes="$(git log -1 --format=%s)"
mkdir -p "$DEST"
python_bin="server/.venv/Scripts/python.exe"
# The rebuilt Dell (2026-10-27) has no server venv: the server container's Python writes the manifest instead.
if [[ ! -x "$python_bin" ]]; then python_bin="docker exec -i -e JARVIS_MANIFEST_NOTES -e JARVIS_MANIFEST_SHA -e JARVIS_MANIFEST_SIZE -e JARVIS_MANIFEST_AT -e JARVIS_MANIFEST_GIT -e JARVIS_VERSION_CODE -e JARVIS_VERSION_NAME docker-server-1 python"; fi
export JARVIS_MANIFEST_NOTES="$notes" JARVIS_MANIFEST_SHA="$digest" JARVIS_MANIFEST_SIZE="$size" \
    JARVIS_MANIFEST_AT="$published" JARVIS_MANIFEST_GIT="$sha"
$python_bin - > "$tmp/version.json" <<'EOF'
import json, os
print(json.dumps({
    "version_code": int(os.environ["JARVIS_VERSION_CODE"]),
    "version_name": os.environ["JARVIS_VERSION_NAME"],
    "sha256": os.environ["JARVIS_MANIFEST_SHA"],
    "size_bytes": int(os.environ["JARVIS_MANIFEST_SIZE"]),
    "notes": os.environ["JARVIS_MANIFEST_NOTES"][:1000],
    "published_at": os.environ["JARVIS_MANIFEST_AT"],
    "channel": "main",
    "git_sha": os.environ["JARVIS_MANIFEST_GIT"],
    "run_number": 0,
}, separators=(",", ":")))
EOF
cp "$tmp/jarvis-latest.apk" "$DEST/jarvis-latest.apk.new"
cp "$tmp/version.json" "$DEST/version.json.new"
mv -f "$DEST/jarvis-latest.apk.new" "$DEST/jarvis-latest.apk"
mv -f "$DEST/version.json.new" "$DEST/version.json"
# Every release kept beside the latest (2026-10-14, Brian: "send as an apk along with previous releases" — only the
# newest had survived). Outside the image: docker/updates/ is gitignored and only latest.apk is served.
mkdir -p "$DEST/releases"
cp "$tmp/jarvis-latest.apk" "$DEST/releases/skye-${JARVIS_VERSION_NAME}.apk"
echo "==> Staged ${JARVIS_VERSION_NAME} in $DEST ($((size / 1024 / 1024)) MB, sha256 ${digest:0:12}…)"
echo "    Phone: https://<dell>.<tailnet>.ts.net/app/update/latest.apk (first install), then over the air."
