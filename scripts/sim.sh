#!/usr/bin/env bash
# The phone, simulated (2026-09-21): boot an emulator, install the debug
# build, connect it to the Dell, put it in a situation, and look.
#
#   bash scripts/sim.sh boot                 # start the emulator (headless) and wait for it
#   bash scripts/sim.sh install              # build + install the debug APK, grant everything
#   bash scripts/sim.sh connect              # point it at the Dell as the isolated `sim` user
#   bash scripts/sim.sh unsim                # delete everything the sim user wrote on the Dell
#   bash scripts/sim.sh place HOME           # the emulator's Wi-Fi ("AndroidWifi") is HOME
#   bash scripts/sim.sh geo -0.3223 37.6531  # a fix at these coordinates (lat lon)
#   bash scripts/sim.sh battery 19 off       # 19 %, unplugged   (… 80 on: charging)
#   bash scripts/sim.sh time 2026-09-21 12:10   # set the clock (the emulator is rooted)
#   bash scripts/sim.sh screen off|on
#   bash scripts/sim.sh tick                 # run the sensor worker now
#   bash scripts/sim.sh shot [name]          # screenshot → scratch/sim/<name>.png, printed
#   bash scripts/sim.sh tap X Y | type "…" | back | scroll
#   bash scripts/sim.sh open                 # (re)open the app
#   bash scripts/sim.sh log                  # jarvis lines from logcat
#   bash scripts/sim.sh stop                 # shut the emulator down
#
# Everything the emulator cannot fake for real (a Tecno killing background
# work, a matatu, the Oraimo) stays on the real phone. Everything else —
# the clock, the place, the battery, the screen — is a line here.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-B:/JarvisAI/android/sdk}"
JAVA="${JAVA_HOME:-B:/JarvisAI/android/jdk}"
ADB="$SDK/platform-tools/adb.exe"
EMU="$SDK/emulator/emulator.exe"
AVD="${AVD_NAME:-jarvis}"
SERIAL="${SERIAL:-emulator-5554}"
PKG="com.jarvis.app.debug"
OUT="${SIM_OUT:-$ROOT/.sim}"
mkdir -p "$OUT"

adb() { "$ADB" -s "$SERIAL" "$@"; }
sim() { adb shell am broadcast -a com.jarvis.app.debug.SIM -p "$PKG" "$@" >/dev/null; }

case "${1:-}" in
  boot)
    if adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' | grep -q 1; then echo "already up"; exit 0; fi
    ANDROID_HOME="$SDK" ANDROID_SDK_ROOT="$SDK" "$EMU" -avd "$AVD" -no-window -no-audio -no-boot-anim \
      -gpu swiftshader_indirect -no-snapshot -memory 2048 -cores 2 > "$OUT/emulator.log" 2>&1 &
    for i in $(seq 1 48); do
      sleep 5
      if adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' | grep -q 1; then echo "booted after $((i*5))s"; break; fi
    done
    adb root >/dev/null 2>&1 || true; sleep 2
    adb shell "setprop persist.sys.timezone Africa/Nairobi; settings put global auto_time 0; settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put global animator_duration_scale 0" >/dev/null
    ;;
  install)
    (cd "$ROOT/android" && JAVA_HOME="$JAVA" ANDROID_HOME="$SDK" ./gradlew --no-daemon -q assembleDebug)
    adb install -r "$ROOT/android/app/build/outputs/apk/debug/app-debug.apk" | tail -1
    for p in POST_NOTIFICATIONS ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION READ_SMS RECEIVE_SMS; do
      adb shell pm grant "$PKG" "android.permission.$p" 2>/dev/null || true
    done
    adb shell appops set "$PKG" GET_USAGE_STATS allow >/dev/null 2>&1 || true
    adb shell cmd notification allow_listener "$PKG/com.jarvis.app.sensors.JarvisNotificationListener" >/dev/null 2>&1 || true
    adb shell dumpsys deviceidle whitelist "+$PKG" >/dev/null 2>&1 || true
    adb shell appops set "$PKG" SCHEDULE_EXACT_ALARM allow >/dev/null 2>&1 || true
    echo "installed and granted"
    ;;
  connect)
    # The emulator cannot resolve the tailnet name; the host's published port
    # is one hop away at 10.0.2.2. The trailing slash matters: the bare form is
    # the legacy address SettingsStore replaces with the default.
    # The emulator is its OWN user on the Dell (2026-09-23): a token for the
    # real user let every simulated message, reminder and place land in
    # Brian's data, and his phone rang for a fake "COSC 472 online class".
    # `seed_sim_user` copies only the shape of his week (courses + slots).
    URL="${2:-http://10.0.2.2:8000/}"
    (cd "$ROOT/server" && uv run --no-sync python -m scripts.seed_sim_user >/dev/null 2>&1) || echo "warning: could not seed the sim user"
    TOKEN="${3:-$(cd "$ROOT/server" && uv run --no-sync python -m scripts.mint_token --subject sim 2>/dev/null | tail -1)}"
    sim --es op connect --es url "$URL" --es token "$TOKEN"
    sim --es op sensors --ez on true
    echo "connected to $URL as user 'sim' (isolated from the real phone), sensors on"
    ;;
  unsim)
    # Remove everything the emulator wrote to the Dell under the sim user.
    (cd "$ROOT/server" && uv run --no-sync python -m scripts.seed_sim_user --purge)
    ;;
  place)   sim --es op place --es ssid AndroidWifi --es place "$2"; echo "AndroidWifi is $2" ;;
  geo)     adb emu geo fix "$3" "$2" >/dev/null; echo "fix at $2, $3" ;;
  spot)    sim --es op spot --es place "$2" --es lat "$3" --es lon "$4"; echo "spot $2 at $3, $4" ;;
  battery)
    adb emu power capacity "$2" >/dev/null
    if [ "${3:-off}" = "on" ]; then adb emu power ac on >/dev/null; adb emu power status charging >/dev/null
    else adb emu power ac off >/dev/null; adb emu power status discharging >/dev/null; fi
    echo "battery $2 %, charging ${3:-off}"
    ;;
  time)
    # date MMDDhhmm[[CC]YY] — the emulator is rooted after `boot`.
    D="$2"; T="${3:-09:00}"
    adb shell "date $(echo "$D" | cut -c6-7)$(echo "$D" | cut -c9-10)$(echo "$T" | cut -c1-2)$(echo "$T" | cut -c4-5)$(echo "$D" | cut -c1-4)" | tr -d '\r'
    ;;
  screen)  if [ "$2" = "off" ]; then adb shell input keyevent KEYCODE_SLEEP; else adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard; fi ;;
  tick)
    # Enqueue the worker and wait for its "tick done" line, up to 30 s.
    adb logcat -c >/dev/null 2>&1 || true
    sim --es op tick
    for i in $(seq 1 30); do
      sleep 1
      if adb logcat -d -s jarvis.sensors 2>/dev/null | grep -q "tick done"; then adb logcat -d -s jarvis.sensors | grep "tick done" | tail -1 | sed 's/.*tick done: /ticked: /'; exit 0; fi
    done
    echo "tick: worker did not report within 30 s"
    ;;
  open)    adb shell am start -n "$PKG/com.jarvis.app.MainActivity" >/dev/null; sleep 3 ;;
  shot)    N="${2:-shot-$(date +%H%M%S)}"; adb exec-out screencap -p > "$OUT/$N.png"; echo "$OUT/$N.png" ;;
  tap)     adb shell input tap "$2" "$3" ;;
  type)    adb shell input text "$(printf '%s' "$2" | sed 's/ /%s/g')" ;;
  back)    adb shell input keyevent KEYCODE_BACK ;;
  scroll)  adb shell input swipe 540 1700 540 700 300 ;;
  log)     adb logcat -d -s jarvis.sim jarvis.sensors JarvisAlarm JarvisReminders jarvis.interventions jarvis.events AndroidRuntime | tail -60 ;;
  stop)    adb emu kill >/dev/null 2>&1 || true; echo "stopped" ;;
  *)       sed -n '2,25p' "$0" ;;
esac
