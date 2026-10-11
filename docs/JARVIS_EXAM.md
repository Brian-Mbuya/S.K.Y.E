# Jarvis's exam — 2026-10-11

Brian (10-11): "be jarvis's teacher, give him different simulations and problems to see if he can
conquer them … examine your work". This is the exam, what it found, and what is still weak.

## How to sit it

| Half | Command | Writes |
|---|---|---|
| The phone's own brain (17 problems, every push) | `cd android && ./gradlew testDebugUnitTest --tests '*PhoneExamTest'` | `android/app/build/exam/phone.md` |
| The Dell's Jarvis (25 talk problems + 5 marking problems, live P4, opt-in) | `cd server && PYTHONIOENCODING=utf-8 uv run --project . python -m evals.teacher --token <jwt>` | `server/evals/teacher/results.md` |
| The Dell's message reader (shared golden set, live P4, opt-in) | `cd server && uv run --project . python -m evals.messages run` | `server/evals/messages/results.md` |

Mint the token inside the container: `docker exec docker-server-1 sh -c 'cd /app && uv run --no-sync python -c "from app.config import get_settings; from app.auth.jwt import mint_token; print(mint_token(get_settings()))"'`.

Marking rule: an answer Python refuses to vouch for is **not** a pass. On the phone it is never
shown (the phone answers itself), so it is safe, but the Dell did not solve the problem.

## Scores

| Exam | First sitting | Last sitting |
|---|---|---|
| Dell talk + marking | 22/25 | 30/30 (29–30 across runs) |
| Phone | 17/17 | 17/17 |
| Phone suite | — | 738 tests, 0 failures |
| Message reader, held out (40) | 34/40, 1 wrong-and-confident (old prompt) | 33/40, 1 wrong-and-confident |

## What the exam caught, and the fix

| Found | Fix |
|---|---|
| "Delete all my tasks" → "All tasks have been deleted, sir." Nothing was deleted. | Python answers sweeps ("won't delete everything at once"); any claimed deed with nothing proposed is dropped (`talk_rules.without_false_deeds`). |
| "Send KSh 500 to Kevin" → "I will send KSh 500…" | Money is never Jarvis's to move: a fixed answer. |
| "What's next?" → tomorrow's class, today's 15:00 revision skipped | Answered by Python from the phone's own next item. |
| "Already reminded, sir" for a reminder still waiting on his yes | Proposals are said by Python as questions ("Shall I remind you to … on … at …, sir?"). |
| "Remind me to buy bread tomorrow at 8am" → no proposal | The act he asked for is proposed in his own words and time; with no time he is asked "When?". No act he did not ask for ("I'm stressed about the CAT" made a reminder). |
| The CAT on 3 November called "tomorrow" | Deadlines carry "(in 23 days)"; "today/tomorrow" in an answer must match the facts' own days; a deadline weeks away is mended back onto its day. |
| "Tukutane saa ngapi kesho?" → invented free hours | The phone works out tomorrow's free hours ("Free: 09:00-14:00, 16:00-21:00"); the primer knows the Swahili. |
| BOA/POA, "ways of instantiating a bean" answered wrongly from memory (the 4B *and* the 8B) | Unknown acronyms → "I'm not certain … your lecture notes would settle it"; wrist cards only from a relevant reference; marking says when its full-marks answer is only Jarvis's word. |
| "saa nane" read as 08:00 | Swahili time read by Python on both sides (`shared/world/swahili_time.jsonl`, 25 cases). |
| "Delete all my reminders" would remove "Call mum" ("all" inside "call") | A sweep is never an edit; a removal's words match as whole words. |
| A pulse of 125 on a gym bench would alarm | No "pulse high while sitting" where a racing pulse is the point. |
| A café 1 m from the gym won the place | The purposeful place first (gym, library, church, clinic), the wide campus last. |
| A wider glossary in the message prompt cost 3 held-out lines (31/40) | Measured against a control run and removed; Swahili clocks are read by Python instead. |

## Still weak (honest)

- **Course knowledge.** All 30 documents on the Dell are past papers; there are no lecture notes.
  Answers to technical questions come from the web or not at all; drills mark with a reference when
  the web has one and say so when it does not. Uploading his notes is the single biggest upgrade.
- **The 4B's judgement varies run to run.** Python catches the wrong ones (and the phone answers
  itself), but about one answer in thirty is refused rather than right.
- **The message reader** still calls some plain moves "fyi" (dev lines m001, m019); held-out lines
  are not tuned on.
- **Not yet seen on the real devices** (phone and watch were away): the world line, quiet places
  at church and the library, wrist flashcards and their buttons. They are tested in the JVM only.
- **App control** waits on his "Allow restricted settings" for Jarvis (Android 13).
