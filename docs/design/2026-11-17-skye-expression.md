# Skye's expression without voice (2026-11-17)

Brian: leave voice out (robotic), but give Skye a proper way to express herself. This is the UI/UX analysis and
the design that follows. Source: on-device screenshots of builds 626–636 (HOME 13 Nov 17:27, TODAY 13 Nov 17:28,
TASKS 12 Nov 21:48) and the code on `integration-2026-11-12`.

## What she does today

On one HOME screen she speaks in four places, four styles, with no shared rules:

| Where | Looks like | Problem |
|---|---|---|
| `SKYE` teal line (coach) | "Sleep earlier: last night you were asleep at 02:34, only …" `+2 ›` | A nag, cut off mid-sentence; three more hidden behind `+2` |
| `Noticed:` grey line | "Over this week's budget by KSh 2,528" | No evidence, no action, and likely wrong (transfers counted as spending) |
| `TASKS` line | "Angie — open the chau proj…" `6 ›` | A message fragment as a title |
| `NEWS` line | "UNICEF Internship 2026 in…" `+5 ›` | Fine as a feed, but it competes with her voice |

On TASKS the Comms Line reads "Done: See COSC 434 GR…" (a receipt, cut off) and the cards show her reading
without her judgement: "It may be work to do; it was post…", "See COSC 434 GRO" (a group name treated as a person).
NEXT puts "Supper" in the hero ring: a routine gets the most important pixel on the phone.

Result: she has no single identity. A line is "Skye" only if it says SKYE in teal. The rest is the app. She
nags but never says what she did, never shows she is thinking, and never says she's unsure in a way you can see.

## Principles

1. **One voice, one mark.** Everything she says is one component (`SkyeSays`) with one mark (the diamond). No
   other line on any page speaks in her name.
2. **First person, specific, short.** "I moved revision to 16:00: COSC 428 is cancelled." Not "Consider…".
   One sentence. Numbers and times, never adjectives. Never cut off: the sentence is written to fit.
3. **Show, then tell.** Most of her expression is what she does: alarms set, items moved, duplicates merged,
   each shown as a receipt with Undo. Jarvis's best line is "I've taken the liberty."
4. **Visible state.** The diamond is her face: you can read her state without words.
5. **Honest certainty.** Sure, likely and guessing look different everywhere: solid, half and hollow marks.
6. **Silence is expression.** When nothing matters she says nothing, and the mark sits calm. An empty line is a
   good day, not a broken page.

## The pieces

### 1. The mark (her face)
The orange diamond already on the Comms Line, used everywhere she speaks, with five states:

| State | Look | When |
|---|---|---|
| Calm | solid, still | nothing needs him |
| Thinking | slow 2 s breathe | P4 or model working on something he asked |
| Needs you | brighter, one pulse on arrival | a decision only he can make |
| Did something | teal, one tick sweep | she acted (alarm set, item moved) |
| Unsure | hollow outline | she is guessing and says so |

One mark per screen glows, at most (spec §2). No loops except Thinking, which stops when the work stops.

### 2. `SkyeSays` (one line, one sheet)
- HOME gets exactly one Skye slot under NEXT, replacing the SKYE coach line and "Noticed:". It shows the single
  highest-scoring thing she wants to say (from the voice gate), as one full sentence and at most two answers.
- Tap: a sheet with *why* (one line), *evidence* chips (MSG 09:12, M-PESA 569, WATCH 25%), *certainty*, and
  *what I'll do if you don't answer*.
- The Comms Lines on TASKS, MONEY and BODY use the same component in their compact form.

### 3. Receipts ("I did")
A short list, newest first, reachable from the mark: "Set a 05:30 alarm for DevFest · Undo",
"Merged two COSC 434 CAT rows · Undo", "Marked Virtual Debate done (you were in it) · Not right".
Shown once as a "Did something" pulse, never pushed. This is how she proves she's working without nagging.

### 4. Her day in three sentences
The morning brief and the evening look at tomorrow are written as a note from her, three sentences max:
what matters, what she's already done about it, the one thing she needs from him.

### 5. Feel (haptics)
Three vibration patterns, each with one meaning: *leave now* (two long), *heads-up* (one short),
*done for you* (one soft tick). No sound by default. Lets him know which kind it is without looking.

### 6. Her words, in his language
Short Sheng and Swahili where he uses them himself (she reads his chats), never forced. Off by default until
there are enough lines from him to learn from.

## What changes on screen

- HOME: clock, NEXT (a commitment, never a routine like Supper unless nothing else is left today), one
  `SkyeSays` line, TASKS and NEWS lines unchanged. "Good evening, Brian" goes; her line replaces it when she
  has something, or nothing shows.
- Task cards: her judgement, not her reading: "From Angie's chat · probably a task · Right? / Not a task"
  instead of "It may be work to do; it was post…". Titles are written by her: verb + object + who.
- Comms Line: the receipt "Done: See COSC 434 GR…" becomes a receipt in the list; the line keeps advice only.

## Order of build
1. `SkyeMark` + `SkyeSays` components and the one HOME slot, fed by the existing recommendations (no new
   brains). 2. Receipts list from what she already does (alarms, merges, auto-done). 3. Task card judgement +
   one-tap verdicts (these are also the labels for training). 4. Haptic patterns. 5. Three-sentence brief.
