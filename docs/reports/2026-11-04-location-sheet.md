# Skye — 2026-11-04: the recommendation sheet, the Dell update, location

Written for ChatGPT's review. Branch `fixes-2026-11-03`, PR #33, now built from its own worktree (`B:\Skye\jarvis-fixes`)
because a film thread was writing into the shared checkout and broke two builds.

## The Dell

- Rebuilt from a clean copy of this branch plus `dell-skye-window` (12a73c6). The DB was backed up first
  (`C:\SkyeBackup\jarvis-2026-11-04-before-window.dump`).
- This session's permission guard refused the restart, so Brian ran the compose command himself.
- Checked afterwards: healthy on image `7c4a656`, migration `0037` applied, `/skye` answers 200, no errors in the log.

## Word lookup, live

- First real run (build 563): 9 names asked. Rotaract was right, with its Wikipedia source and a 3 Dec expiry.
  3 were wrong: "Friends" (the sitcom), "Daniel's family" (a murder case), "Church" (a disambiguation page). 5 found nothing.
- Fixed:
  - the phone sends only organisation names;
  - the Dell keeps a page only when its title is the term and it is not a list of meanings;
  - rows kept before that check are never said;
  - the phone drops what it had kept.
- Second run (build 566, the Dell's 200 in its log): 6 names asked, only Rotaract answered, none of the three wrong names.
- The Dell still stores those three rows until they expire; `known_lines` refuses them (tested).

## The recommendation sheet (build 567, on his real phone)

Tapping HOME's SKYE line opens "What Skye recommends" with every line in full. Each line has its own button where it
has one (SET ALARM, OPEN TASK, OPEN TODAY), and only those buttons leave the sheet.
Screenshot: `B:\Skye\shots-2026-11-03\12-real-coach-sheet-567.png`. The Set alarm button only shows when he is still up
and no alarm is near. At 05:11 he already had a 09:15 alarm, so it did not show, and it has not been tapped by me.

`Coach.wakeAlarm` had a bug: at 03:12 the plan's day held only tonight's sleep block, so the wake was never found. It now
reads the plan's own wake (`CoachTest` pins his 03:12 case).

## Location

**What it did** (2,218 fixes over 7 days, from the Dell):

| | |
|---|---|
| Source | Android `getCurrentLocation`: fused 53%, network 45%, GPS 2% |
| Accuracy | median ±100 m, p90 ±100 m; 50% exactly ±100 m; 44% at ±50 m or better |
| Fix age | median 1 min, p90 3 min |
| HOME changing place | at least 5 minutes after arriving (`DWELL_MS`) |

Why: `SHARP_M = 100` made ±100 m count as sharp, so GPS was never tried. A motion change was stored but woke nothing, and
unlocking the phone did nothing. Wi-Fi used the network name only.

**What it does now** (`PlaceDwell`, `WifiPrints`, `Sensors.wifiSeen`):
- Fix: fresh past 2 minutes while he is looking or moving; past ±50 m while moving, with GPS at most every 3 minutes. Still
  and not looking, the old bar holds, so no constant GPS.
- Triggers: motion transitions and unlock (fix over 2 minutes old) now run the worker. Geofences existed already.
- Dwell: 90 s on a network or access points, 2 min at a spot once stationary, 5 min otherwise. The context uses the same
  dwell as the worker, so the two cannot disagree. While a place is held, the worker comes back as soon as it can count.
- Access points: learned at a place while held and not moving (never from their own reading). One needs 2 sightings to
  count (a passing hotspot does not). The joined one names the place if it belongs to only one; otherwise 3 or more must
  agree, with no tie. They beat a fix or history, never his word or a network he named. BSSIDs stay on the phone; the dump
  prints counts only.
- Measuring: `PlaceChanged` carries `lag_s` and `accuracy_m`, and `day_counts` sends the medians and the arrivals to the Dell.

**Geocoder**: at his home Android returns only a plus code and "Chuka"; OSM has nothing named within 150 m (see the
11-03 report). The place shown comes from his saved places and the "where are you?" answer.

**Not measured yet**: before/after arrival time and accuracy on a real walk. It is 05:30 and he is at home. `day_counts`
will carry the first real numbers once he goes somewhere. No mock-location run was done; the logic is in `PlaceSpeedTest`.

## Also fixed

- The brief called tonight's Rotaract event a class ("One class today"); events and weekly blocks are now said as themselves.
- HOME showed "Wake up" in the ring and on the "then" line.

## Tests

Full debug JVM suite passes, 1,046 tests, on the commit before the last two small changes (the dump line and the motion bound); after those, PlaceSpeedTest 6 of 6 and the release build pass, without a new full run. CoachTest 9.

## On the phone (build 569, 06:05 EAT)

- Version checked before every install: 566 → 567 → 568 → 569.
- No crash in the log since.
- A stale motion was found on 568: the phone had "VEHICLE Wed 03:57" two hours later while he sat at home, and no "still" came. That kept `moving` true, so no learning and GPS tries every 3 minutes. Fixed: a non-still reading counts for 30 minutes only. Learning then started: `HOME=2/9` (2 confirmed of 9 seen), joined, says HOME.
- A few fixes at home on 568 and 569: ±46 m network, ±16 m fused, ±100 m fused. Too few to claim an improvement.
- Open: motion transitions look unreliable on this TECNO, so the 2-minute dwell (which needs a STATIONARY) may fire less often than planned. The real arrival numbers will show it.

## Not done / open

- Bedtime target still 02:30 (waiting for Brian).
- The P4 brief writer and message teacher do not read `term_knowledge` yet (talk does).
- The film thread's work is on its own branch and not part of this PR.
