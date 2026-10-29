# Skye — 2026-10-28: four tabs, step 2 of Brian's redesign

Written for ChatGPT's review. Follows `2026-10-28-delete-task.md` (c23f81f). Step 2 of Brian's spec
(canvas: BODY · HOME · TASKS · MONEY): the tab strip and the pager, with today's pages moved in unchanged.

## What changed

- **Pages.** The launcher's pager was BODY ‹ HOME › TODAY › WEEK. It is now BODY ‹ HOME › TASKS › MONEY
  (`launcher/LauncherHome.kt`, `PAGES`). Home is still page 1, so the Home button lands where it did, and
  HOME's "see the day" link still goes to page 2 (now TASKS).
- **TASKS** (`ui/HudDays.kt`, `HudTasks`): a 36dp TODAY | WEEK switch over the old TODAY and WEEK pages,
  which are drawn exactly as before. The choice survives recomposition (`rememberSaveable`).
- **MONEY** (`HudMoney`): WEEK's money card, moved off WEEK (`HudWeek(withMoney = false)` inside TASKS) so it
  is shown once. Its label reads THIS WEEK under the page's MONEY title. With no M-Pesa read yet it says so.
  SPENDING | HABITS + SAVING is step 5.
- **Tab strip** (`launcher/TabStrip.kt`): BODY · HOME · TASKS · MONEY, mono 10sp, 44dp tall, top edge at
  60dp (or under the status bar if that is lower), between the 48dp side rails. A 2dp underline in the tab's
  colour (Body teal, Home and Tasks orange, Money violet; red is kept for bad news) follows the finger: it is
  drawn from the pager's offset in the draw phase, so a swipe recomposes nothing. A tap animates to that tab.
  The strip sits inside the column that fades and shrinks as the drawer comes up, so it leaves with the pages.
- **Safe area** (`ui/Hud.kt`): `SafeArea.Top` 64 → 116dp, so every page's content starts under the strip.
  `SafeArea.Strip` (60dp) and `StripHeight` (44dp) are new. The bottom (dock and search) is unchanged here.
- `Segmented` is the shared 36dp switch; MONEY uses it in step 5.

Nothing else moved: the drawer, the search line, HOME's cards, the 10-27 fixes (alarms, outbox, provenance,
WEEK's NOT CONFIRMED, delete) are untouched code.

## Checked

- 955 JVM tests, 0 failures (same count as c23f81f; no logic changed).
- Screen renders (`-Pscreens`, `RedesignScreensTest`): HOME, HOME full, BODY, TODAY, WEEK, and new TASKS and
  MONEY renders, with the strip drawn over each. Nothing crosses a rail; the strip lights the right tab.
- Release build signed and installed on his phone.

## Not yet checked

- **Driving it on the phone.** At 00:47 the phone was locked with his PIN, which I do not enter. Taps and
  swipes on the strip, Home returning to HOME, the drawer over the strip, and frame times are owed on the next
  unlocked session; the result goes in the next report.
- **HOME is 52dp shorter.** In the "HOME full" render the FOR NOW row now sits close under the NEEDS YOU card.
  HOME is rebuilt in step 8 (cleaner, fewer items); not patched here.
- The TASKS page shows the switch's TODAY and the old page's TODAY title; step 4 rebuilds TASKS.

## Open from earlier

- Search typing on HOME still lands ~55–60% of frames late on his phone; performance is step 9.
- The test tasks "buy milk" / "buy bread" are to be removed with "delete …" once the phone is unlocked.
