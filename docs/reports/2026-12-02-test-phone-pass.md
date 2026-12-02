# Test phone pass: places, Wi-Fi wakes and methods ART would not compile (2026-12-02)

**Asked:** Brian, going out: "use a test phone". Analyse Skye again on the emulator: errors, responsiveness, lag,
places to improve.

## Found and fixed

1. **Three hot methods ran interpreted.** The emulator's log said `Method exceeds compiler instruction limit: 17794 in
   SensorWorker.sensePlace`. `dexdump` of build 792 found two more over ART's 10,000-code-unit limit:
   `MessageIntake.handleLine` (13,180, every message) and `DayTick.tick` (11,634, every tick, grown by this week's gym
   rules). All three are split into phases of their own (`senseFix`, `learnFromFix`, `readPlace`, `nameFromMap`,
   `learnAtPlace`, `recordPlace`, `candidatesAndTrips`; `readByRules`; one function per DayTick rule plus `pinPlaced`
   and `dropStrayRings`). Behaviour is unchanged; the order of every step is kept.
   `scripts/method_sizes.sh` now fails the CI build when a `com.jarvis.app` method passes 9,000 (Dump.write, USB only,
   is let through). This is the rule CLAUDE.md already states ("Hot methods stay compilable"), now checked.
2. **"I'm at the gym" in the Tell bar saved no point.** Only HOME's where-are-you chip saved a spot from his word; the
   Tell bar set the place and nothing else, so his word never taught Skye where the gym is. Now a tick within 30 min of
   his word, standing still, with a fix taken after it and sharp to ±40 m, saves "gym · you said"
   (`PlaceResolver.saidSpot`). Not where another of his places (home) covers the point. The chip uses the same rule.
3. **Joining a Wi-Fi waited for the quarter-hour.** Places named by their network (the hostel, campus) have no
   geofence, so walking in waited up to 15 minutes. The always-on service now listens for Wi-Fi joined or lost and asks
   for a batched run (2–5 minutes).

## Measured, nothing to fix

- Cold start of HOME on the emulator: 1.3–1.8 s; 1.26–1.35 s after `compile -m speed-profile`. The APK ships its baseline
  profile; a sideloaded install runs "verify" until Android's idle compile, so the first day is a little slower.
- Swiping between tabs: Skye's own code was under 1% of CPU; 61% was the emulator's software GPU pipe. Jank must be
  measured on his phone (`dumpsys gfxinfo`).
- One ANR on the emulator's very first launch (build 782, 10:31): no focused window while the first screen composed,
  with the emulator at 67% kernel time from page faults after boot. Not seen since; check his phone's dropbox.

## Tests

`SaidSpotTest` (4), `GymSlotTest` (3) new; the whole suite is run before the commit.

## Fake-GPS walk (build 793 on the emulator)

- "I'm at home", then "I'm at the gym" 700 m away: both points saved by the tick after each ("home · you said",
  "gym · you said"). Before 793 neither was.
- Walking back home: still "gym" ten minutes later. The emulator had only foreground location, so no fences and no
  passive fixes; the tick then went by a fix six minutes old. With "all the time" granted, Play refused the fences with
  1000 (Google Location Accuracy off on the emulator), silently.
- Fixed: the HOME card "Location · all the time" asked for the foreground grant again, so it never cleared; it now asks
  for "all the time" once the foreground grant is there. A refused fence (1000) is kept, and HOME asks him to turn on
  Google Location Accuracy (`Geofences.refused`, setup item "accuracy" opens Location settings). Cleared by the next
  fences that take.

## HOME card labels (build 794 on the emulator)

The morning news ("This morning: …") and "Rain coming in the next 3 hours" were labelled SKYE · BODY: every body
notice took its type's word. `adviceKind` now reads the notice too: news → NEWS, rain → WEATHER, phone time → PHONE
(`AdviceKindTest`).
