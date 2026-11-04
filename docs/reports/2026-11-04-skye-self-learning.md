# Skye marks her own work and knows Brian in one place, step 1 (2026-11-04)

Written for ChatGPT's review and for Brian. Brian: "improve the message reading, and task forming and task naming feature,
don't do it for Skye, make Skye do it on her own so she can manage when you aren't around ... what has Skye learnt about
me ... use that to improve Skye". This step is Dell only, with no phone update. Task forming and naming is step 2 and has
not started. No chat lines are quoted here, and the corpus stays off the repo.

## What the audit found (27 Oct to 4 Nov)

- 516 message lines were re-read and 257 lessons taught, 151 of them only moving a line from "noise" to "fyi".
- Every teacher confidence was 0.5 or 0.3, so all 257 lessons sat in the lowest tier. Nothing graded the teacher.
- Brian's 12 verdicts (11 "wrong", including all 5 tasks he judged) were in the phone's backup with `sent: false`, and
  `llm.understand.labels` did not exist. **The P4 had never seen one of his answers.**
- Dates posted in the class group (CATs on 9 Nov) reached no deadline. The P4 proposed 2 records in 15 days.
- The talking model saw almost none of what had been learned.

## What changed

- `server/app/learning/selfexam.py` (new), on the reflection tick:
  - `harvest`: verdicts from the backup go into `learned`, the examples every reading is made with. A lesson he
    contradicted is replaced, with a fresh `checked_at`, so the phone's next fetch corrects it. No new data leaves the phone.
  - `sit_exam`: once a day the P4 re-reads the lines he answered, each without its own answer in front of it. It is
    scored per kind and the score is kept in `learning.self_exam`, with a history. `right` counts noise and fyi as one;
    `exact` is the strict number.
  - `ruling` / `may_teach`: with 5 or more readings of a kind, the share right becomes its confidence, and under 60% it
    teaches nothing. Below 5 readings there is no ruling.
- `server/app/learning/teacher.py`: uses the ruling. Moving a line between noise and fyi is no longer a lesson.
- `server/app/learning/portrait.py` (new): claims about him counted by Python from his answers, stated week, day digests
  and events, each with what it rests on, recomputed each time. A place, a sleep figure or a gym pattern needs at least
  3 observations. One exception is the class group's dates, which the P4 reads but Python keeps only if the line itself
  names that day and month. They stay "not confirmed" and do not become assessments.
- `server/app/talk.py`: the claims are added to the facts of every question, from the phone too, and vouched for like
  the rest. `server/app/console/` (`/skye`): panels "What she knows about you" with "That's wrong", and "Her own marks".
- `server/app/scheduling/scheduler.py`: runs the round before the teacher, at the same heat limits.

## Driven on the real data

A side copy with its scheduler off ran the round once against the live database:

- All 12 verdicts were taken. The first exam took 96 s for 12 lines: 4 right word for word. 5 of the 8 misses were only
  between noise and fyi, which is why they now count as one. That makes it 9 of 12 on whether a line matters.
- 4 dates were found in one class group line, including the first CATs on 9 Nov, in 13 s.
- 20 claims and about 1,300 characters of facts.
- Chat on the 4B, all marked checked: "what should I focus on this week?" named COSC 435 and the CATs on Monday (19 s);
  "am I sleeping enough?" gave the real figures (3 s); "when do CATs start?" gave 9 November (6 s). A general question and
  a task proposal behaved as before.

**A flaw in that first answer:** it also said "your reading is due soon" and made a claim about the class group "since
October 28", neither of which the facts support. Python only vouches for times and numbers, so words like these pass.

## Tests

`test_self_learning.py` (new), `test_teacher.py`, `test_console_watch.py` and the talk tests: 46 passed. mypy on the touched files is clean. Full suite: 1101 passed, 9 skipped, 3 failed. `test_a_cancelled_client_does_not_corrupt_the_conversation` passed on its own (13 of 13 in its file), and the run took 15 min on a busy machine, so it looks like load. The two "still match the manifest" tests also failed before this change, and nothing under `server/evals` changed here; I did not find their cause.

## Open, and not done

- **The held-out check promised in the plan is not built.** The golden set lives in `shared/`, which the image does not
  carry, so the examples she takes from him are not yet gated by it.
- **Task fates are not harvested.** A task's id on the phone does not link back to the line that made it, so a deleted
  task teaches nothing until step 2's phone update. Today only his explicit "Not a task" counts.
- 12 verdicts is a thin exam: most kinds have under 5 readings, so most rulings do not yet fire.
- The 257 existing lessons stay on the phone unless he contradicts one.
- The backup is about once a day, so a new verdict can take a day to arrive.
