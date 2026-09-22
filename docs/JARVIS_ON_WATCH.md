# Jarvis on the Oraimo Watch 5 Max (2026-09-22)

Brian asked: can we replace the watch's OS with Jarvis? This is the honest
engineering answer and the plan that gets us as close as physics allows
before (and after) the P4.

## BREAKTHROUGH (2026-09-22 pm): the BLE protocol is cracked

Brian paired the watch to the Dell over Bluetooth. From the desktop, via
Python `bleak`, Jarvis connected to it (`E3:02:87:C9:76:1B`) and read the whole
GATT profile. The watch is a **MoYoung V2** device (manufacturer string
`MOYOUNG-V2`, service `0xFEEA`) — the exact family **Gadgetbridge has already
reverse-engineered**. So L1–L3 are no longer "reverse-engineer the protocol";
the protocol is *known*. Verified live from the Dell:

- **Read now, standard BLE:** battery `0x2A19` = **36 %**; Heart Rate service
  `0x180D`; device info (fw `JLQFNLMD1.2`, hw `804-8EV4-1.0.8`, sn `121215AB`).
- **Two-way control, proven:** wrote MoYoung packets to `0xFEE2` and the watch
  replied on `0xFEE3`. `Trigger heart rate (0x6D)` → reply `fe ea 20 06 6d ff`
  (`0xFF` = not worn; a real BPM when on the wrist). `Find my watch (0x61)` sent.

**MoYoung V2 protocol (from Gadgetbridge, confirmed against this watch):**
- Service `0xFEEA`. Write commands to **`0xFEE2`** (DATA_OUT); replies notify on
  **`0xFEE3`** (DATA_IN); steps characteristic **`0xFEE1`**.
- Packet: `FE EA (0x20|size_hi) size_lo CMD payload…`, `size` = whole length,
  min 5 (no payload). No checksum on V2. Find-watch is literally `FE EA 20 05 61`.
- Commands: find-my-watch `0x61`, find-my-phone `0x62`, trigger HR `0x6D`,
  timed HR `0x2F`, blood-oxygen `0x6B`, set time `0x31`, sync past sleep+steps
  `0x33`, last dynamic HR `0x34`, movement HR `0x37`, send notification `0x41`.
- Watch-face upload is **not** in Gadgetbridge (L3 dial stays research).

**What this changes:** the Dell can talk to the watch, but for daily use the
*phone* must be the BLE client (it is always in range; the Dell is not). So the
next build is an Android `BleWatchProvider` (BluetoothGatt) that ports these
exact bytes: read HR/steps/sleep, and push notifications / alarms / find-device
to the wrist (L2). Health Connect stays as the complement for when the phone is
not connected. The probe scripts and byte log live in the session scratchpad;
the protocol facts are here and in memory so they are not lost.

---

## What the watch actually is

The Oraimo Watch 5 Max (firmware V1.0.8, BLE address E3:02:87:C9:76:1B —
a random-static BLE address, so no vendor OUI to read) is **not Wear OS**.
It runs a small closed real-time firmware on a budget BLE SoC (the class
used by oraimo/boAt/Noise/Zeblaze — typically Realtek RTL8763, JieLi
AC7xxx, or Telink), driven by a rebadged companion app. Its app screens —
Dial center, Sync notifications, Bluetooth call, Quick reply, Sports
health, Alarm, Weather, Music control, Remote camera, Find device — are the
tell: this is a **DaFit / FitCloudPro / JYou / "Wearfit"-family** device.

Two consequences:

1. **You cannot flash Jarvis as its firmware.** No public SDK, no source,
   no sideload model, and the vendor OTA is signed. Trying means the chip's
   proprietary toolchain and a real chance of a brick. Not a path.
2. **Everything the watch does, it does over a Bluetooth (GATT) protocol**
   the companion app speaks. Own that protocol and Jarvis *is* the brain —
   the firmware stays, but Jarvis decides what the watch shows, reads its
   sensors, and turns its buttons into Jarvis actions.

## The real target: Jarvis as the watch's brain, over BLE

Levels, cheapest first. The seam is `watch/WatchProvider` (already built);
`OraimoWatch` becomes a real BLE provider and **nothing else in the app
moves**.

- **L0 — today, passive.** Android already mirrors Jarvis's notifications
  and full-screen nudges to the watch. So "leave for class", "charge your
  phone", the alarm — they already buzz your wrist. Zero work; already true.
- **L1 — sensor node (biggest payoff). ✅ BUILT (2026-09-22), via Health
  Connect.** oraimo health writes the watch's **heart rate, steps and sleep**
  into Health Connect, so Jarvis reads them there — no BLE reverse-engineering.
  `sensors/HealthConnect.kt` reads the last two weeks of sleep, today's steps
  and the latest HR; `SensorWorker` stores a `HealthSnapshot` each tick;
  `OraimoWatch` surfaces it as `WatchState`; and `RhythmAnalytics` now prefers
  the watch's real sleep over the screen-log proxy (≥5 nights), naming the
  watch as the source in the proposal. Settings → WATCH has the one-tap grant.
  Grant + real-data readout are verified on Brian's phone, not the emulator
  (whose Health Connect is a stub). BLE stays the fallback if a watch ever
  syncs HR/steps but *not* sleep to Health Connect.
- **L2 — control surface.** Push Jarvis's own payloads to the watch —
  a nudge as a notification, an alarm set from the plan, vibrate on
  "leave now" — and read the watch's buttons/quick-replies back as Jarvis
  answers (I'm going / done / snooze). The `WatchAction` list already names
  these.
- **L3 — a Jarvis watch face.** Upload a custom dial via the Dial-center
  protocol showing next-up / leave-by / budget / rings. Feasible on many of
  these SDKs (the face is a binary the app pushes); depends on cracking the
  dial format.
- **L4 — replace the firmware.** Not feasible. Off the table.

**So "Jarvis is my watch OS" = L1–L3: Jarvis owns the wrist through the
companion channel.** That is the achievable version of the dream.

## How we get the protocol (the one thing that unblocks all of it)

We reverse-engineer the BLE protocol the oraimo app uses. Two routes,
do both:

1. **Gadgetbridge** (`codeberg.org/Freeyourgadget/Gadgetbridge`) — an
   open-source Android app that has already reverse-engineered *dozens* of
   these cheap watches, including many DaFit/FitCloud/JYou devices. If the
   Watch 5 Max is supported or close to a supported model, its Java protocol
   code is our map — we port the GATT service UUIDs, the packet framing, and
   the HR/steps/sleep parsers straight into `OraimoWatch`. This is the
   single most valuable repo for this task.
2. **Capture the live protocol (Brian, ~10 min).** On the phone:
   - Settings → Developer options → **Enable Bluetooth HCI snoop log**.
   - Open the oraimo app and do each thing once: sync, set an alarm, trigger
     Find device, take a Remote-camera shot, read heart rate.
   - Then pull the log (`btsnoop_hci.log`, or bug-report → `FS/data/misc/
     bluetooth/logs/`) and hand it to me.
   The log is the exact bytes the app sent for each action. I decode them
   into the commands Jarvis sends. (This is how Gadgetbridge itself was
   built.)

## Also worth checking first (might skip the BLE work for sensors)

If the oraimo app writes to **Health Connect** (`androidx.health.connect`),
Jarvis can read HR / steps / sleep **today**, no reverse-engineering — L1's
payoff for free. Quick test: install Health Connect, open the oraimo app's
Sports-health sync, and see if step/sleep/HR data appears in Health Connect.
If yes, we wire the reader and real sleep lands in `RhythmAnalytics`
immediately.

## What's ready on our side

`WatchProvider` already exposes state (battery, HR, steps, sleep,
lastSeen), a per-action `supports()`, `show(intervention)`, and `vibrate()`.
`WatchState` already carries `heartRate` and `stepsToday`. The context, the
rhythm engine and the interventions are built to consume watch data the
moment a real provider returns it — so L1/L2 are wiring, not redesign.

## Do-next order

1. ~~**Check Health Connect**~~ ✅ — oraimo health writes sleep/steps/HR there;
   the reader is built and real sleep feeds `RhythmAnalytics`.
2. **On Brian's phone:** grant Health Connect in Settings → WATCH, open oraimo
   and sync, confirm the readout shows real sleep/steps/HR and the rhythm cards
   cite the watch. (The btsnoop log stays Tecno-encrypted, so BLE waits.)
3. Wire watch **HR/steps into gym confirmation** (a session is real if HR rose
   and steps moved in the window) — the data is now in `WatchState`/context.
4. Only if a future watch withholds *sleep* from Health Connect: `BleWatchProvider`
   (Android `BluetoothGatt` / Nordic `Android-BLE-Library`) + **Gadgetbridge** as
   the protocol map, read HR/steps/sleep by MAC.
5. L2 push + buttons; L3 the Jarvis dial.

None of this needs the P4. The P4 adds the voice and the judgement on top of
a watch that Jarvis already owns.
