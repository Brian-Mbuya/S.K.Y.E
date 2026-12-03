# 2026-11-24 — App drawer to the v3 boards (AppDrawer, AppDrawerDark, AppDrawerLarge; D1–D3)

Brian: "what about app drawer, can you analyse the artifact and make it, stop cutting corners".

Board → app, item by item:
- Full screen, no frame, no grid: the launcher no longer draws SkyeFrame behind the drawer; the drawer fills with bg.
- Search at the top (48 dp, search icon, "Search"), the keyboard only when he taps it (the drawer never focuses it).
  Filters as he types; nothing matches → "No app called “x”". Enter: one match opens it; no match goes to Tell Skye.
- ⋮ beside it (40 × 48): A to Z / Most used (minutes in the foreground over two weeks) / Hide apps (while on, a tap
  hides an app), the chosen one ticked.
- Grid 5 × 6, or 4 × 5 at large text (font scale ≥ 1.3): 52 / 60 dp icons, 106 / 120 dp rows, one-line names
  (12.5 / 16 sp), the only ellipsis allowed (G2). Pages side to side; page dots under them (current: 8 dp square in the
  accent; others 6 dp circles). Swipe down closes (unchanged).
- Icons are the apps' own, untouched: no tile, no chamfer, no tint. An app with no icon gets a plain letter circle.
- Removed (not on the board): the close-down button, "ALL APPS · A–Z", "N MATCHES", the ‹ › buttons, "Swipe sideways
  for more · 1 of 3", the "Tell Skye: …" row.

Hold on an app keeps its menu (Add to Home, App info, Hide from apps, Uninstall).
Checked: compiles; the phone was off USB, so no phone shot yet.
