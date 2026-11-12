# Skye with Jarvis's traits — the blueprint (12 Nov 2026) 🤖

Written for ChatGPT's review. A **plan only**: nothing here is built. It merges ChatGPT's independent review with
`2026-11-12-full-analysis.md` and `2026-11-12-independent-review-plan.md` (same branch). Brian's brief: "useful
without me even knowing, but feeling its absence… just like Jarvis". Brian's working copy is a private doc; this
file is the same content, shortened.

## The promise, as three tests

| Test | Pass | Today |
|---|---|---|
| Silence | ≤ 6 pushes on a weekday, ≥ 1 in 3 acted on | ~20 a day; 0 of 174 logged nudges accepted |
| Absence | Each Sunday, ≥ 3 logged "saves" (things that would have gone wrong) | 2 last week (alarm rescue 9 Nov, class move 10 Nov) |
| Presence | Phone > 20% at wake; Dell hears the phone ≥ 90% of the week | ≤ 3% on 14 of 16 days; 34% |

## Jarvis's eight traits → Skye

| Trait | Have | Missing |
|---|---|---|
| Always there | Phone brain runs without the Dell; no data lost | Nightly dead battery; Dell deaf 66% |
| Discreet | One interrupt policy; knows which alerts never land | URGENT bypass; no daily budget |
| Joins facts | All commitments, places, travel times on the phone | Nothing compares them pairwise |
| Anticipates | Revision placement B+; class moves from chat | Predictors hidden, not retrained; gym hour ignored on class days |
| Knows him | Day bands, places, his answers | 4 facts on the Dell, 1 confirmed; an artefact stored as his wish |
| Honest | Evidence and confidence on predictions | "No reading" treated as "nothing happened" |
| Exact | Alarms (B); executor; command bar | State reversals; duplicate reminders |
| Self-keeping | Watchdog | 694 failed recoveries in 15 days, 101 escalations to him |

Voice is removed and free chat with the 4B is parked (Brian, 12 Nov). The bar stays for commands and exact facts.

## Invisible by design: three rungs (Brian approves each rule's rung)

1. **Silent** (reversible, inside her own data): merge duplicate reminders, back-up alarm, drop repeated chat
   events, close alerts after 48 h, move her own flexible block off an accepted event. Shown once in the evening
   digest.
2. **Does, then tells** (reversible, touches his day): apply a class move, vibrate in class, shift tomorrow's wake.
   A card with Undo.
3. **Asks first**: money, sending anything, deleting, any phone setting he has not approved. ≤ 3 questions a day.

Surfaces: one line on HOME; two looks ahead a day (morning, 21:00) that say at most one thing; a Sunday "what I
did quietly" list.

## Where the two reviews differ, and the merged call

- **First priority.** ChatGPT: one time source. Claude: green CI, then battery. *Merged:* CI and battery first.
- **One clock.** ChatGPT: one authoritative source. Claude: the source is poisoned (stale watch nights → 04:55).
  *Merged:* fix the input, then one clock anchored on two times he states.
- **Neural.** Same sequence in both (StudentHead → behaviour model → ranker → GRU). *Merged:* gated on labels
  (13 today), not on dates.
- **P4.** *Merged:* teacher and phrase-writer; small models train on CPU; QLoRA is an experiment after ~300 labels.
- **Compression.** *Merged:* memory and sync first; models are already 4-bit; fewer model calls is the next gain.

Kept from ChatGPT unchanged: distinct outcome semantics, calibrated confidence, time-separated evaluation, the
three pillars (Interface, Intelligence, Autonomy), Quantum Lab off this roadmap.

## Build order (one per session; closes only on device evidence; 609 is the rollback)

| # | Milestone | Done when |
|---|---|---|
| 0 | Green gate; branches merged onto `home-body-onescreen` | CI green; no APK from a red commit |
| 1 | Present: rules call noise before the model; voice out; Health Connect; stale rows; Dell up without login | Idle ≤ 1.5%/h for 3 nights; > 20% at wake; Dell reach 90% |
| 2 | One truth, quiet: watch-night sanity; two anchor times; URGENT bypass closed; budget 6; no reversals; one reminder set; past dates stay past | One bedtime everywhere; ≤ 6 pushes; gym and class end attended |
| 3 | Credited: place-based credit; `OfferMade` everywhere; free slots exclude commitments; misses reweight | Pocketed-phone revision judged seen; made ≥ taken |
| 4 | Consequence pass: pairwise check of the next 72 h (overlap, impossible travel, eaten prep, short night, money) | The live Saturday case + 4 synthetic collisions caught; ≤ 2 messages a day |
| 5 | Learns from him: one label set; 3 asks a day; teacher confidence above 0.5; a "who he is" page | 150 verdicts; head beats model held-out; lessons on phone > 0 |

ChatGPT's P0 → milestones 0–2; P1 → 3 and 5; P2 → the model steps in the earlier report.

## Will not do

New screens or recommenders before 1 in 3 pushes lands; body or budget alerts before he chooses; a model in any
alarm, reminder, permission or class-state path; a bigger model for a judgment problem; an APK from a red commit.

## Waiting on Brian

Go for milestone 0; his bed and wake anchor times; approval of the rung-1 rules; what money help he wants; one
battery read after a night unplugged.
