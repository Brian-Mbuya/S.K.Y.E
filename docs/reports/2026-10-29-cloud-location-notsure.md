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

## 3. Formatting: news sheet and bar answers

`capture/CaptureBar.formatted` gains one mark: a "^ " line is drawn smaller (13 sp) and muted, under the line above.
The NEEDS YOU sheet now runs every body paragraph through `formatted` (it was plain text). Today's news is built as
`- **Headline**` then `^ Source · your chats talk about X`, one paragraph per story, so each is a bold bullet with its
source and reason on a quieter line. Bar answers already had bullets/bold (previous report). Test: `FormattedTest`.

## 4. High / low interest, his own word

`ai/Interests.Topic.level` (HIGH / LOW / null). HIGH: +100 score, never quiet, leads the brief. LOW: kept and listed,
always quiet, so never in the brief or HOME. null: the old reaction rules. The news sheet's old "Following / Quiet" text
lines are replaced by a YOUR TOPICS list with High and Low pills per topic (tap the lit one again to clear).
Test: `InterestsTest`.

## 5. ChatGPT review: found-empty vs unavailable vs stale

New `brain/DataRead.kt` (not `Read`: ContextEngine has a private `Read`): `DataRead.Found` / `Stale` / `Unavailable`, `DataRead.of { }` (re-throws cancellation),
`staleAfter`, `rows()`. `ContextEngine.commitments` reads classes, deadlines, reminders, tasks and class changes through
it; anything unreadable is named in `JarvisContext.unreadable`, and the briefing says "Couldn't read your … just now:
don't say there are none" instead of answering "no classes". The other ~25 `getOrDefault(emptyList())` reads in
ContextEngine (history, logs) are unchanged: their failure only makes learning poorer, not an answer false. Stale is
wired as a type but no read is marked stale yet (the tables carry no sync time). Test: `DataReadTest`.

## 6. OTA: signed in CI when the key is in secrets

`android-ota.yml` built only an unsigned APK, which the Dell signed (`sync-android-release.ps1`). With the Dell off,
nothing on GitHub could be installed. Now, if the repo has `ANDROID_KEYSTORE_B64`, `ANDROID_KEYSTORE_PASSWORD`,
`ANDROID_KEY_ALIAS` (and optionally `ANDROID_KEY_PASSWORD`) secrets, the build is signed through the existing
`ANDROID_KEYSTORE_*` env in `build.gradle.kts` and `skye.apk` is added to the `android-latest` release. Without the
secrets nothing changes. Brian has to add the secrets from the Dell (the 10-27 key on B: / C:\SkyeBackup).
