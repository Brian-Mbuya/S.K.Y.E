# Skye — the full analysis (12 Nov 2026) 🔬

Written for Brian and for ChatGPT's review. **Read-only.** Nothing was built, installed, deployed, restarted or
changed on the phone or the Dell. This follows `2026-11-12-independent-review-plan.md` and goes deeper.

**Sources.** The phone's own dump over USB at 01:36 EAT (build 0.2.local.609, `dumpsys … WatchLinkService`); the
code at b1574d8 (`home-body-onescreen`); the Dell's Postgres, server logs, Windows event log, `nvidia-smi`; GitHub
Actions history. The phone left USB when the Dell restarted at 07:47, so battery figures come from the samples the
phone sent the Dell, not from `batterystats`. No chat lines or contact names are quoted (public repo).

---

## 1. The verdict in five lines 🧭

1. **Skye senses like Jarvis and judges like a cron job.** Almost every fact needed is already on the phone. What
   is missing is joining two facts into one judgment.
2. **Her clocks are poisoned at the source**, and the source is one bad input (stale watch nights), not six bugs.
3. **Her learning loops are open.** Five separate loops measure things; none of them currently changes a decision.
4. **She is offline every night.** The phone reached 3% or lower on 14 of the last 16 days. A dead phone is a dead
   Jarvis.
5. **The safety gate has been red for two weeks.** Every CI run since 29 Oct has failed (60 in a row), and builds
   595 to 609 went onto the phone anyway.

The largest table in her brain is **57,857 film titles**. The table of things she knows about Brian has **4 rows,
1 confirmed**. That ratio is the project's problem in one picture.

## 2. Size and shape 📐

| | Count |
|---|---|
| Phone (Kotlin, main) | 301 files, 59,968 lines |
| Server (Python, `app/`) | 169 files, 35,824 lines |
| Tests | 208 phone files (1,095 tests), 106 server files |
| Dell tables | 63, of which **40 are empty** |
| Reports in `docs/reports` | 33 |
| `CLAUDE.md` | 616 lines of decisions |

About 96,000 lines for one user in roughly ten weeks. Features have been added faster than they have been verified
on the device. The film recommender, calendar sync and the HOME/BODY redesign shipped in the same fortnight in
which sleep, gym and money coaching were graded D, D- and F.

## 3. Broken logic, with the root cause 🔥

Each item: what the phone showed, why (file:line at b1574d8), and how sure I am.

### 3.1 The clocks (root cause found, high confidence from code + dump, not yet reproduced in a test)

- **Seen:** at 01:36 the dump read `bed 01:36`, `wake 09:06`, `usual wake 04:55`. Friday's plan is sleep
  21:30 to 05:00 and breakfast 05:45. His real nights last week: asleep 23:43 to 04:26, up 07:45 to 11:17.
- **Why:** bedtime is never stored. It is worked back from tomorrow's wake (`sensors/Routine.kt:935`), and the wake
  falls back to his "usual wake" (`brain/Rhythm.kt:99`). That function **trusts the watch over the phone for any
  night the watch has** (`Rhythm.kt:191`, `merge`). The watch's nights in the dump are stale copies: the same
  "22:57 to 02:41" on two dates and the same "22:10 to 00:58" on three. So "wake" for those days is 02:41 and
  00:58, the median lands near 04:55, and everything downstream inherits it: Friday's 21:30 bedtime, the 05:45
  breakfast, the 06:00 gym, "sleep now" at 21:45.
- **Then a patch on top:** when he is up late, `lateUsual` (`Routine.kt:897`) moves the wake to now + 7.5 h, which
  makes bedtime "now". That is why there were six bedtimes in a week.
- **Worse:** her memory card says "He wants to be up at 04:55". A sensor artefact was written down as his wish.
  That breaks her own provenance rule (stated vs derived).
- **Also:** `Moyoung.syncSleepAndStep` exists and is never called, and steps read 0 with 0 pulse readings. The
  watch link is alive (20% battery, FEE1 frames every 5 min) but the body data behind it is not.

### 3.2 Learning loops that are open

| Loop | What it measures | Where it stops |
|---|---|---|
| "Never lands" | Land rate per alert kind | `brain/Policy.kt:88`: any URGENT skips it |
| Gym hour | His real gym time (17:30) | `sensors/Routine.kt:763`: used only on days with no class |
| Revision credit | Study against the planned block | `brain/ContextEngine.kt:432`: only the routine's own block, and only if screen use was seen |
| Offer take-rate | Taken and declined offers | `brain/DayCounts.kt:49`: "made" counts pushes only, so taken > made |
| Prediction review | Three misses in a row | `brain/PredictionReview.kt`: hides the predictor, never retrains it |
| P4 teacher → phone | 950 lines re-read, 327 "lessons" | `ai/Nightly.kt:262` drops every lesson with tier "silver"; 311 of 327 are confidence 0.5, so silver. **The phone holds 0 lessons** |
| StudentHead | His verdicts | 13 verdicts, 507 waiting, wrong label set (`acts-v1` vs `kinds-v1`); never trained |

Tonight **three of four predictors are on probation** (place 9 of 31, activity 11 of 26, arrival 0 of 3). She is
not predicting at all right now.

The teacher loop deserves its own line. The P4's most common "correction" is noise → fyi (151 of 327). Those two
labels lead to the same behaviour (nothing). The GPU is spending its nights on a distinction that changes no
decision, and then the result is thrown away.

### 3.3 Things that never close or never die

- **36 alert rows are open forever.** `InterventionDao.prune` (`data/local/History.kt:129`) deletes only rows that
  have an outcome. Budget and spend rows never get one, so they pile up (back to 27 Oct) and are re-read on every
  context build.
- **A past date becomes next year.** `capture/CaptureParser.kt:144`: a day and month with no year that is already
  past gets +1 year. A message about 24 October read on the 25th becomes 2027. Three such events are live.
- **One CAT, two reminder sets** (a deadline set and a task set). Sunday 08:00 rings twice.
- **33% of the phone's event log is Recovery noise** (attempted / failed / escalated), 27 attempts and 23 failures
  in the last 24 h alone.

### 3.4 Reading the world wrongly

- An **online session is a class with a commute** ("leave 20:17, travel 3 min") and also a task, and also an
  ignored event from a second group. Three objects for one thing.
- A **party is filed as CLASS** on Saturday 18:00.
- **Film offers ignore the day**: today's offer ran "up to 630 minutes" from 11:00, across his 20:30 session, and
  every offer has the identical score 0.97.
- **The same forwarded line is read by the model three times**; "already heard" is logged four times.
- In 24 h the model read 123 lines: 98 were FYI or noise. **80% of on-phone model work produces nothing.**

### 3.5 Money is an F because the budget is fiction

Budget KSh 150 a day; his median spend is KSh 358 a day (her own number). So every day is "over", the alert fires
daily, and he has said "stop this". The week line counted a KSh 1,200 transfer minutes after KSh 5,000 came in.
There is no notion of income, of passing money on, or of a bill he planned.

## 4. Where she fails 📉

### 4.1 Battery: the phone dies daily

From 5,659 battery samples the phone sent the Dell (27 Oct to 11 Nov):

| State | Hours sampled | Drain |
|---|---|---|
| Screen off | 57.3 | **5.0% an hour** |
| Screen on | 67.4 | 15.7% an hour |

A healthy idle phone loses about 1% an hour. At 5% it empties in 20 hours without being touched. The battery
reached **3% or lower on 14 of 16 days**. Skye's answer was 130 "charge now" alerts in 16 days (13 in the last 24 h).

I could not attribute the drain: the phone was off USB when I got to `batterystats`. Suspects, in my order: the
worker tick (404 ticks a day, median gap 2 minutes), the 2.6 GB model reading lines on the CPU (by design, see
`ai/OnPhoneModel.kt:109`), the watch link polled every 5 minutes, and location. **It is quite possible that Skye is
the reason the phone dies and then nags him about it.** This must be measured before anything else is added.

Caveat: samples only exist for hours when the phone could reach the Dell, so they are not a random sample.

### 4.2 The Dell

- **Proactive brain:** 5,665 decisions in 16 days; 174 spoken. Of those, **130 were "charge now" and 32 "sleep
  now"**. Responses: 100 dismissed, 1 "stop this", **0 accepted.**
- **Leave-in-15-minutes model:** predicts 31% on average, it happens 5% (497 judged). Six times too confident
  after 16 days. It is shadow-only, which is right, but it is not converging. Its features are wrong.
- **Memory:** `memories`, `claims`, `entities`, `conversations`, `messages`, `tool_executions`: all 0 rows. The
  temporal memory that was benchmarked to 100% holds nothing. Nothing he tells her is remembered on the Dell.
- **What she has learned about him:** 4 records in 16 days. 1 confirmed (late nights at home = gaming), 2 rejected
  by him, 1 waiting.
- **Availability:** up at 01:36, back at 07:47, with no shutdown event in the Windows log, so I cannot say why.
  This time the server answered within about 3 minutes of the boot. Tailscale on the phone had been off 5 hours.
- **P4:** healthy now (3 GB used, 57 °C, 63 W). 413 extraction calls in the retained log averaged 4.8 s, worst
  296 s.

### 4.3 The gate

**Last green CI run: 29 Oct. Sixty consecutive failures since.**
- Phone: 1 of 1,095 tests fails (`AnnouncedTest`, an extra class with no row that day).
- Server: Ruff reports 180 lint errors, and the job stops there.

`CLAUDE.md` says "CI stays the gate". For two weeks it has not been one. A red gate that is ignored is worse than
no gate, because a new failure is now invisible.

## 5. Dead code 🪦

**Literally dead (never referenced):** small.
- Phone: 24 functions, about 136 lines (lower bound). The telling ones: `Moyoung.syncSleepAndStep`,
  `DataRead.staleAfter` (the "stale data" idea exists and is used only by a test), `SensorStore.backfillAt`,
  `Weather.morningLine`, and one type, `CommitmentRepository`.
- Server: 30 modules, **5,017 lines (14%)** unreachable from the running app: `ingest`, most of `retrieval`,
  `selfdev`, `study`, `questions`, `actions.py`, `storage.py`, `conversations.py`. This is the unmounted study
  tower, as documented.

**Functionally dead (runs or imports, changes nothing):** large. This is the real finding.
- Server, imported but its tables are empty after 16 days: `memory` (1,984 lines), `planner` (2,141),
  `execution` (954), `self_knowledge` (1,493), the tool executor (786). About 7,400 more lines.
- The Dell's proactive tick is **off** (`scheduler started … proactive off`), so `learning/candidates`, `gates`,
  `policy`, `tick` idle.
- Phone: StudentHead and HeadAsks (no head), LessonBook's teacher half (0 lessons), three predictors on probation,
  OfferLearning (fed a broken counter), the body alerts (0 of 16 land), voice (off).

My recommendation is not to delete it today. It is to **stop counting it as capability**. Roughly a fifth of the
codebase is machinery that currently moves nothing.

## 6. The planned update, judged ✅❌

The plan on the table is M-A, "One truth, quiet, credited". My opinion: **right target, wrong first step, and one
thing missing.**

- ✅ Keep: close the URGENT bypass, a daily push budget, no MISSED after arriving, credit from place, one
  `OfferMade` event.
- ❌ **Do not build an `ActivityClock` on top of the current inputs.** One clock fed by stale watch nights is one
  wrong clock. Fix the input first: a watch night that repeats a previous night, or that is under 3 hours, is not
  a night; the phone's reading wins.
- ➕ **Add a stated anchor.** The 30 Sep rule "bedtime is never fixed" is the origin of this. Jarvis would know
  "Sir aims for 00:30 and 08:00" and then report drift against it. Brian states two times once; class and his own
  alarm still override; everything else reads those two.
- ➕ Add three small things that the dump proved: close alert rows after 48 h, a past date is past (never next
  year), one reminder set per deadline.
- ⛔ **Before M-A: M-0, green gate.** Fix the one failing test and the 180 lint errors. Nothing more ships on red.

## 7. How to make her more like Jarvis 🤖

Jarvis is not a bigger model. He is six behaviours, and Skye is scored against each below.

| Jarvis does | Skye today | The move |
|---|---|---|
| **Is always there** | Phone dead nightly; Dell deaf 66% of last week | Battery first (measure, then idle ≤ 1.5% an hour); Always-on VPN; Dell server without login |
| **Speaks rarely and is right** | ~20 pings a day; 0 of 174 Dell-logged nudges accepted | Budget of 6 a day. Track **land rate** as the one product number. A kind under 20% goes silent |
| **Joins facts** | Lists them side by side | The consequence pass, below |
| **Knows his principal** | 4 records, 1 confirmed | One "who he is" store: stated facts, confirmed patterns, each with its source. Show it on /skye so he can correct it |
| **Admits what he can't see** | Treats "no reading" as "nothing happened" | Every read is fresh / stale / unavailable. "I couldn't see your afternoon, the watch was off" |
| **Does what he is told, exactly** | Alarms: good (B). The executor seam is sound | Keep. This is the part that already works |

### The consequence pass (the single most Jarvis thing to build)

Twice a day (morning, and 21:00), deterministic code lays every commitment for the next 72 hours on one line and
checks pairs:

- two things at once, or closer together than the travel time between their places;
- a place he cannot physically be in (another town);
- a deadline whose preparation time is eaten by what is before it;
- a night shorter than his need before something that matters;
- money due before money arrives.

It says **at most one thing**, the worst collision, with the choice attached.

The proof it is needed is on the phone right now. Saturday holds a full-day event in **Nairobi** until 18:00, a
party in **Chuka** from 18:00 to 06:00, and a **CAT on Sunday**. She shows all three and says nothing. Jarvis:
"Saturday you are in Nairobi until six and the party starts in Chuka at six. Your 434 CAT is Sunday. You have
Thursday and Friday to revise. Shall I block them?"

No model is needed to find the collision. The P4 may phrase it. Python vouches for every time and place, as
`talk_rules.py` already does.

### What to stop

- New surfaces and new recommenders until the land rate is above 30%.
- Body alerts (0 of 16) and budget alerts (0 of 15) until he says what he wants from them.
- The P4 teacher's noise-vs-fyi work. Collapse the two labels for teaching, and fix the confidence that is stuck
  at 0.5, so a lesson can actually reach the phone.
- Sending the model lines that rules can already call noise. That is 80% of its work and probably real battery.

## 8. Recommended order 🗺️

One milestone per session. Each closes only on its device evidence.

| # | Milestone | Done when |
|---|---|---|
| **M-0** | Green gate | CI green on the integration branch; rule: no APK from a red commit |
| **M-1** | Battery and presence | `batterystats` read; idle drain ≤ 1.5% an hour for 3 nights; phone above 20% at wake |
| **M-A** | One truth, quiet, credited (as amended in §6) | Device tests D1 to D5 of the earlier report |
| **M-C** | The consequence pass | The Saturday case and four synthetic collisions caught; at most 2 messages a day |
| **M-D** | Learning with labels | One label set; 3 asks a day; ≥ 150 verdicts; the head beats the model on held-out lines |
| later | The "where in 60 minutes" model, in shadow | Gates in the earlier report |

## 9. What I could not check ⚠️

- **What drains the battery** (needs `batterystats` over USB).
- **Whether `/jarvis/talk` is used**: the retained server log covers only 5 to 6 Nov.
- **Why the Dell was off** between about 01:40 and 07:47.
- **The stale watch nights as the cause of 04:55**: read from code and the dump; not reproduced in a test.
- **Unused code inside live functions**: my scan finds unreferenced names, not dead branches.
- The 38-minute-late alarm of 5 Nov (needs logcat from the time).

---

## 10. Addendum, 08:15 EAT: battery measured on the phone, and a decision 🔋

The phone came back on USB. Read-only: `dumpsys batterystats --charged`, `top`, `logcat` for Skye's process.

**The window is short**: 37 minutes since it was unplugged at 07:36 (95% now), 26 of them with the screen on. So
this attributes Skye's CPU use; it does **not** yet explain the 5% an hour overnight drain.

| What | Reading |
|---|---|
| Skye's CPU time in 37 min | **6 min 12 s**, 5 min 30 s of it in the background |
| Where the CPU ran | Mostly at the top frequency of both core clusters |
| Worker jobs | 7 runs, 2 min 44 s in total |
| One message read by the model | Model loaded 08:13:54 to 08:13:56, read done 08:14:18: **about 22 s on about 4 threads** |
| Rank | Heaviest background app. Behind only the app he was watching (37 min 50 s) and the system itself |
| Memory | 7.9 GB phone, 100 MB free, 1.3 GB in swap while the 2.6 GB model was loaded |

What this says:

- **The model is Skye's main cost.** A line costs roughly 70 to 90 CPU-seconds at full speed. At about 85 lines a
  day that is around 2 CPU-hours a day, and 80% of those lines come back FYI or noise. My rough estimate is a
  fifth to a third of a charge; the phone's power profile has no CPU figures (`cpu=0`), so Android cannot give the
  mAh itself.
- **The model loads its audio encoder too** (a mel filterbank warning in the log). Skye never gives it audio.
- **Health Connect will not bind** ("Connection to service is not available" for the health data service). That is
  why steps and pulse read 0.
- **Every sync call fails on DNS** while Tailscale is off, in bursts of eight.

**Still owed:** the same read after a full night unplugged. That is the only way to split the overnight 5% an hour
between Skye's ticks, the watch link and everything else on the phone.

### Brian's decision (12 Nov): remove voice, limit chat

Agreed, and it fits the evidence.

- **Voice:** already off on the phone ("voice off", last brief skipped). `speech/` is 400 lines, touched from about
  30 files. Removing it is cleanup, not a behaviour change. The spoken brief templates in `brain/Briefing` stay as
  text.
- **Chat:** keep the bar for commands ("remind me", "move X", "stop X") and for facts read back exactly by code
  (`ai/Direct`, `Answers`). Park free conversation with the 4B (`/jarvis/talk`): it needs a Dell that was
  unreachable two thirds of last week, and long P4 jobs already make it time out at 60 s.
- **What this frees:** the P4 for the two jobs that matter (teaching with usable confidence, phrasing the one
  consequence message), and the phone's model budget for lines the rules cannot place.

This goes into the plan as part of M-1 (battery and presence), with one more item: **rules decide noise before
the model is asked**, which is the cheapest battery win available.
