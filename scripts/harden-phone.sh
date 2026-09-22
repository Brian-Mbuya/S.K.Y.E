#!/usr/bin/env bash
# Make Jarvis as close to OS-level as an unrooted phone allows (2026-09-22).
#
# A Tecno (HiOS) aggressively kills background apps, so even perfect logic
# never runs — which is a big part of why "gym in 8 min" fired nothing on the
# real phone. Over USB debugging, adb can grant Jarvis every powerful
# permission and take it out of the battery manager's reach, without root and
# without a custom ROM. Run it with the phone plugged in and USB debugging on:
#
#   bash scripts/harden-phone.sh                      # release app, the one device attached
#   PKG=com.jarvis.app.debug bash scripts/harden-phone.sh
#   SERIAL=097835432F105557 bash scripts/harden-phone.sh
#
# Everything here is reversible from Settings; nothing needs root. Health
# Connect's own read permissions are NOT granted here — Android reserves those
# for its own dialog, so grant them once in Jarvis → Settings → WATCH.
set -uo pipefail

SDK="${ANDROID_HOME:-C:/JarvisAI/android/sdk}"
ADB="$SDK/platform-tools/adb.exe"
PKG="${PKG:-com.jarvis.app}"
SERIAL="${SERIAL:-}"
LISTENER="$PKG/com.jarvis.app.sensors.JarvisNotificationListener"

a() { if [[ -n "$SERIAL" ]]; then "$ADB" -s "$SERIAL" "$@"; else "$ADB" "$@"; fi; }

# --- one device, and the app is on it -----------------------------------------
count="$("$ADB" devices | grep -cw device || true)"
if [[ -z "$SERIAL" && "$count" -gt 1 ]]; then
    echo "More than one device attached — set SERIAL=... (see 'adb devices')." >&2
    "$ADB" devices >&2
    exit 1
fi
if ! a shell pm path "$PKG" >/dev/null 2>&1; then
    echo "Jarvis ($PKG) is not installed on the device. Install it first, then re-run." >&2
    exit 1
fi
echo "==> Hardening $PKG"

ok()  { echo "  ok   $*"; }
skip(){ echo "  --   $* (not available on this phone)"; }

grant() { if a shell pm grant "$PKG" "android.permission.$1" >/dev/null 2>&1; then ok "$1"; else skip "$1"; fi; }
op()    { if a shell cmd appops set "$PKG" "$1" "$2" >/dev/null 2>&1 || a shell appops set "$PKG" "$1" "$2" >/dev/null 2>&1; then ok "appop $1=$2"; else skip "appop $1"; fi; }

# --- runtime permissions the sensors need -------------------------------------
for p in POST_NOTIFICATIONS ACTIVITY_RECOGNITION ACCESS_FINE_LOCATION \
         ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION READ_SMS RECEIVE_SMS \
         BLUETOOTH_CONNECT BLUETOOTH_SCAN; do
    grant "$p"
done

# --- special access: usage, exact alarms, over-lock, background ---------------
op GET_USAGE_STATS allow          # app usage → the "what is he doing" signal
op SCHEDULE_EXACT_ALARM allow     # alarms and "leave now" land on the minute
op SYSTEM_ALERT_WINDOW allow      # full-screen alarm can take the lock screen
op RUN_IN_BACKGROUND allow        # keep the 15-min worker alive
op RUN_ANY_IN_BACKGROUND allow    # the HiOS one that actually stops the killing

# --- notification access: read M-Pesa / WhatsApp-class notifications ----------
if a shell cmd notification allow_listener "$LISTENER" >/dev/null 2>&1; then
    ok "notification listener"
else
    skip "notification listener"
fi

# --- out of the battery manager's reach ---------------------------------------
if a shell dumpsys deviceidle whitelist "+$PKG" >/dev/null 2>&1; then
    ok "battery-optimization exemption (Doze whitelist)"
else
    skip "battery whitelist"
fi

echo "==> Done. Verify:"
echo "    Doze whitelist:  $(a shell dumpsys deviceidle whitelist 2>/dev/null | grep -c "$PKG") entry"
echo "    Notes: Health Connect (sleep/HR/steps) is still granted in-app, Settings → WATCH."
echo "    Tecno extra (manual, once): Settings → Apps → Jarvis → set battery to 'No restrictions'/'Allow autostart'."
