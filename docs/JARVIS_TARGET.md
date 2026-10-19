# The JARVIS target (2026-09-22, rescored 2026-09-28)

Brian's north star is Tony Stark's JARVIS: an assistant that anticipates,
adapts, reports, and runs quietly in the background of a life. We have no
LLM yet (it waits on the Tesla P4), so **Claude is the reasoning layer at
each check** and the phone is the deterministic body. This maps what
fictional JARVIS does to what this project does, how close we are, and what
closes each gap — so "make it more like JARVIS" has a scoreboard.

Percentages are honest and deliberately harsh: 100% would mean the film's
version, voice and all.

| JARVIS trait | What it means | Ours today (2026-09-28) | ~% | What closes the gap |
|---|---|---|---|---|
| **Knows the schedule** | Never lets Tony miss a thing; knows where he must be | Timetable, class states, leave-by from his own travel, his week's blocks (church, Rotaract, the gym's hours), calendars, errands by place and window. Changes read from WhatsApp with their range, room and who said it. | **75%** | Held at 75 until the phone proves the 28 Sep fixes: that day showed how one misread listing breaks the whole schedule. |
| **Anticipates** | Acts before being asked, from patterns | Heads-ups moved by his departure habit. Attendance, arrival, next place and next activity are forecast and judged. The revision gap before a CAT. Proposals from his real arrivals. | **50%** | Act on the forecasts once the ledger shows they are right (calibration, not hope) |
| **Adapts / learns** | Remembers, adjusts to how Tony actually is | Rhythm, gym, revision and weekly blocks all propose changes, each with its reason and samples. What lands is learned per kind. | **55%** | More values learned the same way. Weight recent weeks. |
| **Reports** | "Sir, you have three meetings and the board called" | Morning brief (spoken). COSTS: what sleep, classes, gym, revision and the phone are costing, each line with its basis. The Sunday review. WHY: what he thought, said, held, predicted, changed. | **70%** | Tomorrow's prep at night; a spoken status on request that covers the week |
| **Manages resources** | Power, money, systems | M-Pesa ledger, budgets, runway, Fuliza as a deadline, battery and charge care, "charge before you go" | **70%** | Judge the runway forecast (see `HARDENING_AUDIT.md`) |
| **Triage & comms** | Screens what matters, drafts replies | Messages read by rules into consequences: relevance, how sure, how soon, what it replaces, who said it. Read against the chat's earlier messages. Duplicates and restatements go quiet. | **50%** | Drafted replies and free-form understanding: the model's job, through the seam |
| **Always present** | Suit, house, car, phone | The launcher *is* his home screen. The lock picture, the watch face as the week, the wrist buzz in class, spoken alerts in his earbuds. | **45%** | The watch as a real control surface; voice input (v4) |
| **Runs itself** | No babysitting | Offline-first; a watchdog that detects, tries a bounded number of times, verifies, and only then says "fixed" | **70%** | Proven on the phone over weeks, not in CI |
| **Relationship** | Dry wit, address, trust | Terse, honest copy; "why" on everything; a spoken voice from fixed templates | **40%** | Language that fits the moment: the model, once it lands |

**Rough overall: ~55% of a deterministic JARVIS, and 0% of it proven on the phone yet** (see
`PHONE_SMOKE_TEST.md`). What is left above that is mostly language and judgement, which is
what the model buys.

## Product vision: Skye Shell → Skye System Experience

**North star:** make Skye feel like a coherent, personal phone experience—not merely an assistant app—while keeping Android's openness and the offline-first design. Learn from Apple's responsiveness and polish without copying iOS or pretending Skye can reproduce Apple's hardware/software integration.

Build and prove the product in stages. **Level 1 comes first; Level 2 only follows after Level 1 is dependable. A custom OS is explicitly out of scope for now.**

### Level 1 — Skye Shell (first milestone)

A fast, personal launcher and home experience on the existing TECNO Spark 10 Pro, built on the installed Android system.

- **90 Hz-aware motion:** verify the phone is actually running at 90 Hz; design interaction and animation work around the approximately 11.1 ms frame budget, and measure missed frames instead of assuming the refresh rate guarantees smoothness.
- **Immediate feedback:** taps, navigation, opening the launcher, search and safe local actions should respond without waiting for model inference, the network or the Dell.
- **Keep the UI independent:** no heavy work on Android's main thread; avoid unnecessary recomposition/redraws, blocking I/O and model calls in the interaction path.
- **Progressive intelligence:** acknowledge first, carry out safe deterministic actions through existing guarded pathways, then provide deeper reasoning when it is ready. Never claim an action succeeded before confirmation.
- **Offline-first by design:** urgent essentials continue working with the Dell off and without internet or Tailscale. The Dell remains an optional background reasoner, never a dependency for basic responsiveness.
- **Personal, not an iOS clone:** preserve Skye's techy orange identity and functional-first design; explore custom layouts, widgets, contextual surfaces and user-led personalization.
- **Safe and reversible:** stay on the phone's existing Android installation; no root, firmware flashing or custom-ROM experiment as part of this milestone.

### Level 2 — Skye System Experience

Extend the coherent Skye experience through Android-supported integration points as device APIs and permissions allow:

- connected home/launcher experience, widgets, shortcuts, notifications and relevant default-app or assistant roles;
- consistent interaction patterns and immediate feedback across the surfaces Skye can legitimately control;
- explicit permission boundaries and transparent explanations for integrations;
- graceful degradation when an integration, background process or optional service is unavailable.

The lock screen, notification shade and other protected system surfaces remain controlled by Android unless supported APIs or system-level access genuinely allow otherwise. Do not promise control that a normal app or launcher does not have.

### Performance proof before expansion

On the real TECNO, with the Dell off and the phone offline where relevant, repeatedly measure launcher cold/warm start, tap-to-feedback, navigation, scrolling/frame pacing, safe local-action completion, memory use, battery impact and behaviour after hours of uptime. Record results and regressions; do not call it “Apple-level” based on a visual impression alone.

**Gate:** stabilize and test Level 1 before pursuing Level 2. Preserve the user's school priorities; this is a staged product direction, not permission to let an endless launcher rewrite displace school or essential reliability work.

**Not now:** building an operating system from AOSP, flashing a ROM, rooting the daily phone, or replacing the deterministic core with an LLM. Revisit a custom Android distribution only after the launcher/system-experience direction proves useful, the device/build requirements are understood, and a safe test device and recovery path exist.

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

## Two pipelines, and where the model goes

```text
SENSORS → LOCAL STORAGE → JARVIS CONTEXT → PREDICTION → RELEVANCE → ATTENTION POLICY
  → INTERVENTION → SURFACE → USER OUTCOME → LEARNING          deterministic, always on

LLM → REASONING → TOOL SELECTION → PROPOSAL / ACTION → DETERMINISTIC EXECUTOR
                                                              optional, replaceable
```

The deterministic engines stay. JARVIS never lets a model near scheduling, alarms, money,
permissions or the event store. The model plugs into the seam built for it
(`android/.../reasoning/`, see `architecture.md`):
- it reads the context only through the privacy boundary;
- it answers only in the closed decision contract;
- it acts only through the executor, which holds the tiers, the Rule of Two, confirmation and
  the audit.

It is a **replaceable reasoning layer**. Swap it, or take it out, and the spine does not
change.

## The FIFA point (2026-09-28)

Brian: "FIFA's AI doesn't have an LLM and it works perfectly." That is right, and it is the
shape Jarvis already has. Game AI is:
- state machines (a player is attacking, defending, recovering);
- **utility scoring** (every option is scored on a few weighted factors, and the best one is
  taken);
- tuned against outcomes.

Jarvis's equivalents:
- the class state machine;
- the planner's six weighted components;
- the consequence ladder (relevance × horizon → urgency);
- one interrupt policy;
- forecasts judged against what happened.

The lesson to keep from games is that the game AI only reads its own world state and never
guesses at it. For Jarvis, the equivalent is the timetable, the phone's signals and his log,
never an assumption about his life.
