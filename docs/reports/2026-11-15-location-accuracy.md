# Report: location made sharp — Play's fused engine, passive fixes, faster fences

**Date:** 2026-11-15/16 · **Branch:** `mvp-location` (cut from `integration-2026-11-12`)
**Ask (Brian, 2026-11-15):** "making sure location accurate, like very ACCURATE, u got gps and net to accomplish this."

## What was wrong

The whole resolution stack above the fixes (PlaceResolver, PlaceDwell, WifiPrints, VenueBook) is sound and
battle-tested. The weakness was the fixes going *into* it:

1. **The app never used Google's Fused Location Provider.** Every fix came from the framework's
   `LocationManager` — the source of the ±2.3 km cell guesses (2026-09-23) and the week where half the fixes
   sat at exactly ±100 m (2026-11-04). On Android 12+ the framework's `fused` provider is a thin shim on many
   OEM builds; Play Services' `FusedLocationProviderClient` is the engine that actually blends GPS, Wi-Fi,
   cell and the motion sensors — and the app already ships `play-services-location` for geofences and
   Activity Recognition. It was one import away the whole time.
2. **No fixes between ticks.** Location was only read when the 15-minute worker ran. Every fix the map or the
   weather app computed in between was thrown away.
3. **Geofences were lazy.** ENTER/EXIT only, no initial trigger (after a reboot or re-register the place he was
   already in never fired), and Play's default responsiveness, which may sit on a crossing for several minutes
   — on top of "takes quite a while to notice location" (2026-10-22).
4. **"Newest fix wins" in `lastLocation`.** A fresh ±2 km tower guess outranked a 3-minute-old ±15 m GPS fix,
   which is exactly backwards.

## What changed

- **`sensors/Flp.kt` (new).** `Flp.current()` asks Play's fused engine for one `PRIORITY_HIGH_ACCURACY` fix;
  `freshLocation` tries it first and keeps the old `LocationManager` ladder (incl. the throttled raw-GPS
  retry) as the fallback, so a phone without Play Services behaves exactly as before.
- **Passive fixes, free.** `Flp.registerPassive()` (from `JarvisApp.onCreate`) listens at `PRIORITY_PASSIVE`:
  every fix another app pays for is kept in prefs, feeds `lastLocation`, and a move of >150 m wakes the
  brain at once (throttled to one wake per 3 min). Zero extra radio time.
- **`sensors/FixPick.kt` (new, pure).** The fix to believe minimises *doubt* = stated error + 70 m per minute
  of age (walking speed). `lastLocation` now picks across all providers + the passive fix with it.
  `FixPickTest` covers it.
- **Geofences v2.** DWELL transitions with a 5-minute loiter (Play confirms the stay even when WorkManager
  ticks sleep in Doze), `INITIAL_TRIGGER_ENTER|DWELL` so the current place fires right after re-register or
  reboot, and `notificationResponsiveness = 60 s`. Signature bumped (`v2|`) so the fence set re-registers on
  first tick after install.

## What did not change

PlaceResolver, PlaceDwell, WifiPrints, VenueBook, OsmPlaces and all their dated rules are untouched: better
fixes in, same honest rules over them. No new dependencies. Nothing new leaves the phone — the fused engine
runs on-device like the framework providers; coordinates still go only where ADR 0012 already sends them.

## Verify on the phone

1. Install the build; walk library → gym → home. `dumpsys … WatchLinkService` should show place changes with
   `basis` in spot/wifi/print and `accuracy_m` well under 100 where buildings were told apart.
2. Reboot: the place he is in should fire within ~6 minutes (initial trigger + loiter), not at the old "leave
   and come back".
3. Check the event log's `PLACE_CHANGED.lag_s` across a day — the week review reads it; it should drop
   against the 2026-11-11 numbers.
