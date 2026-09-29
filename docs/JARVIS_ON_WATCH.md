# Jarvis on the Oraimo Watch 5 Max (2026-09-22)

Brian asked: can we replace the watch's OS with Jarvis? This is the honest
engineering answer and the plan that gets us as close as physics allows
before (and after) the P4.

## 2026-09-29, evening — the face goes on over Bluetooth: DONE, proven on his watch

Brian, after the first try: "put this week's face on the watch opens oraimo and does nothing;
send order A, order B does nothing". The phone's A/B push had been refused (`FF FF 00 01` in
40 ms) and misreported as "Done". So the protocol was read out of oraimo health itself: its
APK (pulled from his phone) carries MoYoung's CRP SDK, and `sendWatchFaceBackground` shows
exactly what oraimo sends. His watch ignores the JieLi photo-face family (`0xB4 26 xx`, no
answer), so the SDK takes its plain path, and that path worked from the Dell first time:

| step | bytes |
| --- | --- |
| layout (FEE2 → FEE3) | `0x39` → time position, colour, md5 of the picture (32 nibbles), then `00F0 008C 0128 00A3 FF`: 240 wide, thumb 140 wide, 296 high, thumb 163 high, compression ORIGINAL |
| start (FEE2) | `FE EA 20 09 6E` + size u32 BE — **background then thumbnail**, RGB565 big-endian, row by row: 187 720 bytes |
| packet length (FEE3) | `0xBA 01 lo hi` — 10 240 bytes on his watch (the SDK only listens; 256 if unsaid) |
| the watch asks (FEE3) | `0x6E` + packet u16 BE → the phone sends `file[n·len, n·len+len)` on FEE6 in link-sized writes |
| the watch is done (FEE3) | `0x6E FF FF` + CRC-16 BE (CCITT byte-wise, seed `0xFEEA`) |
| acknowledge (FEE2) | `0x6E 00 00 00 00` for a match, `FF FF FF FF` for not |
| which face (FEE2 → FEE3) | `0x29` → face showing (6 is the custom one); `0x19 n` picks a face |

The result: 19 packets, the watch's CRC `5539` equal to ours, 34 s at MTU 23, and the watch on
face 6 afterwards. Why the first try failed: it sent the background alone (142 080 bytes), and the
watch checks the size against background + thumbnail. Two things did **not** work and are left
out: oraimo's layout write (`0x38` + 37 bytes) right before the file left the watch silent,
twice (it did store the md5); and `0x29`, which the old code sent as "show the background", is
only the query.

The phone now does it all itself (0.2.local.313): Settings → Watch → "Put this week's face on the
watch" sends it over the link, and a new week or a changed room goes on by itself when the watch
is linked (a toggle, one try an hour). oraimo stays as a fallback button. From the desktop:
`scripts/watch/push_background.py [picture.png]` (and `face_probe.py` for the JieLi queries).

## 2026-09-29 — the face without oraimo, and JieLi's door: the desktop session

Brian: "sending over today's clock face on the watch is hectic". Checked on his phone: oraimo
health 2.0.6 takes **no share at all** (no `SEND` filter), so the face had to be saved, found
and picked by hand in oraimo, then waited through oraimo's slow sync. The phone now puts every
new face in his photos and one tap opens oraimo; the real fix is Jarvis pushing it itself.

Two roads, both prepared for the watch on the desktop (the phone's Bluetooth off, since the
watch takes one central at a time):

**1. The MoYoung custom background (low risk, the likely win).** MoYoung v2 watches take a
background as a file over FEEA, driven by the watch:

| step | bytes |
| --- | --- |
| start (FEE2) | `FE EA 20 09 6E` + size u32 BE — file `0x6E`, the user's own face (6) |
| the watch asks (FEE3) | `FE EA 20 07 6E` + chunk u16 BE |
| the phone answers (FEE6) | `file[n·244 : n·244+244]` |
| the watch is done (FEE3) | `FE EA 20 09 6E` + checksum u32 |
| acknowledge (FEE2) | `FE EA 20 09 6E 00 00 00 00` |
| show the background face | `FE EA 20 05 29` · or pick a face: `FE EA 20 06 19 <n>` |

From dawfu (MIT, `david47k/dawfu`) and, for facts only, DaFup (GPL-3.0, `VicGuy/DaFup`).
The background file's layout is not written up anywhere: MoYoung faces are RGB565
little-endian, so 240×296×2 = 142,080 bytes raw LE is the first try, BE the second. It is a
picture, not firmware: a wrong guess scrambles face 6, and picking another face undoes it.
The watch's checksum is printed beside our sum and CRC-32, so the first run also says which
algorithm it is.

```
uv run --no-project --with bleak --with pillow python scripts/watch/push_face.py probe
uv run --no-project --with bleak --with pillow python scripts/watch/push_face.py bg --dry-run
uv run --no-project --with bleak --with pillow python scripts/watch/push_face.py bg --from-phone --activate
uv run --no-project --with bleak --with pillow python scripts/watch/push_face.py bg --endian be --activate
```

When one works, the phone does the same over its own link (BleWatchProvider already writes
FEE2 and reads FEE3; FEE6 and the request loop are what is new), and "put this week's face on
the watch" becomes zero taps.

**2. JieLi RCSP (the road to Jarvis on the watch).** AE00/AE01/AE02 is JieLi's own channel:
files, faces, firmware. It opens only after a mutual handshake, now reproduced:
`scripts/watch/jl_auth.py` is web-bluetooth-e87's reverse-engineered cipher (MIT, credited),
its tables copied by a parser, and it reproduces a captured device exchange
(`uv run --no-project python scripts/watch/test_jl_auth.py`). The first desktop step is only
the six handshake steps:

```
uv run --no-project --with bleak python scripts/watch/rcsp_probe.py
```

It writes no file, setting or firmware. "authenticated — RCSP is open" means the next scripts
(read-only first: target info, the file list) are worth writing; the RCSP frame is
`FE DC BA | flag | cmd | len BE16 | body | EF`.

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
  `OraimoWatch` surfaced it as `WatchState` (merged into `BleWatchProvider` on
  2026-09-23); and `RhythmAnalytics` now prefers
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
- **L4 — replace the firmware.** ~~Not feasible. Off the table.~~ Reopened
  2026-09-23 — see below: the watch speaks JieLi's RCSP, the protocol JieLi's
  own SDK uses for OTA. Research, with a sacrificial second watch.

**So "Jarvis is my watch OS" = L1–L3: Jarvis owns the wrist through the
companion channel.** That is the achievable version of the dream.

## 2026-09-23 — tested from the Dell, and the "impossible" part reopened

Brian: *"the bottlenecks we hit … like not being able to put Jarvis as an OS in
the watch … look for ways to overcome them and not just tell me that they are
impossible."* Measured against the watch itself (from the Dell, while the phone
had let go of the link):

- **Read live:** firmware `01 00 00`, face **#7** active, heart rate sampled every
  **5 min** already, 10 000-step goal, "other apps" notifications **off** (so
  Jarvis speaks under the SMS icon), DND off, 24-hour clock. The custom-face
  layout reply (`0x39`) carries **240 × 296** — the panel size — and an unset
  background: the custom-background face exists and is empty.
- **The link runs at MTU 23.** Every packet longer than 20 bytes must go as
  fragments. The phone used to write a nudge as one write, which the stack cuts
  at 20 bytes — **every wrist nudge longer than a few words arrived broken.**
  Fixed: `Moyoung.fragments` + a bigger MTU asked for and used when granted.
- **A notification is `type, "Sender:message"`** — pushed live from the Dell
  (93 bytes, 5 fragments). **Brian: say whether your wrist buzzed at ~10:10
  with "Link check from the Dell".**
- The classic alarm query (`0x21`) is answered with an unknown `0xF9` — this
  firmware likely uses the newer alarm protocol; Jarvis does **not** touch the
  watch's alarms (it could wipe his).
- A calendar write (`0xB9/0x08`) was followed by the link dropping — cause
  unknown (the phone reclaiming the link, or the command). The codec stays,
  **off**, until verified.

### What the wrist does for Jarvis now (L2, shipped in this round)

`watch/WatchBridge.kt`, all from the same `JarvisContext` as the home screen:

- **The music screen is Jarvis's status line** — track "COSC 435 · at 13:00",
  artist "JARVIS · leave 12:38". Written only while no real music plays.
- **Its buttons are Jarvis's buttons** — while a reminder rings on the phone,
  *play/pause* dismisses it and *previous* snoozes it; *next* answers "what's
  next" on the wrist.
- **Find-my-phone answers** with what's next.
- **The alarm's second voice** — when a reminder rings, the wrist buzzes and shows
  it, so a phone in a bag still reaches him.
- **The link is kept** by a `connectedDevice` foreground service
  (`WatchLinkService`, silent, minimum importance, off in Settings → Watch) — which
  also keeps Android from putting Jarvis to sleep (the other half of "the
  reminders come late").

### L3 — the Jarvis face: two steps, the first one today

1. **Today, no code:** `scripts/watch/jarvis_face_240x296.png` (made by
   `make_jarvis_face.py`) is a 240×296 background in the instrument look —
   graphite, coral brackets, the day arc, the kicker. oraimo health → Watch faces
   → Custom → this image, time position *Middle*, colour white. The watch draws its
   own clock over it.
2. **Next, from Jarvis itself:** the earlier GATT scan found service **`AE00`**
   (`AE01` write, `AE02` notify) — that was labelled "Telink OTA", but it is
   **JieLi's RCSP**, and the firmware string `JLQF…` says JieLi silicon. JieLi's
   own Android SDK, **Android-JL_Health 1.14.0 (Apache-2.0, 2026-01-30)**, does
   watch-face browse / insert / delete / **custom background** and large-file
   transfer over RCSP (with an auth step after connecting). So Jarvis can push its
   own face — and refresh the background image with live content (next class,
   leave-by) a few times a day — from the phone, no oraimo app. Work: add the AAR,
   the RCSP auth, and a background renderer.

### L4 — firmware: reopened, not rushed

The same RCSP carries JieLi's OTA (Android-JL_OTA, also public). A community
watch-face designer and companion exists for JieLi JL7012 clones, and a CLI
dumps/repacks JL faces. Real custom firmware still needs the exact chip, JieLi's
watch firmware SDK for it, and whatever image signing the bootloader enforces —
and a second, sacrificial Watch 5 Max so a bad flash never costs the
one on his wrist. Path: dump the current firmware over RCSP read → identify the
chip/SDK → build → flash the spare. Until then, L2 + L3 are "Jarvis on the wrist".

Sources: JieLi SDK https://github.com/Jieli-Tech/Android-JL_Health ·
OTA https://github.com/Jieli-Tech/Android-JL_OTA · JieLi watch-face designer
https://xdaforums.com/t/app-tool-open-source-watch-companion-watch-face-designer-for-jieli-hk89-jl7012-smartwatches-rebranded-clones.4790357/ ·
JL face CLI https://xdaforums.com/t/jl-cli-hello-watch-3-watchface-tool.4659981/ ·
protocol facts cross-checked with Gadgetbridge's MoYoung support (read, not copied).

## 2026-09-23 evening — why nothing reached the wrist, and the fix

Brian: "hasn't received or notified me of anything even when linked". The phone's
snapshot said `watchLinked=false`, `watchChosen` unset: the phone had **never been
pointed at the watch** — the link waited for a tap on "Connect over Bluetooth" that
nothing asked for. And the Dell had the watch **paired** (Bluetooth LE *and* classic:
hands-free, AVRCP, HID, JL_SPP) from the day's probes; the watch takes one central at
a time, so whenever Windows held it the phone could not.

- The phone now links itself: with the Bluetooth grant and no watch chosen, it picks
  the Oraimo the system already knows (connected or paired) and connects
  (`BleWatchProvider.autoLink`, on app start and every worker tick). The home
  screen's SYSTEMS card asks for the grant once if it is missing.
- A push from the Dell at 17:09:51 ("Round 18 test from the Dell") reached the
  watch over LE (battery 34 %, Windows MTU 517).
- **Brian: remove the watch from Windows (Settings → Bluetooth & devices → oraimo
  Watch 5 Max → Remove)** so the phone always gets it. The Dell reaches it without
  pairing whenever the phone lets go.

## 2026-09-23, 23:00 — "replace the watch's OS": what the watch answers, and the path

Brian: "start replacing the watch's OS with Jarvis — there's a lot of stuff I don't use
there — and put in the stuff I do need". A read-only probe from the Dell (the watch was
free for a minute at 23:00) asked it everything the MoYoung protocol can ask:

| Asked | Answer |
|---|---|
| menu functions enabled / supported (CMD 37, `{}` and `{-1}`) | **no reply** — this firmware does not expose its menu over MoYoung |
| face (41) | #7 |
| supported faces (0x84) | empty |
| custom-face layout (57) | time top, white, no background picture, panel 240 wide |
| language (43) | answered |
| raise-to-wake (40) | off |
| sit-too-long reminder (45) | on |
| do-not-disturb (0x81) | 00:00–00:00 (off) |

So, in order:

1. **Now (0.1.245):** Jarvis sets what the watch does answer — do-not-disturb (to
   Jarvis's quiet hours or off), its own sit-too-long buzz, raise-to-wake — from
   Settings → Watch. The wrist already carries Jarvis: status line on the music screen,
   buttons as Jarvis's, nudges and ringing reminders.
2. **Next — the menu and the face, over JieLi RCSP** (`AE00/AE01/AE02`): this watch is
   JieLi silicon, and its UI (menu entries, faces, backgrounds) lives as resource files in
   the watch's flash, reached through RCSP after its auth step. JieLi's own SDK
   (Android-JL_Health, Apache-2.0) does face install/delete, custom backgrounds and file
   transfer. First milestone: authenticate and list the watch's files from the Dell (read
   only), then push a Jarvis face that redraws itself with the next class.
3. **Firmware** stays research with a spare Watch 5 Max: no flash on the one he wears.

**Why the phone never linked tonight:** Bluetooth was off 21:21–22:36 and again from
22:51 (the phone's own readings). Android drops a GATT client silently when the adapter
goes down; the old code kept the dead handle and every retry returned "already
connecting". Fixed in 0.1.245: the adapter's on/off is watched, a stale attempt is torn
down, the watch is dialled through the link the system already holds (oraimo's), direct
first then background, with backoff — and a link log in Settings → Watch and in the
phone's snapshot.

## 2026-09-24 — the watch as a first-class node

What changed, and what each part's status is (DONE / PARTIAL / EXPERIMENTAL / RESEARCH / NOT SUPPORTED):

- **Stale data is never current — DONE.** `WatchState` keeps each reading's
  *measured* time; the Health Connect snapshot's `at` (when the phone read
  Health Connect) no longer counts as "the watch was seen". A pulse counts as
  now only if measured within 20 min and not overtaken by the watch's "not
  worn" (`0xFF`) reply. `connected` means Jarvis's BLE link, not "some data
  exists". (`brain/WatchFusion.kt`)
- **Presence — DONE.** CONNECTED (link up, heard ≤ 20 min) / PRESENT (a fresh
  reading via Health Connect) / STALE (≤ 3 h) / ABSENT / UNKNOWN, with
  evidence. **Phone left behind — EXPERIMENTAL:** the link dropped with
  Bluetooth on, stayed down 10 min, and the phone has been still and untouched
  since → the phone's place may not be his; attention reads that as
  unavailable. It rests on the link dropping, not on the watch's own steps
  (`FEE1` is not parsed — its layout is unverified here).
- **Watch steps over BLE (`FEE1`) — RESEARCH, evidence being gathered.** On each
  link and beside each pulse request the characteristic is *read* (a read changes
  nothing on the watch) and the link log gets one line:
  `fee1 <hex> → if steps/m/kcal: a / b / c · health connect N (HH:MM)`. The
  candidate is Gadgetbridge's MoYoung layout — three little-endian 24-bit
  numbers — and is used for nothing. **To verify:** after a day with the watch
  linked, pull the snapshot's link log; if the candidate's steps track Health
  Connect's count (which lags by oraimo health's sync), the layout holds and
  `WatchState.stepsToday` can come from BLE. If they do not, the hex is the
  evidence for the next guess.
- **The link — DONE.** When to dial and when to give up is `watch/LinkPolicy`,
  pinned on the JVM: stale attempts torn down and redialled, direct then
  background, redials 5 s → 60 s. The watchdog relinks a link down 10 min with
  Bluetooth on — at most three times an hour, then it says so on SYSTEMS.
- **Buttons — DONE**, by moment (`watch/WatchControls`):

  | Button | Alarm ringing | Music playing | Otherwise |
  |---|---|---|---|
  | play / pause | dismiss the alarm | play/pause the music | answer the live alert ("I'm going" / Done) |
  | previous | snooze the alarm | previous track | "not now" to the live alert |
  | next | — | next track | what's next, on the wrist |
  | volume up / down | music volume | music volume | music volume |
  | find my phone | what's next | what's next | what's next; **twice in 20 s rings the phone** |
  | camera shutter | NOT SUPPORTED (logged) | | |

  A proposed timetable change is never answered from the wrist — that is a
  decision for the phone's screen.
- **Adaptive sampling — DONE.** Jarvis asks the watch for a pulse only when it
  settles something: an unconfirmed gym block, or an unclear moment (at most
  every 30 min) — never at night, on a watch under 15 %, without a link, when a
  reading is fresh, or more than every 10 min. The watch's own 5-minute
  sampling and Health Connect do the rest. (`brain/WatchSampling.kt`)
- **The wrist hears the nudges — DONE.** Pushed battery/sleep/money nudges go
  to the wrist too (only interventions did); the status line adds a dying
  phone: "JARVIS · leave 15:40 · phone 12%".
- **Jarvis face, step 1 — DONE, redrawn as v2 (2026-09-25).** A shared face is a
  picture the watch keeps until the next share, and oraimo's custom dial draws only
  its clock over it (top right or bottom right, his choice in its editor). v1 baked
  live state into it (the phone's battery, "leave 15:40", an alert, today's spend),
  and all of that was stale within the hour: his wrist showed "Over this week's
  budge…", cut off. v2 (`brain/WatchFace` + `watch/WatchFaceRenderer`) carries only
  what stays true all week: the week's classes with their rooms (accepted changes
  applied), the week's tests marked and said at the foot, and "WEEK OF 05 OCT" so
  a stale face says so. The clock's corner is left empty (Settings → Watch → Clock
  on the watch), and text is sized down until every class fits. Nothing is cut off,
  and what doesn't fit is counted. The worker redraws it only when it would say
  something new, and a new face gets one quiet notification ("This week's watch face
  is ready"), a tap to share. Settings → Watch → "Share this week's face" →
  oraimo health → Watch faces → Custom.
- **Discovery, step 3 — DONE (read-only).** Each link writes the services the
  watch exposes to the link log, naming `ae00 (JieLi RCSP)` when present. Nothing
  is written to it.
- **Face push over RCSP, step 4 — RESEARCH.** Needs JieLi's authentication and
  file transfer (Android-JL_Health). Not attempted on the watch he wears.
- **Firmware — RESEARCH**, sacrificial watch only; unchanged.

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
