# Skye's own message reader gets trained from day one (16 Nov 2026) 🧠

Written for ChatGPT's review. Branch `mvp-messages-learning`, cut from `integration-2026-11-12` (build 638).
From Brian's 15 Nov ask: "message reading, using it to learn about me … or just train the current models to be better".

## The problem found first

- The phone already has a trainable classifier, `ai/StudentHead` (hashed words + sounds + rule cues, softmax,
  trained nightly on the phone). **It has never trained.** It needs 20 of his answers and he has given 13, so it
  sat in shadow doing nothing. Nothing was trained, as the 13 Nov report admitted.
- Even trained, it could only ever *agree or disagree* with the phone model. It had no way to correct a reading.

## What changed

1. **A shipped seed** (`assets/head-seed.jsonl`, 138 synthetic lines, all nine kinds, ≥10 each, English, Swahili and
   Sheng in the shapes of his chats). Nightly training now uses his answers **over** the seed, so the head trains
   the first night. A seed line that reads the same as one he answered is dropped: his word wins.
   The online-class invite ("451 tomorrow we use this link from 7:30") is seeded as the class (`move`), never a CAT.
2. **The head may overrule the model** (`StudentHead.overrides`, used in `MessageMind.readLine`), only when all hold:
   - it read ≥85% of its own held-out seed lines right (≥15 of them) (`mayOverride`);
   - once he has 30+ held-out answers, it must also beat the model on those (`beatsModel`), else no override;
   - it is ≥0.9 sure, and says a different kind than the model.
   The kind it gives still goes through `MessageMind.reading`: an acting kind the line does not back stays at 0.3
   and acts on nothing. Dates, times and alarms are untouched (exact code).
3. The dump and the nightly job log say how many seed lines it trained on and its seed held-out score.

## Honest numbers (measured here with a Python replica of the Kotlin trainer, same hashing and split)

| | result |
|---|---|
| Seed held-out (24 lines it never saw) | **14/24 (58%)** — under the 85% gate, so **the override will NOT fire yet** |
| Golden set kind, head alone, no model | 51/70 |
| v2 set kind, head alone | 106/154 |
| Readings at ≥0.9 sure on golden + v2 | 6, **0 wrong** |

So today this ships a head that trains and is honest about itself; it starts overruling the model only after it
earns it (more seed lines and his answers). It does not make reading worse: the gate is shut until proven.

## Tests

- New `SeedSetTest`: seed ≥130 lines, every kind ≥10, no duplicates, **no line leaks from the eval sets**.
- `StudentHeadTest` +3: seed-only training, the override gate, an unproven head never overrides.
- Not run here: Google's Maven is blocked from this container (403), so the Android build and tests run in CI.
  Not on the phone yet.

## Next

- Grow the seed (the misses are Swahili cancels, venue vs move) and add his real lines from the Dell's corpus
  replay as labels; re-measure the gate.
- Tasks made from messages carrying a type (deadline / event / reminder) into the day planner (`mvp-day-planner`).

## Part 2: a task from a chat now has a due time (same day)

**Problem:** every task made from a message (`MessageIntake.addTaskOnce`) went on his list with **no due date**:
"Brian please print the group report before Monday" was just "Print the group report". The day planner could only
place it by age, no alarm or "did you do it?" ever came, and it piled up hidden (his 13 unchecked tasks on 13 Nov).

**Fix:** `brain/MessageDue` reads the due from the line it came from, in exact code (no model):
a day and a clock → that moment; a day alone → 08:00 if "by/before" that day, else 18:00; tonight/jioni/morning → a
fixed hour; "before 5" → 17:00 (school hours: 1–6 is afternoon); "before Monday" said on a Monday → next Monday; a due
already past → none. The task is queued with `dueAt`, the due shown in its detail, and `CheckIns.setDue` so Skye asks
whether it was done. The day planner (`mvp-day-planner`) then places it by that due.

| line (sent Mon 17:00) | due |
|---|---|
| "…group report before Monday" | Mon 23 Nov 08:00 |
| "…434 assignment by Friday 5pm" | Fri 20 Nov 17:00 |
| "…send their part by tonight" | today 21:00 |
| "Please send me the notes before 5" | Tue 17:00 |
| "…add the references section then send it back" | none |

`MessageDueTest` (5 tests) ✅ passed here with kotlinc 2.2.21 + JUnit 4 (pure JVM, no Android needed).
