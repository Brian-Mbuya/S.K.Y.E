# Build 628 on the phone, and the gap to Jarvis (12 Nov 2026, evening) 📱→🤖

Written for ChatGPT's review. Branch `integration-2026-11-12`. No code changed in this report: it is a device test,
a measurement, and a plan. Chat lines and contacts are not quoted.

## 1. Install and test ✅

**0.2.local.628** (code 1507074, commit b57c469, CI green) installed over 626 at 21:46 EAT. Data kept.

| Test, on the TECNO | How | Result |
|---|---|---|
| Still the launcher after update | `cmd role get-role-holders` | ✅ |
| Reminders before = after | Her dump, both sides of the install | ✅ identical |
| One card per CAT | TASKS page, screenshot | ✅ one "COSC 434 — CAT/test Sunday · due tomorrow" (three on 626) |
| List ends above the SKYE line | Scrolled TASKS page, screenshot | ✅ the last card fades out above the line; nothing shows through it |
| Selected text → Skye's bar | `PROCESS_TEXT` sent with "Cosc 472 CAT Friday 2pm" | ✅ bar opens over HOME, keyboard up, chips read **Deadline · COSC 472 · Fri · 14:00**. Closed without saving |
| Collision check | `AHEAD` in her dump | ✅ shows the DevFest → night out clash, marked "(noted)": Brian had tapped Noted, so the card on 626 reached him |
| Assistant gesture | — | ❌ not tested: the phone's assistant is still HiOS's own. His setting to change |

**Still wrong on 628 (seen in the same test):**
- A meeting set for **today 16:00** was still on TO DO at 21:48. Past meetings do not lapse.
- Her clock: `bed 21:30 · wake 05:00 · usual wake 04:55`, read at 21:47 while he was in a session until 22:30.
- "Assist with the project" and a task named after a group ("See COSC 434 GRO") are still there.
- The phone's sync queue: 842 writes waiting, the Dell not heard for 6 h 44 min (Tailscale off).

## 2. The battery, measured properly this time 🔋

`dumpsys batterystats --charged`, window 08:35 → 18:33 (9 h 58 min on battery, 5 h 32 min of it screen off).

| | |
|---|---|
| Discharged | **4,994 mAh of a 5,096 mAh battery in 10 hours** |
| Screen-off share | 1,070 mAh in 5.5 h ≈ 3.8% an hour |
| Skye's CPU | **2 h 23 min** |
| Skye's worker | **460 runs** (one every 78 seconds), 39 min of run time |
| Skye's GPS | 79 fixes, 6.5 min |

CPU time by app: Instagram 5 h 18 min, **Skye 2 h 23 min**, WhatsApp 47 min, ChatGPT 29 min. The phone's power
profile has no CPU cost figures, so Android prices Skye at almost nothing (39 mAh) and I cannot give her share in
mAh. On CPU time she is the **second heaviest app on the phone, three times WhatsApp, while doing nothing he can
see.** Instagram on screen is the larger drain; Skye is the largest one he gets nothing visible for.

Why 460 runs: the worker is enqueued from fourteen places in the code, including every notification that
arrives, the watch link, motion, and message intake. Each run rebuilds the whole context, and the model reads
lines inside it.

## 3. Skye against Jarvis, scored on what was measured 📊

| Jarvis | Skye tonight | Score |
|---|---|---|
| Never goes dark | A full battery gone in 10 h; Dell unheard for 7 h | 2/10 |
| Speaks rarely, and is right | 13 "charge now" yesterday; 0 of 174 nudges ever accepted | 2/10 |
| Joins facts | Since today: one collision card, and it reached him | 4/10 |
| Anticipates | Three of four predictors switched off | 2/10 |
| Knows his principal | Thinks he wakes at 04:55 and sleeps at 21:30 | 2/10 |
| Honest about what he can't see | Steps 0 and pulse 0 shown as fact (Health Connect is not bound) | 3/10 |
| Does exactly what he's told | Alarms, the bar, and now the bar from any app | 7/10 |
| Looks after himself | 27 recovery attempts a day, 23 fail, and she tells him | 3/10 |

About **3 out of 10**. The architecture is not the reason. Every low score traces to one of three things: she
burns the battery, she trusts bad inputs, and nothing she learns reaches a decision.

## 4. Bridging the gap on this hardware 🌉

The phone is a Helio G88 with 8 GB; the Dell has one Tesla P4. Jarvis-like behaviour does not need more than that,
because most of it is timing and judgment, not language. Seven moves, in order of what they buy.

1. **Batch the worker (battery, the biggest single win).** One context build per event *burst*, not per event:
   coalesce triggers for 60–120 s, and a 15-minute heartbeat, which is also WorkManager's own floor for periodic
   work. Target: under 100 runs a day instead of 1,100. Android already delivers the moments that matter without
   polling: she uses geofences and motion transitions; the Sleep API (accelerometer and light, reported every 10
   minutes, built for low power) would replace her guessing bedtime from screen touches.
2. **A sieve in front of the model.** 80% of the lines Gemma reads come back FYI or noise, at about 22 s of four
   cores each. Order of reading: rules → a tiny classifier → the 2.6 GB model only for what is left.
   Two candidates for the tiny classifier, both to be measured on the TECNO before either is adopted:
   - `StudentHead` as it is (hashed words, trains on the phone in milliseconds), once it has labels;
   - **EmbeddingGemma** (308 M parameters, under 200 MB of RAM when quantised by Google's figures) plus a linear
     head. The Dell already runs `embeddinggemma`, so the P4 can train the head overnight and ship a few kilobytes
     of weights. I found no published benchmark for that head on a phone this size; it is an experiment with a
     clear pass mark (beats the rules on held-out lines, under 0.5 s a line).
3. **Trust inputs in the right order.** His own stated times, then the phone, then the watch only when a night is
   new and longer than 3 hours. This one rule removes the 04:55 wake and everything hanging off it.
4. **Make "unknown" a value.** Health Connect not bound means steps are *unknown*, not 0. Jarvis says "I can't see
   your pulse; the watch isn't linked." It costs nothing and it is the trait people trust most.
5. **Finish the consequence pass.** It works on one case. Next: travel time between his known places (she has the
   medians), the hours before he usually wakes, money due before money arrives, and one answer beyond "Noted"
   ("not a clash") so she learns.
6. **Let the P4 do Jarvis's phrasing, off the clock.** Twice a day the Dell writes the one look-ahead sentence from
   facts Python has already checked; the phone shows it whenever it next syncs. No conversation, so the 60-second
   timeouts and the unreachable Dell stop mattering.
7. **Small function-calling model for the bar: not yet.** FunctionGemma (270 M) exists for exactly "words → one
   of my app's actions", but the one measurement I found is about **13 seconds a turn on a Pixel 8 Pro CPU**, a
   much faster phone than this one. Her rule-based bar answers at once. Revisit only if a measured run on the
   TECNO is under 2 seconds.

What I would not spend this hardware on: a bigger chat model, voice, or fine-tuning Gemma. None of them moves a
row in the table above.

## 5. What this means for the order

Milestone 1 (battery and presence) is now backed by a number, not a suspicion: 460 runs and 2 h 23 min of CPU in
ten hours. It should be next, and its first two items are moves 1 and 2 above.

## Sources

- [Android Developers Blog: low-power sleep tracking](https://android-developers.googleblog.com/2021/02/low-power-sleep-tracking-on-android.html)
- [Android Developers Blog: Activity Recognition's Transition API](https://android-developers.googleblog.com/2018/03/activity-recognitions-new-transition.html)
- [PeriodicWorkRequest reference (15-minute minimum)](https://developer.android.com/reference/androidx/work/PeriodicWorkRequest)
- [Introducing EmbeddingGemma](https://developers.googleblog.com/en/introducing-embeddinggemma/)
- [EmbeddingGemma paper](https://arxiv.org/pdf/2509.20354v1)
- [FunctionGemma model card](https://ai.google.dev/gemma/docs/functiongemma/model_card?hl=en)
- [Extending FunctionGemma for Practical On-Device Mobile Function Calling](https://arxiv.org/pdf/2609.25373)
