# The JARVIS target (2026-09-22)

Brian's north star is Tony Stark's JARVIS: an assistant that anticipates,
adapts, reports, and runs quietly in the background of a life. We have no
LLM yet (it waits on the Tesla P4), so **Claude is the reasoning layer at
each check** and the phone is the deterministic body. This maps what
fictional JARVIS does to what this project does, how close we are, and what
closes each gap — so "make it more like JARVIS" has a scoreboard.

Percentages are honest and deliberately harsh: 100% would mean the film's
version, voice and all.

| JARVIS trait | What it means | Ours today | ~% | What closes the gap |
|---|---|---|---|---|
| **Knows the schedule** | Never lets Tony miss a thing; knows where he must be | Real timetable, class states (prepare/leave/late/in-class), leave-by from his own travel medians, morning brief | **75%** | learned per-class prep time; exam calendar |
| **Anticipates** | Acts before being asked, from patterns | Interventions fire on rules; rhythm engine now proposes plan changes from observed wake/sleep | **45%** | predict skips before they happen; suggest the free hour for the CAT due soonest |
| **Adapts / learns** | Remembers, adjusts to how Tony actually is | Self-adjusting workout (carries missed days); rhythm proposals move wake/bedtime with the reason; event store feeds it | **50%** | adapt gym window, revision length, meal times the same way; weight recent weeks |
| **Reports** | "Sir, you have three meetings and the board called" | Morning brief; evening day-tally line; the one screen answers what-now | **65%** | a proper end-of-day review with tomorrow's prep |
| **Manages resources** | Power, money, systems | M-Pesa ledger, budget bands + warnings, battery/charge care | **70%** | spend forecasting to month-end; "you can afford X" |
| **Triage & comms** | Screens what matters, drafts replies | Reads class-change messages → schedule proposals (Accept/Ignore); important-message surfacing | **40%** | draft replies; more message intents (fees, results) |
| **Always present** | Suit, house, car, phone | One phone screen + notifications + real alarm clock; the Oraimo Max 5 now a **sensor node** — its sleep/steps/HR read through Health Connect, real sleep driving the rhythm | **40%** | the watch as a control surface (push + buttons); voice (v4) |
| **Runs itself** | No babysitting | Offline-first, on-device decisions, exact-alarm ticks, near-zero setup | **70%** | fewer permissions; self-healing background work on Tecno |
| **Relationship** | Dry wit, address, trust | Terse honest copy, "know why" everywhere; nothing assumed | **35%** | a voice and a consistent address once the LLM lands |

**Rough overall: ~50% of a deterministic JARVIS**, which is the ceiling
before the P4 — the last stretch (true anticipation, natural language,
voice, presence everywhere) is what the model and the watch buy.

## The rule underneath all of it

Nothing is fixed; life is unpredictable — so every routine value is
**adjustable**, and every adjustment **names its reason** and the data
behind it. Jarvis proposes, Brian taps, the plan moves. Three sources
only: the timetable (fact), what he states once, what the phone observes.
No assumed lifestyle (see `no-lifestyle-assumptions` in memory).

## Data the body collects (for the brain to adjust on)

Already flowing: class outcomes (made/missed/skipped), gym sessions
(done/skipped/partial, per exercise), place log + trips, screen on/off
(→ observed wake/sleep), charging, M-Pesa ledger, reminder lifecycle,
every intervention and his answer. All in the Room event store, synced to
the Dell.

Now also flowing: the watch's real **sleep, steps and heart rate**, read from
Health Connect (oraimo health writes them there) — real sleep replaces the
screen-log proxy in the rhythm engine. Owed still: meal times (hard to sense —
likely stated), per-class prep time from prepare→travelling, revision actually
done (from place=library + screen).

## When the P4 arrives

The deterministic engines stay — they own scheduling, alarms, money,
permissions, the event store (JARVIS never lets a model near those). The
model plugs into `JarvisContext.toJson()` (already the boundary) to do what
rules can't: natural language, judgement calls, drafting, and voice. The
body is built so the brain can be swapped in without touching the spine.
