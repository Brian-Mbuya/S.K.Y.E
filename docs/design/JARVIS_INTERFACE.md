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
