# Skye — 2026-10-29 cloud session: location honesty, "Not sure", formatting, interests

Written for ChatGPT's review. Done from a cloud session (the Dell lost power): nothing here was built or driven on the
phone; CI is the only check. Follows `2026-10-29-interests-location-bar.md`.

## 1. Location said "home" while he was across town (17:07)

Cause (`brain/Places.kt`, `PlaceResolver.resolve`): HOME is known by its own Wi-Fi and has no map spot. Off that Wi-Fi,
a rough cell fix "covered" HOME because a place with no spot counted as covered, so HOME stood for three hours
(`ROUGH_HOLD_MINUTES`). Fix:
- a home known by its own network is dropped at once when the phone is on another network, and held only
  `OFF_NETWORK_MINUTES` (15) when on none;
- a rough fix with no spot to check against holds a place only as long as plain history (45 min), not 3 h.

The "where am I?" answer (`ai/Briefing.now`) now speaks to him ("You're at …", "Skye reads you as …"), and when he
reads as travelling it only names a place confirmed in the last 10 minutes, otherwise "Not sure where you are: you seem
to be on the move." The place's "no gym here" line is only given when a place is claimed. Gemma's bar prompt says to use
"you" and never contradict itself.

Test: `PlacesAndTravelTest` "home known by its network is not claimed off it…".

## 2. "Not sure" button

HOME's "You're at X" now sits on its own line with a **Not sure** pill (the I'm going / Skip answers below it, so three
fit the width). "Are you at ___?" in NEEDS YOU gains **Not sure**. Both call `HomeViewModel.notSureWhere()`: forgets
the said/last/pending place (`SensorStore.forgetPlace`), snoozes the ask 3 h, logs PLACE_CHANGED UNKNOWN. A known
network or sharp fix brings the place back.

## Not done / open
- Not phone-tested. No Android SDK in the cloud container; compile + unit tests run in CI only.
