# The Jarvis interface, v7 — techy orange (2026-09-25)

Brian, 2026-09-25: *"redesign the interface … use the inspiration from the three
[Muse, Alexa, Iron Man's JARVIS] … theme is techy orange. We can't be like Iron
Man — I don't have a suit — but I have a watch, a phone and data … let him exist
without me knowing he exists but be a major part of my life … the launcher
sucks."*

This is the research, the principles taken from it, and the design they
produce. It changes how Jarvis **looks and is reached**, not what it knows: the
screen still reads one `JarvisContext` and every function the launcher had is
kept.

## What each of the three teaches

### JARVIS (Iron Man films; HUD by Jayse Hansen / Cantina Creative, Territory Studio)

- **Periphery to centre.** In the suit's HUD most gauges stay small at the edge
  of Tony's vision while they are not needed, and grow and move to the centre
  when they are. Importance is shown by *position and size*, not by more
  panels.
- **Nothing is decoration.** Designed for stereo, everything on screen was in
  focus and readable, so every element had to have a function. Ornament
  earns its place by encoding something (a ring that *is* the countdown).
- **It anticipates informational needs.** JARVIS monitors the surroundings and
  says the thing before Tony asks — briefly, exactly, with calm authority and
  a dry edge. A fact, then its consequence. Never a paragraph.
- **Situational awareness at a glance.** Suit power, targets, comms — the
  state of the system is always visible, at the edge.

### Alexa (ambient computing, Hunches, Alexa+ on Echo Show)

- **Proactive, personal, predictable** is Alexa's own vision statement; one in
  four smart-home interactions is now started by Alexa, not the user.
- **Hunches**: notice what is off ("the door is unlocked and it's after
  10 p.m.") and offer the fix — with a high bar before acting on its own.
- **Presence-aware and glanceable**: the display adapts to who is there and
  what is happening, readable from across the room.
- **State as light**: the Echo ring tells listening / notification / trouble
  without a word. One ring, colour and motion as the vocabulary.

### Muse (Meta's personal agent, announced 2026-09-08)

- **Works in the background and pings only when it needs approval or input.**
- **Goals become plans**, then it follows through — birthdays, plans and
  deadlines "don't slip".
- **Asks before consequential moves** (sending, paying) — never behind your back.
- A home that is a **feed of your priorities**, not a menu of features.

### Calm technology (Weiser and Brown; Amber Case)

- Require the smallest possible amount of attention; inform without
  overburdening; move between the periphery and the centre of attention;
  keep working when parts fail. — For us: the Dell unreachable is a normal
  day, and the phone alone is the whole system.

## The principles, for Jarvis

1. **One focus.** The screen leads with the one thing that matters now, large;
   everything else is small, at the edge, or a gesture away. No dashboards.
2. **The ring is Jarvis.** A single ring at the centre is both the countdown
   (to leave, to start, to the end of the day) and Jarvis's state: dim and
   steady when all is well, pulsing amber when something is owed, hot orange
   when it is urgent. Colour and motion mean something or they do not happen.
3. **Periphery earns the centre.** Battery, watch, place, money and the Dell
   link live as small readouts at the edge; one that needs him grows into a
   line under the ring, then shrinks back when handled.
4. **Hunches, one at a time.** What Jarvis noticed (a held nudge, "charge before
   you go", "past your usual time") is one line with its reason — never a
   stack of cards.
5. **Needs you, in one place.** Everything that waits on his decision —
   timetable changes read off the groups, an event to add, a place to name, a
   setting that is off — is one counter that opens one queue. Muse's rule:
   ping only for approval or input.
6. **Say it like JARVIS.** Fact, then consequence, in a breath: "Leave 15:40 —
   17 min to SRP B01A." Numbers are exact, sources are named on tap, nothing
   is claimed that was not measured.
7. **Phone, wrist, shade, widget: one voice.** No suit, so the HUD is spread
   across what he has: the home screen, the watch face and buttons, the
   notification line and the widget — all from the same context, never a
   second calculation.
8. **Alone is normal.** Every surface draws from the phone's own copy of the
   day; the Dell adds and records, it is never waited on.
9. **Exists without being noticed.** The best day is one where he only saw
   the ring change colour twice and was never late.

## The v7 layout (home screen)

```
 14:32 TUE 06 OCT            ▮72% ⌚♥71 ⌂HOSTEL ◉DELL     ← status rail (periphery)

                ╭───────────────╮
             ╭──│   COSC 464    │──╮                    ← the core ring: the lead,
             │  │    16:00      │  │                       its countdown, Jarvis's state
             │  │  leave 15:40  │  │
             ╰──│  ───  68 min  │──╯
                ╰───────────────╯
          SRP B01A · usually you leave 15:43             ← one line of consequence
        [ I'M GOING ]        [ NOT NOW ]                 ← only when an alert speaks

  ▸ Charge before you go — 60% won't last to 20:00      ← a hunch (one)
  ◆ NEEDS YOU · 2                                        ← approvals, one queue

  TODAY ─────────────────────────────────
   16:00  COSC 464        SRP B01A     leave 15:40
   17:00  Gym — Push      8 exercises
   19:45  Revision        when you usually revise
   + 2 more · Tomorrow ›

  ▣ Watch  ▣ Place  ▣ Money                             ← signals, a tap deep
  ─────────────────────────────────────────
  [dock: 5 apps · ⋯]
  [ Tell Jarvis…                                    ]   ← the one input
```

## v8 — the launcher (2026-09-25)

Brian, with screenshots of his home: *"borrow some inspiration from the One UI
launcher and apple launcher, i.e the drawer like using gestures for movement,
and not making the keyboard block everything when I get into the app drawer …
the launcher currently just feels like an app plastered on the home screen …
horizontal app drawer … take a lot more than that to make our launcher top
tier."*

He was right about why. v7 drew the whole HUD, 80% opaque, over the
wallpaper, with a text field fixed at the bottom and a drawer that opened with
the keyboard up: an app, not a home. v8 keeps every piece of Jarvis and
changes where they sit.

### What One UI and iOS teach

- **Home is the wallpaper.** Both keep the picture and put a few things on it:
  a clock, a widget, a row of apps, the dock. Text keeps a soft shadow so it
  reads on any picture.
- **Everything is a gesture from anywhere.** One UI: up for the drawer, down
  for the shade, hold the wallpaper for edit mode. iOS: right for Today View,
  hold an icon for its quick actions. The finger drives the motion, and the
  motion follows the finger.
- **One UI's drawer is pages side to side**, a dot per page, sorted A–Z or
  custom. One UI 7 moved its search bar to the bottom for one hand.
- **Apple's Siri Suggestions and App Library** put the apps you open at this
  time, in this place, in front of you without being asked.
- **Launchers are the phone's.** Icons carry their notification counts, apps
  open out of their icon, and a new app appears the moment it installs.

### The v8 home

```
 15:22                               ♥71 60% ● DELL        ← HOME (Home lands here)
 TUE 06 OCT · HOSTEL · GETTING READY              ⚙          time → alarms, day → calendar

                ╭───────────────╮
                │   COSC 464    │                           ← the ring, sized to the page
                │ 18 min to leave│                             (tap: the whole day)
                ╰───────────────╯
      Leave by 15:40 — 17 min to SRP B01A
      [ I'M GOING ]      [ SKIP ]
  ◆ NEEDS YOU · 2              a decision, a setting        ← one line (tap: JARVIS, opened)

  FOR NOW ─────────────────────────                         ← apps for this hour, here
  [Classroom] [Docs] [Drive] [Spotify] [Notes]
                    ▬ ▬▬▬                                   ← two pages: JARVIS · HOME
  ( Phone  Messages  WhatsApp³  Camera  Chrome  ⠿ )         ← the dock, badges
  ( › Search apps, or tell Jarvis              )            ← opens the drawer's search
```

Swipe right from HOME and the JARVIS page is the v7 HUD, whole: the rail, the
ring, hunches, NEEDS YOU, TODAY, the signals, HEARD, the week. The wallpaper
steps back behind it, since that page is for reading. Principle 1 holds more
strictly than before: HOME leads with one thing, and everything else is one
gesture away.

| Gesture | Does |
|---|---|
| Swipe up anywhere on HOME, or on the dock | The drawer, following the finger; let go past 30% (or flick) and it opens |
| Swipe down on HOME | The notification shade (`EXPAND_STATUS_BAR`, a normal permission), or the search if he picks that |
| Swipe right / left | JARVIS ↔ HOME; the wallpaper slides with them |
| Tap the ring / NEEDS YOU | The JARVIS page (with NEEDS YOU open) |
| Hold an app | Its own shortcuts (Android lets only the home app read them), pin, hide, info, uninstall |
| Hold the wallpaper | HOME options: wallpaper, Jarvis settings, the way back to the phone's own launcher, drawer order, what swipe down does, FOR NOW on/off |
| Home button | Closes what is open; pressed while home, back to HOME |
| Back | Clears the search, closes the drawer, returns to HOME, never leaves home |

**The drawer** is One UI's: a grid of pages (five across, as many rows as
fit), a dash per page, and his order, by use (the default) or A–Z. The search
is at the bottom, where the thumb already is. The keyboard never comes up
unless he taps it. Results sit on the field, the one Enter opens is ringed, a
typo still finds the app ("whatsap"), and with no app of that name, the web
and the Play Store. What he types is also a line for Jarvis. The row above
the field says what Enter would do (`REMINDER · 17:00 · “call mum”`,
`TIMER · 20 min`) through the capture parser and the closed command list,
which are the same two ways in as before, with no new one. Swipe down anywhere
puts the drawer away.

**FOR NOW** is Siri Suggestions without a model (substrate rule 20): each
time an app came to the front in the last three weeks, it votes for itself.
The vote is weighted by nearness to this time of day, the same kind of day,
the same place, and a week's half-life, and an app needs about two such opens
to show. It is read on demand from usage access and never stored.

### Not in this pass, and why

- **Widgets from other apps** (an `AppWidgetHost`): the biggest remaining
  gap with One UI. It is safe to add, but it needs a device to get the bind
  and resize flows right. It is next, if he wants it.
- **Folders, drag-and-drop to the dock, icon packs**: the dock takes pins
  from the long-press menu, and the drawer orders itself by use, which
  covers most of what folders are for.
- **Double-tap to lock**: a third-party launcher can only do it with a
  device-admin grant or an accessibility service. The accessibility route
  is rejected permanently (ADR 0007), and device admin is a heavy grant for
  one gesture.
- **Replacing the lock screen**: Android lets no app do this.

### Sources (v8)

- One UI 7's drawer search at the bottom: [Neowin](https://www.neowin.net/news/leaked-one-ui-7-app-drawer-shows-a-new-bottom-search-bar/); [Android Police — hidden One UI 7 features](https://www.androidpolice.com/hidden-one-ui-7-features-you-probably-missed/); [Samsung Community on search placement](https://us.community.samsung.com/t5/Suggestions/The-search-results-in-the-app-drawer-require-repositioning/td-p/3092184)
- Siri Suggestions and the App Library: [Apple — Siri Suggestions on iPhone](https://support.apple.com/guide/iphone/about-siri-suggestions-iph6f94af287/ios); [iDownloadBlog — the App Library's suggested apps](https://www.idownloadblog.com/2020/07/30/recently-installed-iphone-apps-siri-suggested-apps-app-library-tutorial/)
- Swipe down for the shade on Android homes: [Android Police — Samsung's launcher adds it](https://www.androidpolice.com/2017/08/31/samsungs-touchwiz-home-launcher-adds-swipe-gesture-open-notifications-panel/); `EXPAND_STATUS_BAR` is `protectionLevel="normal"` in AOSP's `core/res/AndroidManifest.xml`, and `StatusBarManagerService.expandNotificationsPanel()` checks only that permission.

## Palette (techy orange)

| Token | Hex | Means |
|---|---|---|
| Accent | `#FF7A1A` | *you, now*: the lead, the ring, the button that does it |
| AccentHot | `#FFA24D` | highlight, the ring's bright edge |
| AccentDeep | `#B34700` | pressed, deep fills |
| Signal (Ok) | `#35E0D0` | linked / fine — cyan, the workshop's holograms, orange's complement |
| Warn | `#FFC04D` | watch it |
| Danger | `#FF4530` | over, urgent |
| Background | `#070605` | warm black; the wallpaper shows through as the launcher |
| Surfaces | `#0F0C0A` `#16120F` `#1F1915` | warm-tinted panels |
| Text | `#F5EEE7` / `#ABA197` / `#71685F` | ink, muted, faint |

Type stays the phone's own face for words and monospace for anything
measured (times, counts, telemetry).

## Not in this pass

Voice, a model, the P4 (`docs/TESLA_P4.md`) — the design leaves room: the
ring is where a spoken answer would show its state, the command bar is where a
model's closed commands (`capture/Commands`) already arrive.

## Sources

- JARVIS HUD: [The Next Web — Jayse Hansen on the Avengers UI and Iron Man's HUD](https://thenextweb.com/news/jayse-hansen-on-creating-tools-the-avengers-use-to-fight-evil-touch-interfaces-and-project-glass); [HUDS+GUIS — Design of The Avengers](https://www.hudsandguis.com/home/2013/05/15/the-avengers); [Sci-fi Interfaces — Iron Man HUD: a breakdown](https://scifiinterfaces.com/2015/07/01/iron-man-hud-a-breakdown/); [Creative Bloq — the Cinema 4D secrets of Iron Man's interface](https://www.creativebloq.com/3d/cinema-4d-secrets-iron-mans-interface-61515419); [Jayse Hansen — Avengers Iron Man Mark VII HUD](https://jayse.tv/avengers/)
- JARVIS character: [Marvel Movies wiki — J.A.R.V.I.S.](https://marvel-movies.fandom.com/wiki/Just_A_Rather_Very_Intelligent_System); [Screen Rant — Favreau's pitch to Paul Bettany](https://screenrant.com/mcu-jarvis-paul-bettany-jon-favreau-pitch/)
- Alexa: [Amazon — ambient intelligence](https://www.aboutamazon.com/news/devices/amazon-is-making-your-life-easier-through-ambient-intelligence); [Amazon Science — Alexa's head scientist on ambient AI](https://www.amazon.science/blog/alexas-head-scientist-on-conversational-exploration-ambient-ai); [Amazon Science — the science behind Hunches](https://www.amazon.science/blog/the-science-behind-hunches-deep-device-embeddings); [Amazon — the Echo Show experience with Alexa+](https://www.aboutamazon.com/news/devices/getting-started-echo-show-8-11-alexa-plus-features)
- Muse: [Bloomberg — Meta debuts Muse](https://www.bloomberg.com/news/articles/2026-09-08/meta-announces-muse-ai-agent-for-personal-tasks-and-organization); [PBS News — Meta launches Muse](https://www.pbs.org/newshour/nation/meta-launches-personal-ai-agent-muse-to-help-with-everyday-tasks); [CNN — putting Muse to the test](https://www.cnn.com/2026/09/23/tech/meta-muse-ai-agent); [MindStudio — what Muse actually does](https://www.mindstudio.ai/blog/meta-muse-ai-agent)
- Calm technology: [Amber Case — Principles of Calm Technology](https://caseorganic.com/post/principles-of-calm-technology/); [Calm Tech Institute — principles](https://www.calmtech.institute/calm-tech-principles)
- Agentive design: [Christopher Noessel — Designing Agentive Technology (interview)](https://www.stc.org/intercom/2018/02/in-a-world-enabled-by-artificial-intelligence-technical-content-should-become-agentive-not-remain-assistive-an-interview-with-christopher-noessel/)
