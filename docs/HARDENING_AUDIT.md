# Pre-LLM hardening — surfaces and learning audit (2026-09-28)

Written during the last deterministic pass before a model is added (the milestone of
2026-09-28, §3 and §4). It answers two questions and records what was found and fixed:

1. **Every surface:** why is each item there, how fresh is it, is it a fact, an inference, a
   prediction or a proposal, and can it be stale or said twice?
2. **Every learned value:** what is its source, how many samples does it need, over what
   window, how sure is it, and what stands when it has too little?

Nothing below was checked on the phone. It was read off the code and pinned by JVM tests. The
device checklist is `docs/PHONE_SMOKE_TEST.md`.

## 1. Surfaces

Kinds are **F** fact (observed or stated), **I** inference (read from signals),
**P** prediction (a forecast, judged later) and **R** proposal (waits for his yes).

| Surface | What puts an item there | Kind | Freshness guard | Duplicate guard |
|---|---|---|---|---|
| Hero (class card) | `ScheduleEngine.current`: the next class not over and not skipped | F (the timetable) + I (state) + P (leave time from his habit) | Rebuilt every tick. A skipped or cancelled class leaves it. | The class's intervention is not also a NEEDS YOU card while the hero shows it (`HERO_STATES`). |
| Pressing alert under the ring | An intervention at HIGH/URGENT (the urgency ladder in `brain/Consequence`) | F or R: a change is "Unconfirmed:" until he accepts | Expires with its class (`ClassChangeIntake.expire`); outcome "expired" | The same row as NEEDS YOU, shown open, not a second item |
| NEEDS YOU | Interventions that speak, then phone nudges | R (Accept / Ignore / Going / Skip) | Nudges: `LocalJarvis.alertFresh`, a TTL per action (45 min for charge-now up to 12 h for money). Interventions: until answered, dismissed or expired. | Today's "maybe" rows are asked in TODAY, not here. **Errands are their TODAY row** (fixed today: a HERE errand was a card as well). A nag shows once, the latest (`distinctBy action`). Briefs and low routine nags are left out. |
| TODAY | Timetable + accepted changes + weekly blocks + routine + errands + maybes | F; maybes are R; clashes are I | Recomputed from Room every render | One row per class id; a change *supersedes* its old row (`Consequence.intake`). Clashes show as a pill, not a second row. |
| HEARD | `schedule_changes` rows, with their outcome (new / duplicate / supersedes / contradicts / restates / over / not his) | F (what was said, by whom) | Pruned 60 days on; past-dated proposals expire | HEARD is the record and the card is the question. A duplicate message is logged as `duplicate`, and no second card is made. |
| JARVIS line (`readLine`) | An open session, else a confident inference | I, labelled "(inferred)" when it is | Sessions over 6 h are ignored. **A place-derived stay now needs the phone to still read that place** (fixed today: a stale library stay could read "Studying · 340 min" after he had left). | Not shown when the kicker already says it (observed activity) |
| NEXT | The next activity forecast | P, with confidence and sample count | Judged when the next session begins | — |
| WEEK | `WeeklyReview`: planned vs happened | F | Rebuilt from the log. A cancelled class is excluded. | — |
| COSTS | `brain/Costs`: sleep, classes, gym, revision, phone | F, each line with its basis ("5 nights, measured") | Shown only on enough: ≥3 nights, ≥4 screen days, ≥1 decided class | One line per key |
| FOR NOW | Weighted count of app opens (`launcher/Suggestions`) | I | Read on demand, never stored. 21-day lookback, 7-day half-life, 90-min window. Place readings older than 12 h are ignored. | Apps already in the dock are left out |
| Watch face / lock picture | The week's classes, rooms and tests | F only | Redrawn on change. Nothing live is baked in. | — |
| WHY (settings) | `brain/Explain`: the event log read back | F (the log) | The last day | — |

**Stale-card rules that hold everywhere.** Something said is dropped once its fact stops being
true (`alertFresh`, expiry by class date). Something only held back is owed, not lost
(`InterventionDeferred`). A dismissal is final for that event, and three dismissals of one rule
turn it off for 30 days (`stop_this`).

## 2. Learned values

"Judged" means the value is written as `PREDICTION_CREATED` and later marked
`PREDICTION_CONFIRMED` or `PREDICTION_WRONG` against what happened, so its accuracy can be
read per kind (`PredictionLedger.accuracy`).

| Value | Source | Needs | Window | Confidence / quality | Fallback when short | Judged |
|---|---|---|---|---|---|---|
| Travel time | Trips (left → arrived) | 3 for a slot, 2 for a place pair | Last 21 days | Median ± spread | The stated default travel time, said as "default" | By the arrival forecast |
| Departure habit | Class departures | 3 (`MIN_DEPARTURES`), in the narrowest scope that has them: unit → weekday/hour → all classes | Last 12 departures | `confidence(samples, spread)` | No slip. The plan's leave time stands. | **Yes**, ±10 min |
| Arrival | Departure + trip | A trip under way | — | From the trip's samples, 0.4 unlearned | The plan's expected arrival | **Yes**, ±10 min |
| Attendance per unit | Class outcomes (attended / missed / skipped; cancelled excluded) | 3 decided classes | 120-day class log | n/(n+4) | No forecast | **Yes, added today**: predicted at get-ready, judged by the class's own outcome, with a Brier term |
| Next place | Place transitions | 4 (`minSamples`), share ≥0.4 | 21-day half-life, prior weight 1.5 | Weighted share | Nothing shown | **Yes** |
| Next activity | Sessions | 3 transitions | Sessions log | Weighted share | Nothing shown | **Yes** |
| Revision habit | Study sittings vs planned days | 5 judged days, 3 sittings, 25-min minimum | 90-min window around the plan | Seen / not seen | The plan as stated | Each day judged (`BLOCK_JUDGED`) |
| Gym habit | Gym block states + workouts | 1 decided day, delays within −60…180 min | The block's log | Rate of started days | The stated gym time | Each day decided (in progress / missed) |
| Wake / sleep rhythm | Watch and phone nights | 5 nights | 14 days | Median | The routine as stated. Only a **proposal** (Adjust / Keep). | No: proposal only |
| Weekly blocks (church, Rotaract) | Arrivals near the block | 4 weeks, ≥15 min drift | Place log | Median | The stated time. Only a **proposal**. | No: proposal only |
| Landing rate (does a nudge work) | Interventions and their outcomes | 5 episodes | Per kind's credit window | Smoothed rate | Not quoted | It is itself an outcome measure |
| Screen "usual" | Daily screen time | 4 days | This last week | Median | No phone line in COSTS | No |
| Sleep owed | Measured nights > 1 h | 3 nights | This last week | Sum of the shortfall | "Sleep 8 h (the usual advice: 7–9 h)", said as advice, never as his number | No |
| Runway (money) | M-Pesa days | 7 days with a message | 14 days | Median day's spend | Not said. The balance floor still speaks. | **No: gap** (see below) |
| Associations | Daily features | 14 days, ρ ≥ 0.4, t ≥ 2.1 | Rolling | Spearman ρ + t | Nothing claimed | No |
| Memory (patterns / outcomes / episodes) | The event log | Confidence ≥ 0.25 | Half-lives 21 / 30 / 2 days | Decayed weight | Forgotten | No |

**No lifestyle assumption is invented.** Each value above says nothing until it has the
samples in its row. The only stated defaults are the ones he entered (routine, gym hours, weekly
blocks, which are seeded once from what he said on 2026-09-28) and the sleep advice, which is
labelled as advice.

## 3. Found and fixed in this pass

- **An errand said twice.** A location errand fired a push, showed a HERE row in TODAY *and* a
  NEEDS YOU card. The card is gone; the row and the push stay.
- **A stale study line.** A library stay with no later place change stayed "open" on the home
  after he had left. The line now needs the phone to still read the place.
- **Attendance was forecast but never judged.** It is now in the ledger: predicted at get-ready
  (once per class), judged by the class's own outcome, and a cancelled class judges nothing.
- **Already fixed earlier today, and recorded here:**
  - a skip for a class that had not started was lost;
  - a stale update check read "up to date" (it is now a watchdog item);
  - Friday's library sitting was cut in pieces when the place flickered.

## 4. Known gaps, left on purpose

- **Runway is not judged.** Its horizon is days to weeks, and its outcome is the day the money
  runs out. Judging it needs a stored "expected to last to" date compared against the M-Pesa
  balance when that day comes. This is worth doing once the M-Pesa reading has run for a month.
  Until then it is a labelled estimate, not a claim.
- **Rhythm and weekly-block proposals are not judged as predictions.** They are proposals: his
  Adjust / Keep is the verdict, and a Keep silences the same proposal for a week.
- **Nothing here is device-verified.** Freshness depends on the worker ticking. A phone that
  kills the worker makes every surface as stale as the last tick. The watchdog catches a worker
  that has stopped, but only once it runs again.
