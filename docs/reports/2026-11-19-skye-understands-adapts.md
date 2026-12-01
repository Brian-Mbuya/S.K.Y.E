# 2026-11-19 — Skye understands the bar, reads what she missed, and bends the day

Brian (19 Nov, 4th time asking): Skye missed three messages, asked him to revise at midnight, kept pushing "revise X" while he
sat at home ignoring the plan, "I want to watch a movie" became a task, and "gym" became a task. Branch
`claude/skye-understands-adapts`, stacked on PR #45 (`claude/day-plan-gym`, what build 691 runs).

## Status, precisely

| Change | Unit-tested | On the phone |
|---|---|---|
| Message fixes (3 cases) | yes, JVM, run locally with kotlinc 2.2.21 + JUnit (7/7), plus the existing CorpusFixes/HardMessages/MessageReader suites (31/31) | **no** |
| No work after 22:30 | DayPlanTest updated; CI | **no** |
| Adapt (ease off, offer a film) | AdaptTest 5/5 locally | **no** |
| Bar head (doing / film / question / other) | BarHeadTest 5/5 locally; 25/25 on lines not in its seed | **no** |
| Film on demand | compile only (CI) | **no** |

Android-only code (CaptureViewModel, DayTick wiring, FilmBook) is checked by CI only: the cloud container cannot reach Google Maven.
Nothing here counts as done until it is driven on the phone.

## 1. Why each message was missed (replayed through the real reader code)

1. **COSC 428 group practical assignment, EB1/CS/23.** `MessageIntake.handleLine` ran the class-post reader only
   `if (slots.isNotEmpty() || courses.isNotEmpty())`. The timetable was taken off the phone on 11-03, so every class post since
   skipped `MessageIntel.read` entirely. With the reader run, the post is `COSC 428 — assignment` (task). Fix: always read; when
   the phone has no units, a code in a course's shape (`Cosc 428`) is the unit as said.
2. **Forwarded Google Meet card, "Saif's group 4th…".** No clock in it, and the rules treat a bare link as "remembered for the
   next message", so nothing. Fix: a link *with invitation words* ("join the meeting", "click this link", "enter this code") and
   no clock is a call starting now: it rings at once with the link, held open 30 min so a late read still rings.
3. **Stacy: "…kesho 5:30am?" (his) → "Yeah. If it dont rain we will run" (hers).** Her line has no time; the time is only in his
   own line. The deterministic reader (`ChatRead.plan`) looks at one line; the whole-chat reader (`ChatPlans`) needs the Dell or
   Gemma (60 s cap) and neither produced it. Fix: `ChatRead.agreedInChat` — a clock from one side, a yes from the other after it,
   the day word ("kesho"), what they will do ("run"), and the condition ("if it doesn't rain") → card "Run with Stacy · tomorrow
   05:30 · if it doesn't rain". It needs his own lines, which only reach Skye through the Accessibility service (HandsService);
   without them there is no clock and nothing is made up (tested).

## 2. Revise at midnight

Two places let work run past bedtime because the phone's routine still stores bedtime 02:30 (his target since 11-03 is 23:00):
`ContextEngine` moved a missed routine revision block up to **23:59** whenever wind-down fell after midnight, and
`DayPlan.dayEnd` ended the day at that late wind-down. Now both stop at `DayPlan.LATEST_END` = 22:30, and between 00:00 and 05:00
the day has no room at all.

## 3. Adapting to the day he is having (`brain/Adapt`)

Read once a day on the worker tick: slots let pass today, home ≥ 3 h, what he told Skye (resting / gaming / unwell / studying),
a short night, the hour. When the plan is not his day: work that can wait moves to tomorrow (same path as his Undo: off today,
ring removed, never deleted); work due within 24 h stays, with when; in the evening (17–21, nothing due within 12 h) a film from
his list is offered. One first-person line in "What I changed today".

## 4–5. The bar

`ai/BarHead`: a learned classifier on the phone (the hashed n-gram softmax of `StudentHead`), ~0.2 s to train, instant to read,
over doing / film / question / other, and for "doing" which kind (gym, gaming, resting, studying, unwell, chores, out). Trained
on a seed of synthetic lines plus his Undo corrections (his count three times). Acts only at ≥ 0.6 sure and never on a line with
a day or a clock (that's a plan: Gemma and the exact-time code read it). Gemma's bar reading also learned `doing` and `film`,
and when Gemma reads a film request it teaches the head.

- **film** → `FilmBook.onDemandAnswer`: top 3 picks for his mood (said in the line, e.g. "wreck me", "I'm down") and the time left
  before 23:00, at any hour; the picks wait on HOME to tap, which starts the film and later asks how it was.
- **doing** → event log `SaidDoing` (what, where, hour); gym starts today's session; the rest become his "why are you home"
  answer, which holds offers, feeds Adapt, and (twice at the same time of the same kind of day) becomes his habit in `Learner`.
- Undo on either: saved as a task instead, and the head learns the line.

## Not done / honest gaps

- Not on the phone. Needs a build + install, then: type "gym", "I want to watch a movie", "cooking"; watch a class post land.
- His own WhatsApp lines are only seen with Skye's Accessibility service on; check it is on.
- The film list comes from the Dell: with Tailscale off on the phone the answer says so instead of picking.
- The planner still decides by code, not the model: the 4B models are good at reading language, not at scheduling.
