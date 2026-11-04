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
- Task fates: see step 2 below. A plain delete and a rename now teach her, once the phone is updated.
- 12 verdicts is a thin exam: most kinds have under 5 readings, so most rulings do not yet fire.
- The 257 existing lessons stay on the phone unless he contradicts one.
- The backup is about once a day, so a new verdict can take a day to arrive.

## Step 2: the P4 forms and names tasks from messages (2026-11-04)

Brian's "finish up with all the three" was taken as the go-ahead for step 2.

- `server/app/learning/taskmind.py` (new), `POST /learning/task-read`: the P4 reads a line with its chat's earlier lines and
  answers whether Brian himself is asked to do a specific thing, and writes the name. Python vouches: no phone number or
  link, no vague word, every number and capitalised name must come from the message, its chat or its earlier lines. A
  group post that does not name him is no task, and a line he already answered as not a task is not asked again. His
  answers and his renames go in front of the model as examples.
- `android/.../ai/TaskMind.kt` (new): a line asked of him waits in a file for the P4's word, and the worker asks again on
  each tick. After 24 h with no answer the task is made under the rules' name, so a Dell that is down loses no job. With
  the Dell's reading of messages switched off in Settings, the phone's own reading stands as before.
- `HomeViewModel`: deleting a task a message made now counts as "Not a task". Renaming one logs `TaskRenamed`, which reaches
  the P4 through the backup. The self-exam also scores "task or not" without his own answer.

**Tried on real lines on the Dell, read by the 4B with chat history:** of 24 lines the phone or P4 had called tasks, it kept
10 and named them far better; of 22 other lines picked by hash, it made 2 tasks, both wrong. Several kept ones are still
wrong by my reading, including a line Brian had himself ruled out (that one is now caught by the exact-verdict rule, which
this trial ran before). This is my judgement of a small sample, not a measured score, and the prompt was adjusted once
against the same pool of lines.

**Trade-off Brian should know:** a real job in a group that does not name him will no longer become a task, and a task now
appears after the P4 answers rather than at once.

Not done: the held-out gate from the plan (see Open above) and any retraction of the older lessons.

## On the phone: build 0.2.local.595 (2026-11-04, 21:54 EAT)

One update for three threads: self-learning (this report), the input bar (`fixes-2026-11-03` 457b248) and films
(`films-2026-11-04` 71054de), merged at 74eb2af. Phone unit suite on the merged tree: 1,078 tests, 1 skipped, 0 failed. The
USB link dropped during the first `adb install`, so the APK was pushed and installed on the phone by `pm install`.

Driven on the phone:

- Opens with no crash since install; the worker's health finds nothing.
- Bar: "gym closes at 7pm" cleared at once with "Got it, reading it", and a card with the saved hours and Undo landed within
  about a minute (it was checked at 60 s, so the exact wait was not measured). Undo said "Taken back". The test was undone, so
  **his gym hours are as they were**; the card said "05:00–19:00 every day (Sat kept)", and the 05:00 was not checked.
- Jank during that bar test with the model loading: 58 of 244 frames (24%), against the 95% seen on 27 Oct.
- No Films line on the screens read.
- **A defect in the bar thread's cleanup:** the one-time removal of "Deadline by 19:00" only touches `local:` reminders, and
  this one had synced to the Dell, so it was still armed for Monday 18:30. It was cancelled through `DELETE /reminders/{id}`,
  and the phone needs its next reminder sync to drop it.
- The phone's "Dell serves an older build" finding is gone: 595 was copied into the Dell's `docker/updates`.

Not driven:

- **The task path from a real message.** No line has reached `/learning/task-read` from the phone yet, because none has
  needed it since the install. The endpoint was checked by hand and the phone side by unit tests only.
- The film slot notice and its questions, the optional `DeviceBrainTest#barFactsSet`, and the first exam with a task score,
  which runs at the next day's round.

Seen and not fixed: junk chat phrases are still on his schedule as events ("We've got you covered", "Heeeeey Aiesec"). Step 2
covers tasks, not events.
