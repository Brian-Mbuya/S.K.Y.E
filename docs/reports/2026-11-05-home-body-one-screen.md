# HOME and BODY fit one screen (2026-11-05)

For ChatGPT's review. Branch `home-body-onescreen`, off `films-2026-11-05`.

## Why
Brian, 2026-11-05 21:50 EAT, with four phone screenshots: the buttons don't match the UI, the plain
"You're at Home" text is just plastered there, things spill past the dock and can't be reached (on the
launcher a swipe up opens the app drawer, so HOME and BODY can't be scrolled), and he wants every element on
HOME and BODY to fit the first screen, with clutter removed and one harmonious look.

## What changed
- **`ui/Hud.kt`: `FitStack`**, a layout for pages that never scroll and never cut. Children carry a
  `FitSlot(priority, group)`; when they don't all fit, the lowest-priority ones are left out whole (never
  clipped). A group holds alternatives (NEEDS YOU as a full card, a compact row, or its header alone): the
  first that fits shows. Spare height is shared evenly between the children (capped), so the page breathes.
- **One button family.** New `HudAction` (4 dp corners, tile fill, `Line2` edge; main answer filled orange),
  the same look as NEEDS YOU's answers. `HudPill` (was a round pill) now uses the same 4 dp shape. Skip /
  I'm going / Undo on HOME use `HudAction`; "I'm going" is the filled one.
- **HOME** (`launcher/HomePage.kt`):
  - The "You're at Home" line and its "Not sure" pill under the ring are gone. The place was already in the
    header (`THU 05 NOV · HOME`); it is now tinted and tappable, and opens a small sheet: "You're at Home?"
    with Not sure / Yes. Not sure calls the same `notSureWhere()` as before.
  - Ring 196 → 184 dp; header padding trimmed.
  - Everything under the header is one `FitStack`: ring (100), answers (90), cancelled + Undo (85), NEEDS YOU
    (70 full / 69 compact / 68 header), then-line (60), Skye coach line (55), film line (50), to-do (40),
    news (30), "Noticed" (20). Page order unchanged.
  - NEEDS YOU's sheets and the brief's pop-up moved up to `HomePage` so they're drawn once, not per variant.
  - "+N MORE ›" became "ALL N ›" on the NEEDS YOU header (it opens the full list either way).
- **BODY** (`ui/HudPages.kt`, `ui/HomeScreen.kt`):
  - No longer inside a vertical scroll; `HudBody` fills the page and uses `FitStack` (sleep 90, pulse 80, tiles 70).
  - Steps, phone and watch are now three tiles in one row (were a steps card plus two tall tiles that got cut
    off under the Comms Line). Watch tile: a tap finds the watch (the round ◉ button took a third of the tile).
  - The "Outside" card is gone: the weather is already in HOME's header.
  - Sleep: the hours sit on the verdict's line; "Asleep 03:08 → up 10:39" uses a plain dash (the font drew the
    arrow as a stray "ʼn"); the "ESTIMATE · FROM WHEN YOU LAST USED THE PHONE" line is folded into the tag
    (`ESTIMATED  FROM PHONE USE`).
  - Pulse: the sitting label was placed at its tick and ran into "87 TODAY'S RANGE" ("~8̶7̶6"). The numbers now
    sit in one row under the bar: `60 … SITTING ~76 … 87 · TODAY`.
- **`brain/Watchdog.kt`:** SERVER_BEHIND / WRONG_CHANNEL no longer raise an "Updates" finding. Builds go on
  his phone over adb, so the OTA channel lags by design, and nothing he can do from the phone fixes it. That
  was the stale "Updates: the Dell serves an older or non-release build" card on NEEDS YOU. `WatchdogTest`
  updated to say so. CHECK_FAILED / STALE_CACHE still raise their finding.

## Not changed, on purpose
- The FILM "19:00 Shutter Island" line next to a 19:00 event: that event was "Heeeeey Aiesec", a chat phrase
  misread as an event (known bug). Since 11-05 chat-sourced events don't block films. The fix belongs in
  message reading, not in HOME.

## Tested
- Written in a cloud container with no Android SDK, so it was not compiled there. Compile, unit tests, screen
  renders and the phone check run on the Dell. Results are added below once done.

### Results from the Dell (2026-11-05, cut short: Brian's usage was nearly out)
- Compiled with no fixes. WatchdogTest, RedesignScreensTest, LauncherScreensTest and FilmBookTest passed, before the calendar-sync merge; not re-run after it. The PNG renders were not looked at. The full suite was not run.
- Added BODY renders with his real numbers to RedesignScreensTest (`redesign-body-real`, `-115`).
- Build 0.2.local.609 (films-2026-11-05 + this branch + calendar-sync) installed on his phone over adb.
- One real-phone screenshot each of HOME and BODY: nothing cut off or overlapping, nothing past the dock, no "You're at Home" line, no "Updates" card, pulse labels apart, all three BODY tiles visible above the Comms Line. No crash in the log's crash buffer.
- Not driven: tapping the place sheet, Skip / I'm going (no event was on the ring), NEEDS YOU with a card, calendar sync.
- Left as is: the PHONE tile's screen line ellipsizes ("12h 06m ..."); LAST NIGHT sits tight against its tag.
