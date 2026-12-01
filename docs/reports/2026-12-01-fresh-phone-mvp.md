# 2026-12-01 — Skye on a brand-new phone: what broke, what changed

Brian: "the simulator should be a brand new phone and Skye is new to it … the initial setup asks only the important
stuff … make it so that the initial download ain't so big … initial look make it light theme … weather has been saying
rain for two days now without nothing".

Run on a clean Android 14 emulator (Pixel-sized, no accounts, nothing preloaded), public build (no server address),
then two weeks of made-up M-Pesa messages posted as notifications.

## What a stranger saw, and the fix

| Found on the fresh phone | Fix |
| --- | --- |
| A battery-exemption popup over the very first screen, before "Hi, I'm Skye" | Asked inside the welcome, right after the other permissions (`MainActivity`, `SkyeLauncher`) |
| Home on day 1: 7 cards, two about "the Dell", "Tailscale is off", "sign in again", plus a "P4 · OFF" chip | `settings/ServerLink`: a phone never linked to a server never hears about the Dell, Tailscale, sync or the P4 (`Watchdog` SYNC/TAILSCALE/UPDATES, `HomeViewModel.needsToken`, the P4 chip) |
| Notification access (what reads M-Pesa and class groups) never asked; it was card 6 of 7 | Opened as the welcome ends (`SkyeLauncher` onDone) |
| "When do you usually game?" and "18:00 Gym · no gym on record yet" under "Watching quietly for 6 more days" | `FirstWeek`: no questions, offers or Skye plans in the first week (Home, Tasks) |
| "Watch link" setup card on a phone with no watch | Only once a watch has been picked; linking lives in Settings |
| The welcome's choices (Tasks / Money / Body) were thrown away, and `signalsOnByDefault()` was never called, so MONEY said "Money is off" after he picked it and allowed access | Choices applied to the signals; signals default on at start (`AppContainer`) |
| Brian's own week (church, Rotaract, his gym plan, his sleep) seeded into any phone that turned a routine on | Only on his own build (`SensorWorker.seedWeekly`, `BuildConfig.SERVER_URL`) |
| "Approaching this period's budget" and "90% used · at this rate KSh 48,015" on the day money came in | With the money coach on, its big-day and broke cards speak; the old bands stay quiet (`ContextEngine`) |
| BODY said "Body is off" with activity allowed | "Counting your steps from now"; a watch is optional |
| Default look followed the phone (dark) | Light by default; Dark and Match phone one tap away |

## Weather: "rain" for two days with none

Open-Meteo's `precipitation_probability` is the share of model runs with any rain at all; in the short rains the
highlands read 60–90 % most afternoons while the amount forecast is a trace. The phone also showed a forecast of any
age when it could not refresh. Now: the forecast asks for amounts too; an hour under 0.3 mm or a day under 1 mm is at
most "possible"; "rain" now only with rain falling in the model's current hour; a forecast older than 3 h is not shown;
with no location fix the last town is used so it keeps refreshing (`ai/Weather.kt`, test in `RainWhenTest`).

## Size

Release shrinking on (R8, nothing renamed; Skye's own classes and the model runtime kept whole): 36.0 MB → 27.4 MB.
21 MB of what is left is the on-phone model runtime (`liblitertlm_jni.so`).

## Privacy before going public

No keys or tokens in the code or history (searched for Google, GitHub, OpenAI, Slack keys, private keys, the Kaggle
token). In the code now: a family member's name and phone digits in money tests and comments replaced with "John
Kamau 0700…"; the Dell's Tailscale address moved out of the code into the build (`JARVIS_SERVER_URL`), and replaced in
docs and tests. Classmates' first names in synthetic test lines remain. **The git history still has the old values**;
rewriting public history is Brian's call.

## Tests

1,285 Android unit tests: all pass except MigrationTest's 3 (the release variant has no schema assets; known).
