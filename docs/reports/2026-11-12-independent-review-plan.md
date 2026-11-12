# Skye — answer to the independent review (12 Nov 2026) 🧭

Written for Brian and for ChatGPT's review. **Planning and audit only.** Nothing was built, installed, deployed or
restarted; no driver, model or phone setting was touched. Read-only sources: the git branches, the code at the
integration base, the Dell's Postgres copy of the phone (`phone_memory:*`, `phone.brain`), `nvidia-smi` and
`ollama ps/list`. No chat lines or contact names are quoted (this repo is public).

**TL;DR**

- 🧱 Integration base = `home-body-onescreen` (b1574d8). The two "diverged" branches are one commit each off it and
  touch disjoint files, so nothing has to be discarded: merge both, in an integration branch, when Brian says go.
- 📱 The phone runs **609 = e2bc5bd**, not the branch tip. The tip is 6 commits ahead (calendar fixes, never
  installed). The fixes on `fixes-2026-11-12` are **unit-tested only**: not built, not installed, not verified.
- 🧠 The biggest learning bug isn't model size. It's plumbing: **StudentHead has never trained.** The phone has
  **12 verdicts in total** (none this week), only 7 of them usable, and 486 of the 487 lines waiting are in a
  taxonomy (`acts-v1`) the head can't read (`kinds-v1`).
- 🔥 The Tesla is not the bottleneck. Labels and clean outcome signals are. Nearly everything worth training in
  the next month runs on a CPU in seconds.
- 🎯 Proposed next milestone: **M-A "One truth, quiet, credited"**: one clock per activity, the urgent bypass
  closed, no flip-flops, and revision/gym credited. It's deterministic, with no neural work, and it comes with 6
  device tests (bottom of this file).

---

## 1. Integration base 🧱

| Ref | Commit | Count | What it is |
|---|---|---|---|
| Installed on the TECNO | e2bc5bd | 609 | `versionName` = commit count; the 5 Nov report says 609 was installed; the week review confirms 609 all week |
| `origin/home-body-onescreen` | b1574d8 | 615 | 609 + 5 calendar commits (Google calendar, "464 cat" not doubled). **Not on the phone.** An unsigned 613 APK sits in `B:\Skye\jarvis-home`, never installed |
| `origin/week-review-2026-11-11` | f328c73 | — | b1574d8 + 1 commit: the report only (`docs/reports/`) |
| `origin/fixes-2026-11-12` | af83807 | 616 | b1574d8 + 1 commit: `ContextEngine.kt`, `Interventions.kt`, `RoutineInterventionTest.kt`, its report |
| `origin/main` | cb366ce | — | 60 commits behind `home-body-onescreen`; stale since 29 Oct |

**My call:** `home-body-onescreen` is the integration base. `week-review` and `fixes` share the merge base b1574d8
and have **no file in common**, so `git merge` of both is conflict-free by construction. Nothing gets discarded. I
did not merge, because that thread still owns both branches. When it's done: `integration-2026-11-12` = b1574d8 +
week-review + fixes. The next APK is built from that, and `main` gets fast-forwarded once a build from it is
verified on the phone. The Dell's update manifest still serves **595** (the week review saw 20 "update" escalations
from that). That needs fixing in the same step.

## 2. Audit: fixed / proposed / tested / installed / verified 📋

Legend: ✅ yes · ❌ no · ➖ n/a. "Verified" means seen working on the phone with real data.

| # | Week-review problem | Fixed in code? | Tested | Installed | Verified | Notes |
|---|---|---|---|---|---|---|
| 1 | One clock per activity (bed / wake / gym / class) | ❌ proposed only | ❌ | ❌ | ❌ | Fix report says it's waiting on Brian's bedtime rule |
| 2a | URGENT gym ignores "never lands" | 🟡 gym only (`fixes`) | ✅ unit | ❌ | ❌ | `Policy.kt:88` still lets **every** URGENT skip never-lands; other URGENT sources are untouched (class changes `Interventions.kt:476`, the `:241` path) |
| 2b | "Gym due" while at the gym | 🟡 `fixes` (AT_GYM) | ✅ unit | ❌ | ❌ | |
| 2c | 61 "charge now", 17 "sleep now", no daily cap | ❌ | ❌ | ❌ | ❌ | No push budget exists |
| 3 | Dell deaf 66% (Tailscale off, Docker after login, crashes) | ❌ | ❌ | ❌ | ❌ | Brian's settings. Snapshot: last phone push to the Dell was **11 Nov 18:30 UTC** (battery 5%), nothing since |
| 4a | Gym MISSED/STARTED flip-flop | 🟡 `fixes` (latch) | ❌ no unit test (reads Room) | ❌ | ❌ | |
| 4b | Class IN_CLASS → MISSED | 🟡 `fixes` (36 h IN_CLASS = arrived) | ❌ no unit test | ❌ | ❌ | |
| 5a | Revision wins not credited | ❌ | ❌ | ❌ | ❌ | Root cause found, §3 |
| 5b | `offers_made: 0` | ❌ | ❌ | ❌ | ❌ | Root cause found, §3 |
| 6 | Free slots over accepted events / own blocks / outings | ❌ | ❌ | ❌ | ❌ | |
| 7 | Junk event/task titles, wrong year, repeated forwards | ❌ | ❌ | ❌ | ❌ | |
| 8 | Alarm 38 min late | ❌ not diagnosed | ❌ | ❌ | ❌ | Needs logcat + `dumpsys alarm` over USB |
| 9 | Predictor logs misses, changes nothing | ❌ | ❌ | ❌ | ❌ | §3 |
| 10 | Teacher agreement 42%, self-exam reuses old lines | ❌ | ❌ | ❌ | ❌ | §3, §6 |
| 11 | Money: "stop this" | ❌ | ❌ | ❌ | ❌ | Brian's choice of what help he wants |
| 12 | Manifest 595 vs phone 609 | ❌ | ❌ | ❌ | ❌ | |
| 13 | CAT rings twice Sunday 08:00 | ❌ | ❌ | ❌ | ❌ | |

**Honest score: 0 of 13 verified, 0 installed, 4 partly fixed and unit-tested on an unbuilt branch.**

## 3. Where learning fails to change decisions 🧠➡️❌

Each of these is a place where Skye *measures* something and then decides as if she hadn't. File:line is at
b1574d8.

1. **StudentHead can't train, so its shadow never runs.** `StudentHead.examples` (`ai/StudentHead.kt:108`) keeps
   only labels whose kind is in `LabelBook.KINDS` (`ai/LabelBook.kt:187`, kinds-v1). Since the `acts-v1` prompt
   (`ai/MessageMind.kt:58`), 486 of 487 waiting lines are acts (request, aside, …). The Dell copy has **12 labels
   in all** (27–31 Oct): 5 are "wrong, not a task" with no correct kind (dropped), and 7 are usable. MIN is 20 and
   live needs 150. `shadow()` returns early with no head, so "agrees with the model" has never been counted.
   ➡️ Pick one taxonomy for the head (or train one head per taxonomy). Then get labels in at 3 a day, which
   `HeadAsks` already supports.
2. **"Never lands" is bypassed by URGENT** (`brain/Policy.kt:88`). The `fixes` branch demotes the gym. Every other
   URGENT path still skips the learned land rate.
3. **Gym hour learned, then ignored on class days** (`sensors/Routine.kt:763`). `gymLearned` is used only when
   `freeDay`. On a class day the stated 06:00 wins. Most weekdays are class days, so the learned 17:30 never
   reaches them.
4. **Revision is judged only for the routine block, and only when "measurable"** (`brain/ContextEngine.kt:432-436`).
   The block judged is the routine item keyed `revision`. A *taken offer* ("Revise COSC 451") is likely a
   different item, so it isn't judged. And `measurable = studyMinutesToday.isNotEmpty()` comes from **screen
   usage**, not place, so 4 h 25 at Hillside with the phone away counts as "nothing could be seen". The phone log
   has only **5 `BlockJudged`** in 15 days. Likely cause on both counts; the first test in M-A proves or kills it.
5. **`offers_made` counts pushed offers only** (`brain/DayCounts.kt:49`: `INTERVENTION_SHOWN` with `suggest:`).
   Offers shown as HOME cards (`launcher/HomePage.kt:535`) never write that event, so you get taken > made and
   any take-rate is garbage.
6. **Prediction review is an on/off switch, not learning** (`brain/PredictionReview.kt`). Three misses put a kind
   on probation, which hides it. The transition table that made the misses is unchanged, so it makes them again
   when it comes back ("3 different misses in a row" ×5 this week). 15 days of phone log: 31 wrong vs 16 confirmed.
7. **The Dell's leave-in-15 model is 3× overconfident, and that's fine for now.** It's shadow-only
   (`server/app/learning/mobility.py`, `calibration()` gates). This is the design working: it's measured and it
   steers nothing. Keep it that way.

Also worth knowing: in the phone's event backup, **1,616 of 4,901 rows (33%) are Recovery* noise** (attempted /
failed / escalated). That pushes real outcomes out of the capped backup. It's the first memory-compression target
(§7).

## 4. Engineering plan 🛠️

One milestone per session, each closed only by its device tests (§5).

**P0: dependable** (makes her feel broken)

| Id | Work | Done when |
|---|---|---|
| P0.1 | One clock per activity: a single `ActivityClock` read for bed, wake, gym and class by routine, sleep-now, coach, wake nudge, HOME, brief and Dell. Brian picks the bedtime rule once | Dump prints one time per activity, and every surface shows that time |
| P0.2 | Close the URGENT bypass: never-lands applies to everything except alarms, confirmed classes and real deadlines < 2 h. Daily push budget (e.g. 6) and at most one charge-now an evening, shown on /skye | A day's pushes ≤ budget in the event log |
| P0.3 | No flip-flops: merge the `fixes` latches, plus a unit seam so they're testable without Room | Simulated 10 Nov gym and class traces end ATTENDED/DONE |
| P0.4 | Missing ≠ empty: every read carries `fresh / stale(age) / unavailable`; no rule may treat unavailable as "nothing happened" (this is also bug 4 above) | A screen-off Hillside block is "unknown", never "not seen" |
| P0.5 | Reminders: one deadline gives one set (dedupe by deadline id); diagnose the 38-min alarm | CAT test below |
| P0.6 | Dell hearing: Always-on VPN (Brian), Docker without login, manifest = installed build, guardian skips the nightly judge after a GPU event | Gap hours < 10% for a week |

**P1: learning that's honest**

| Id | Work |
|---|---|
| P1.1 | Credit wins: judge any study block (routine *or* taken offer) from **place** (Hillside/library dwell) when usage is unavailable; credit gym from `GymConfirm` |
| P1.2 | Offer accounting: one `OfferMade` event at the moment an offer is shown on any surface; outcomes are taken / declined / ignored / expired. Recompute land rates only after that |
| P1.3 | Free slots exclude accepted events, his own blocks, time he's away, and time before his usual wake (a rule in `FilmSlots`/`DayOptimizer`, tested by `DaySimulationTest`) |
| P1.4 | Chat extraction: reject date/venue/greeting titles, years > 12 months out, one event per (day, time), forwarded text read once (hash), "expires in N days" means due in N days |
| P1.5 | Misses re-weight: a reviewed confusion (A→B predicted, C seen) decays that transition's count instead of hiding the whole kind |
| P1.6 | StudentHead fed: one taxonomy; 3 HeadAsks a day; a held-out set split **by time and by forwarded-text hash**, not by line hash alone |

**P2: personal intelligence** (only after P0 and P1 hold for two weeks): the behaviour model (§6), then
recommendation ranking from the clean P1.2 outcomes, then a temporal model only past the data threshold in §6.

## 5. Minimum real-device tests 📱

No item is "done" until its row passes **on the TECNO, with the build number recorded**, and the event log or
`dumpsys … WatchLinkService` output is saved in the report.

| # | Test | Pass |
|---|---|---|
| D1 | **Gym at his hour**: go to the gym unplanned at ~17:30 on a class day | No "due" while there; STARTED → DONE with no MISSED; next class-day gym offer is at his learned hour |
| D2 | **Class walk-away**: attend a class, leave 20 min before the end | IN_CLASS → ATTENDED, never MISSED |
| D3 | **Revision with phone in pocket**: take a revision offer, sit 2 h at Hillside with the screen off | `BlockJudged seen=true`, `blocks_done ≥ 1`, `offers_made ≥ offers_taken` |
| D4 | **One bedtime**: at 22:00 and 01:00 read HOME, brief, sleep card, Dell `/skye` | Same bedtime everywhere; no "sleep now" > 60 min after it |
| D5 | **Quiet day**: a normal weekday | Pushes ≤ budget; ≤ 1 charge-now; alarms all on time (±1 min), logged |
| D6 | **Dell down**: stop the server for 2 h | Alarms and class states unchanged; outbox drains to 0 on return; nothing lost |
| D7 | **Alarm stacking** (P0.5): two alarms 10 min apart, leave the first screen up | Second fires on time |

## 6. The smallest useful neural behaviour model 🧪

**The data reality first.** In 15 days the phone logged **54 arrivals, 28 offer decisions, 5 block judgments,
47 judged predictions**. That's about 4 transitions a day, or ~120 a month. A neural net with no constraints will
memorise that. CLAUDE.md's own anti-goal (n = 1, so overfit) applies.

**Model 0 (do first, not neural): fix StudentHead's feed.** It's already a one-layer softmax network and it's
already shadowed and held out. It just has no data (§3.1).

**Model 1: "Where will he be in 60 minutes?"** This one is chosen because it feeds two broken decisions directly
(free slots and gym time) and its labels are free: the phone records arrivals without asking him anything.

- **Inputs** (~30 features): hour-of-week as sin/cos, day kind (class / free / weekend / exam season), current
  place (one-hot, closed vocab), dwell minutes, previous place, minutes since last gym / study / class, class in
  the next 3 h, battery, charging.
- **Output:** softmax over his ~8 places plus "moving".
- **Architecture:** multinomial logistic regression as the baseline, and **one hidden layer of 16 units** as the
  neural candidate (~700 weights). It trains in milliseconds on the phone in Kotlin, like StudentHead. No P4
  needed.
- **Advisory only:** it may veto a free slot (P(away or studying) > 0.6) or nudge the gym hour. It never sets an
  alarm or a class state.

**Evaluation**

- **Prequential, time-ordered:** train on days < d, test on day d, roll forward. No random split. A forwarded or
  repeated line, or a repeated arrival, can't sit on both sides.
- **Baselines to beat:** (a) the current transition table (8/28 last week), (b) the "same hour last week" slot
  frequency, (c) "stays where he is".
- **Metrics:** top-1 accuracy, log-loss, Brier score, and **ECE** after temperature scaling fitted on the
  previous week only. A raw softmax max isn't a confidence.
- **Gate to leave shadow:** ≥ 150 judged predictions, top-1 ≥ baseline (a) + 10 points over the last 2 weeks,
  ECE ≤ 0.10, and no place where it's worse than (c) by > 5 points. Otherwise it stays shadow. That's the
  existing Dell `calibration()` rule, reused.
- **Outcome semantics kept separate:** dismissed ≠ disliked, taken ≠ done, ignored ≠ declined. A model target is
  only *seen at a place* (sensed) or *done* (judged), never a tap.
- **GRU or another temporal model:** not before ~1,000 judged transitions (≈ 8 months at this rate), and only if
  Model 1 with the "previous two places" features plateaus.

## 7. Tesla P4: what's real 🔬

**What the box is** (read today): Tesla P4, Pascal **GP104, compute capability 6.1**, 7,680 MiB, WDDM, driver
551.78 = **CUDA 12.4 maximum**, passively cooled. Ollama 0.33.3 over **Vulkan** holds `qwen3:4b-instruct-2507`
(3.2 GB VRAM, keep-alive 23 h). On the host, `python` is only the Store stub; Python lives in Docker.
Specifications from memory, to confirm on the box: ~5.5 TFLOPS FP32, **FP16 at 1/64 rate** (so mixed precision
is slower, not faster), INT8 dp4a, no tensor cores, no bf16.

| Question | Technically possible | Experimentally possible | Realistically useful here |
|---|---|---|---|
| Small classifiers / tiny MLPs (StudentHead, Model 1, message kinds) | ✅ | ✅ | ✅✅ **Yes**, and on CPU; the P4 isn't needed |
| Sentence-embedding + linear head for message kinds (`embeddinggemma` is already on the Dell) | ✅ | ✅ | ✅ Good candidate for the phone if exported small; benchmark vs StudentHead |
| QLoRA of qwen3 4B (Dell teacher) with HF transformers + PEFT + bitsandbytes NF4, fp32 compute | ✅ cc 6.1 is in range; needs a **cu124/cu126 PyTorch** (CUDA 12.8+/13 wheels are dropping Pascal) | 🟡 Fits ~8 GB at seq ≤ 512, batch 1, gradient checkpointing, **Ollama unloaded**; slow (hours for a few thousand examples, estimate) | 🟡 Only for one narrow task (message kind JSON) once there are ≥ 300 verified labels. Today: 12 |
| Unsloth, FlashAttention, vLLM, fp8 | ❌ need cc ≥ 7.0–8.0 | ➖ | ❌ |
| Full fine-tune or pretraining of any multi-billion model | ❌ on 8 GB | ❌ | ❌ |
| Merge a LoRA → GGUF → Ollama on the Dell | ✅ llama.cpp convert | 🟡 | 🟡 After the QLoRA proves a gain |
| Fine-tune Gemma 4 E2B for the phone and export `.litertlm` | 🟡 Needs Google's converter to support Gemma 4 and LiteRT-LM to load the result (**unverified**) | ❌ on 8 GB in practice | ❌ Not now |
| Logit distillation qwen3 (Dell) → Gemma (phone) | ❌ different tokenizers | ➖ | ❌ |
| Sequence/label distillation: the P4 writes labels, he verifies, the phone's small head trains | ✅ | ✅ | ✅ **This is the realistic teacher → student road** |
| INT8/INT4 quantisation for inference | ✅ already (q4_K_M, int4 litertlm) | ✅ | ✅ Already done |
| Pruning | ✅ | 🟡 | ❌ No speed gain without sparse kernels on Pascal or Mali |

**Safety first.** The P4 already hung once (LiveKernelEvent 141, inside the nightly judge) and 8B models BSOD
this box. A passive card in an OptiPlex needs airflow. Any training run logs `nvidia-smi` temperature, power and
throttle reasons every 10 s, stops itself at 80 °C, and never runs at the same time as the nightly judge.

**Compression ("Pied Piper", the real version).** Benchmark these, in this order, each with ratio, time,
memory and retained accuracy:

1. **Memory:** collapse Recovery* runs into one row with a count (33% of the backup today); dedupe the
   "already heard" event lines; keep the originals and their provenance. *Success:* backup rows −30% with zero
   outcome events lost.
2. **Sync:** gzip the outbox and backup payloads (JSON compresses well) and send deltas. *Success:* bytes −60%,
   same idempotency tests green, no change in what's recovered.
3. **Context:** the P4's prompts get only the relevant sections (the phone `Briefing` already does this).
   *Success:* tokens −40% with the golden-set and exam scores unchanged (±1).
4. **Model:** already int4. Next is distillation into small heads, not squeezing the LLMs further.

## 8. Vision board (one note) 🎨

Agreed: the launcher is the *interface*, not the product. The board should lead with **Personal Interface ·
Personal Intelligence · Personal Autonomy**, with the Quantum Lab on its own board. Not touched here; it's Canva
work for when Brian wants it.

## 9. ONE next milestone 🎯

**M-A "One truth, quiet, credited"** (P0.1 + P0.2 + P0.3 + P1.1 + P1.2). No neural work. It needs one decision
from Brian: the bedtime rule.

1. Build `integration-2026-11-12` (b1574d8 + week-review + fixes) once the review thread is done.
2. `ActivityClock`: one time per activity, read everywhere.
3. Policy: close the URGENT bypass; push budget; one charge-now an evening.
4. Latches with a testable seam; study and gym credited from place when usage is unavailable.
5. `OfferMade` on every surface.

**Tests:**
- Unit: Policy table (every urgency × never-lands × kind); ActivityClock gives one answer for each of the 7
  surfaces; latch traces from 6 and 10 Nov replayed; a revision block with no usage but 2 h at Hillside is
  judged seen; offers made ≥ taken.
- `DaySimulationTest`: pushes per simulated day ≤ budget; no MISSED after STARTED/IN_CLASS.
- Device: D1–D5 from §5, build number recorded, evidence in the report.
- Rollback: 609 kept as the rollback APK, and the manifest is updated only after D1–D5 pass.

Only after M-A holds for a week does **M-B** start: StudentHead fed (one taxonomy, 3 asks a day) and Model 1 in
shadow.
