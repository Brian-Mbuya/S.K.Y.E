# Skye's final design, wired (builds 697–698)

Date: 2026-11-21 → 2026-11-23. Branch `claude/skye-final-design`, cut from `claude/skye-understands-adapts` (build 694).
Source design: Brian's canvas "Skye Final Prototype" (24 artboards: Welcome, Body, Home, Tasks, Money, Apps, Tell Skye,
Settings, each light and dark, plus lock screen, first week, widget, access-off states).

## What Brian asked
1. Make Skye look like the canvas.
2. Wire every existing feature into it, except the weekly reports and morning briefs (remove those).
3. Strip what the phone already does (the alarm) and wire Skye into the phone's own apps instead.
4. Remove the previous redesign as if it never existed.
5. Install on his phone, drive every screen, make it look genuinely good.

## The previous redesign
Builds 695/696 (PR #47, commits 2b0d3ec…9b55535) are not on this branch: it starts from 176a016 (build 694). Their
screens never existed here. The older v7/v8 HUD screens were deleted too, so there is one look.

Deleted UI files: `launcher/LauncherHome, HomePage, HomeOverlays, LauncherUi, AppDrawer, CommandMenu`,
`ui/HomeScreen, HudPages, HudDays, NeedsYou, CommsLine, TaskCards, TasksProgress, ReceiptsLine, FilmLine, SkyeMark, PopOut`,
`capture/CaptureBar`. Their non-drawing logic (NEEDS YOU entries, missing setup, the edit actions, the reading kinds)
moved to `ui/Needs.kt` unchanged.

## The new screens (`ui/skye/`)
| Canvas board | File | Wired to |
|---|---|---|
| Frame | `SkyeFrame.kt` | Drawn on the canvas's 390×844 grid; side names are tap targets for the swipe |
| Home | `SkyeHome.kt` | Ring = task progress, month budget used, sleep+steps; centre cycles day/money/body; NEEDS YOU card = alerts, recommendations, clashes, questions, tasks read from messages, people waiting, setup fixes, suggestions (same entries as before); Tell Skye bar; dock = the phone's default Phone, Messages, Camera, Browser, Files |
| Home · first week | `SkyeHome.kt` | Shown only in the first 7 days after install |
| Body / not connected | `SkyeBody.kt` | Sleep, steps, heart or gym gauges; last night strip; last 7 days (new `Body.week` from the sleep list and the watch's hourly log); gym card with tickable exercises (`gymMark`); tonight tip with the coach's alarm (Clock app); Health Connect permission when off |
| Tasks | `SkyeTasks.kt` | TODAY = his day rows with type + time, free stretch with Skye's suggestion (take/skip), today's clash (Noted), open coursework, "Skye read N messages" with Right/Wrong/Not useful labels; WEEK = classes per day + due items + later; Skye plan = the TASKS recommendation; a tap opens the existing edit sheet |
| Money / access off | `SkyeMoney.kt`, `MoneyView.kt` | Safe to spend today (smaller of budget left today and balance after Fuliza over days left), balance, Fuliza, month vs budget, a bar a day, coming up, last 7 days by day with spending/not spending per Brian's rule (`Money.isSpend`), the MONEY recommendation |
| Apps | `SkyeDrawer.kt` | Every app A–Z in pages of 4 columns, search, hold for info/hide/uninstall; a search that matches nothing goes to Tell Skye |
| Tell Skye | `SkyeTell.kt` | The same capture parser and commands; "SKYE WILL" preview before Confirm; answers and confirm/undo; also opened from any app's text menu and the assistant gesture (`SkyeLineActivity`) |
| Settings | `SkyeSettings.kt` | Look (light/dark/match phone), text size, what Skye reads (sensor switches), watch & Health Connect, the phone's own Clock and calendar, home app; "All settings" opens the older sheet (timetable, budgets, places, quiet hours, Dell, updates) in the new colours |
| Welcome | `SkyeWelcome.kt` | Four steps; asks Android for calendar, location, activity, notifications; home screen or pinned widget; look |

Colours and type are the canvas's own (Chakra Petch + JetBrains Mono; light white/blue, dark black/orange). The old
`Hud` and `JarvisColors` tokens now read the chosen palette, so every older sheet follows the look.

## Removed
- Morning brief: no intervention (`forBrief` gone), no P4/Gemma writing jobs, no Home card, no "brief" line answer.
- Weekly brief/review card: no P4 job, no Home card, no Settings WEEK group. `WeeklyReview`'s week numbers stay: Costs read them.
- Voice: the whole `speech/` package (Voice, MorningBrief, SayForm).
- Skye's own alarm sound: reminders are snoozable notifications; the wake nag is a notification; only a wake-up the
  Clock app did not hold still rings (the existing safety net). The ringtone picker is gone.

## Handed to the phone
- Alarms: Clock app (unchanged path, now the only one). Timers: `AlarmClock.ACTION_SET_TIMER` (new `PhoneApps.timer`).
- Dock and Settings open the default apps by role (`control/PhoneApps.kt`).

## Found on the phone
Build 697 crashed on open: `CorruptionException … invalid tag (zero)` in a Preferences DataStore — a file half-written
when the phone died, not the redesign. Both DataStores now replace a corrupt file with empty preferences instead of
crashing. Cost: whatever was in that file (sensor switches or the Dell address/token) is back to defaults once.

## Not done / honest gaps
- The canvas's "Delete everything Skye knows" and cash spending have no backing feature in Skye; not added.
- The lock-screen board is Android's own lock screen; notifications keep their existing channels.
- The edit sheet still offers a task's checklist (existing feature, not redrawn).

## Tests (2026-11-23)
`testReleaseUnitTest`: 1228 run, 3 failed, 1 skipped. The 3 are `MigrationTest` looking for Room schema JSONs (9–11)
that the release unit-test variant does not get as assets; they do not touch anything changed here. Tests for code that
is gone were deleted: the old screen renders (`ScreensTest`, `LauncherScreensTest`, `RedesignScreensTest`), the brief and
voice tests (`BriefCheckTest`, `WeeklyBriefTest`, `SayFormTest`, the "brief" bar line), `CommandMenuTest`,
`FormattedTest`, `TaskCardsTest`. The new screens have no render test yet.

## On the phone (builds 698–701, 2026-11-23)
Driven over USB on the TECNO, dark and light. Screenshots: `B:\Skye\shots\2026-11-23-final` (not in the repo).
Fixed from what the phone showed:
- Overlays (drawer, Tell Skye, Settings, Welcome) let taps through to the page under them; they now take every touch.
- The frame's side names (BODY ‹ / › TASKS) were under the pager and never got a tap; they are doors above it now.
- A vertical fling anywhere could pull the notification shade; the swipe now lives only on HOME and BODY and needs distance.
- The dock shows his real apps with their own icons (pinned, else most used); hold to remove, "Add to Home" in the drawer (Brian, 2026-11-23).
- Ring centre and calm line shortened; "SUN" at night reads "CLEAR"; Tasks header no longer cut; plan card never offers Ignore as its main button; month bar turns red over budget; duplicate money tip removed; switch knobs readable; widget in the new colours.
- A balance more than a day old is labelled "as of …" and no longer drives safe-to-spend: the crash loop since Thu 19 Nov meant no M-Pesa alert was read until 23 Nov, and they cannot be read back (no SMS access, by design).
