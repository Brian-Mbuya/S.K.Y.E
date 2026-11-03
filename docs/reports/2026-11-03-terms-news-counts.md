# Skye — 2026-11-03 (afternoon): names looked up, a fact in the news, yesterday in numbers

Written for ChatGPT's review. Same branch (`fixes-2026-11-03`, PR #33). Brian: "does the ai even know what rotaract is,
does she even research stuff from the internet she doesn't know or are you still spoon feeding her? … add some
interesting facts and tips in the news and i hope the news personalization works". The coordinator added the daily
counts the week review could not measure.

## What changed

1. **Names looked up on the web, by the term alone.**
   - Dell: `app/knowledge_terms.py`, `POST /knowledge/terms`, table `term_knowledge` (migration `0037`).
   - A term must be a name: at most four words, 2–40 characters, no long number, no `@`. A message line is refused,
     never trimmed into a name.
   - It is looked up once (Wikipedia's summary, else DuckDuckGo's abstract) and kept with its source URL. A found term
     expires after 30 days; "nothing found" is kept and asked again after 7 days.
   - The P4's talk prompt now carries "WHAT THESE NAMES ARE" for the known terms its question or facts name.
   - Such a name is no longer refused as an "unknown acronym".
   - Phone: `ai/TermBook`, once a day from the worker. It sends his weekly blocks' names and the short names of groups
     heard from at least 3 times this week, never the class group, a one-to-one chat or a number. The answers are kept
     on the phone, and the message reader's context says "About it: Rotaract: …" for that chat (`ChatContext.Pack.about`).
2. **A fact a day in the news.**
   - `ai/DidYouKnow` reads Wikipedia's "on this day" for today's date; only the date leaves the phone.
   - It picks the event that touches his news topics, else the newest one.
   - The fact rides in the morning news (`NewsBrief.Brief.fact`, "Did you know? …") and in HOME's news sheet.
   - Tips are the coach's job (HOME's SKYE line, the brief), not the news.
3. **Does the personalization work — numbers.** `Interests.rank` with his chats' counts {tech 9, football 5, strike 2}:
   - with no levels, the topic order is tech, football, strike;
   - with fees = High and tech = Low, it is fees, football, strike;
   - High leads with 0 mentions (+100 to its score). Low is dropped from what is said, whatever its count.
   - So yes, his levels change the brief. Pinned in `NewsPersonalTest`.
   - His real levels and topics are on the phone only and were not read this round (phone off adb).
4. **Yesterday in numbers, to the Dell.**
   - `brain/DayCounts` sends, once a day for yesterday:
     - offers made, taken, declined and ignored;
     - blocks done, skipped and moved;
     - alarms rung, and alarms rung inside an announced class.
   - Counts only, no words, as a `device` / `day_counts` context event through the outbox. The Dell already accepts
     that in Full Context Mode, so no server change was needed. `DayCountsTest`.

## Tests

- Android: `ChatContextTest` (now with which names may be sent), `NewsPersonalTest`, `DayCountsTest`, and the full
  debug suite (see the commit).
- Dell: `tests/test_knowledge_terms.py`:
  - only names leave;
  - looked up once, kept until it expires, and a miss is kept;
  - the P4's prompt names a known term;
  - the endpoint needs his token.
  - Run in a throwaway container from the server image (my branch's code mounted read-only, pytest added; the running server untouched): the four new tests pass. The whole server suite: **1,065 passed, 9 skipped, 2 failed**. The two failures are the frozen-manifest checks in `test_extraction_eval` and `test_memory_eval`, whose files this branch does not touch: this Windows checkout turns line endings into CRLF (`core.autocrlf=true`), which changes their hashes.

## On the phone (TECNO, back on USB at ~10:05 UTC; builds 561 and 562)

- **The context pack, before vs after** (`DeviceBrainTest.contextSet`, Gemma 4 E2B on the CPU, 18 lines of `context.jsonl`, each read alone and with its chat):
  - held out: task vs not-task 12/14 → **13/14**, kind right 12/14 → **14/14**, good task names 2/5 → **4/5**;
  - dev: unchanged (3/4, 3/4, 1/2).
  - About 14–22 s a line on the CPU. The log buffer kept only the last per-line lines, so the totals are what is recorded.
- **Place names** (debug `geo` op, the phone's own geocoder):
  - at his home (−0.32228, 37.65305) Android returns only a plus code and "Chuka" (`MMH3+27F, Chuka, Kenya`), and OpenStreetMap has nothing named within 150 m;
  - at the gym fixture point the geocoder names "Mungoni Primary School" itself.
  - So in Chuka, OSM adds little. Where nothing is named, the NEEDS YOU "Where are you?" question names the place, and his saved spots win from then on.
- **Day counts reached the Dell** from his real phone (562, 13:19 EAT): `{"day": "2026-11-02", offers 0, blocks_skipped 1, alarms_rung 2, alarms_in_class 0}`.
- **Term lookup**: the phone asked the Dell and got an HTTP error (the route is not deployed); it tries again tomorrow.
- **Not seen on the phone**: the still-up alarm button (it shows only between midnight and 06:00 with no sleep read; tested in `CoachTest`) and the news fact (the brief is made 05:00–12:00; tested in `NewsPersonalTest`).

## Not deployed

The Dell is not redeployed: Brian approved it (10:30 UTC), but this session's permission guard refused `docker build` ("Production Deploy"). The database is backed up (`C:SkyeBackupjarvis-2026-11-03-before-0037.dump`), and a clean copy of the branch is ready to build from (the repo folder holds another session's unfinished files). Until Brian runs the two commands, `/knowledge/terms` and migration `0037` are not live.

## Open

- Bedtime target still 02:30 (waiting for Brian).
- The P4 brief writer and message teacher do not yet read `term_knowledge` (talk does).
