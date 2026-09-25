# Making Jarvis run your life well — recommendations (2026-09-25)

Brian asked for "recommendations to actually help him optimize my life
accurately and to the fullest". Jarvis learns only from what it can observe,
so most of the value is in giving it good signals and then letting it be
quiet. Ranked by payoff per minute.

## 1. Switch these on (ten minutes, once)

| Do this | Why it pays |
|---|---|
| **Keep Jarvis as the home app and unrestricted** (Settings → Apps → Default apps → Home; battery → Unrestricted) | Every alarm, departure alert and watch update depends on the process staying alive on a Tecno. The watchdog now says when either slips. |
| **Allow calendars** (NEEDS YOU) and put non-class things in Google Calendar | Meetings, club events and exam sittings become commitments: planned around, shown on every surface, never uploaded. |
| **Allow usage access and keep location on** | Study time (revision "seen"), the app in front (attention) and Wi-Fi place names all need them. SYSTEMS tells you when one goes off. |
| **Name your places once** as NEEDS YOU asks (Hostel, Campus, Library, Gym, Home) | Travel times, departures, "leave by" and "phone left behind" all rest on named places. |
| **Wear the watch at night for two weeks**, with oraimo health syncing to Health Connect | Real nights make sleep ↔ gym, sleep ↔ lateness and spend ↔ sleep *associations* possible — they need 14 shared days to speak. |
| **Set the routine honestly** (wake target, sleep hours, gym days and time, revision minutes, wind-down) and **budgets that match reality** | The planner and the money bands can only be as right as what they are given. Wrong targets teach Jarvis to be ignored. |

## 2. Habits Jarvis can hold up for you

- **Answer the alerts** ("I'm going", "Skip", "Not now"), don't just swipe
  them away. Every answer and what you did next is how Jarvis learns *when*
  to speak — its landing rate by hour and by what you're doing. Use "stop
  this" for what you truly never want; it holds for 30 days.
- **Charge at wind-down.** The overnight nudge and "charge before you go" are
  there so the phone is never the reason you miss something.
- **Revise when you actually revise.** After five judged days Jarvis moves the
  revision block to your real window. Studying in study apps or at the
  library is enough — you don't have to tell it.
- **Leave when the ring says.** Your departure habit is measured from when you
  start walking; if you're usually late for a unit, the heads-up comes
  earlier for it. Being on time is the fastest way to make the alerts
  quieter.
- **Read LAST WEEK on Sunday evening** (home, from 16:00; Settings → WEEK any
  day), then LEARNED. Planned against done, what moved, what is coming, and
  your habits with their sample sizes — a two-minute read that closes the loop.

## 3. What to build next (my ranking)

1. **A device run, then a week of real logs.** Everything since 2026-09-24
   passes the JVM suite and CI's build, but none of it has been watched on
   the phone. A week of logs will settle the FEE1 step layout, show whether
   the attention thresholds are right, and turn the learners on.
2. **Room migrations — ground laid (2026-09-25).** An update no longer wipes
   what the phone learned: schemas are kept, and CI refuses a schema bump
   without its migration. What migrations now unblock: a task's created and
   due time (per-task completion forecasts) and a durable deferral queue.
3. ~~**A weekly review, Sunday evening**~~ — **built (2026-09-25):** the LAST
   WEEK line on Sunday from 16:00 and Settings → WEEK. Read it; it is the
   review Jarvis *can* do. Its lines only get richer as the logs fill in.
4. **CAT and exam preparation plans** — Muse's "goals into plans". **Half
   built (2026-09-25):** each day's revision already aims at the nearest
   assessment, and Jarvis now says when a CAT is at risk (no revision seen
   before it). Still to do: spread blocks backwards over the days before a CAT
   with the spaced-repetition scheduler the Dell already has (FSRS).
5. ~~**Money forward, not just back**~~ — **built (2026-09-25):** how long what
   you have lasts at your usual day (money detail, and the week ahead when it
   runs out inside it), and Fuliza due dates as deadlines. Next step when there
   is data: flag the day a bill-sized payment usually lands.
6. **The day on the wrist** — the watch protocol has calendar-entry commands;
   verified on the watch with you present, today's classes and events could
   sit in the watch's own calendar, readable with the phone in the bag.
7. **Language, once the P4 is in** (`docs/TESLA_P4.md`) — a local model for words
   only: natural commands mapped onto the closed command list
   (`capture/Commands`), summaries of what the groups said, drafted replies.
   The deterministic core stays the source of truth.
8. **Voice, last** — a watch button to start listening, phone speech-to-text,
   into the same command language. v4, as planned.

## What Jarvis will not do

It won't invent facts about you, claim a cause from an association, send your
calendar or messages anywhere, or nag you for data. If it doesn't know, it
stays quiet. The system is built so the best day is one where you hardly
noticed it and nothing slipped.
