# Both brains on the golden set — 2026-10-09

The same 70 lines, the same scorer (`README.md`). Held out = the 40 lines no prompt, example or
rule was tuned on.

| Reader | held-out kind | held-out wrong & confident | all kind | all fields | abstain (all) | p50 |
|---|---|---|---|---|---|---|
| Phone rules alone (`GoldenRulesTest`) — the 17 lines they decide | — | — | 17/17 | 43/44 | 2/17 | ~0 ms |
| Phone rules + Qwen3 0.6B on his TECNO (`DeviceBrainTest.goldenSet`) | **36/40** | **3/40** | 63/70 | 119/127 | 23/70 | 4.2 s (model lines) |
| Dell, qwen3:1.7b on the P4 | 31/40 | 4/40 | 55/70 | 114/127 | 0/70 | 1.1 s |
| Dell, qwen3:4b on the P4 (serving today) | 27/40 | 9/40 | 53/70 | 109/127 | 0/70 | 2.5 s |

Details: `server/evals/messages/results.md` (the Dell, with every miss); the phone's per-line log is
`adb logcat -s JarvisGolden` after `am instrument -e class com.jarvis.app.ai.DeviceBrainTest#goldenSet`.

What the numbers say (read, not tuned on):
- **The Dell never abstains.** Its model leaves confidence at 0.5 and `checked()` keeps it, so every
  wrong kind it gives is one `applyModel` would act on — 9 of 40 held-out lines for the 4B. The phone
  says "not sure" (0.3) when its rules cannot back the model's word, and abstaining on a line that
  allows it counts as right; that, not a better model, is most of the phone's lead.
- **The 1.7B beats the 4B** on held-out lines (31 vs 27, 4 vs 9 wrong-and-confident) at half the time.
- The 4B's misses are class changes read as `confirm` or `fyi` (`checked()` drops a move with two
  clocks in the line and no time from the model); the phone's are promotions and requests read as
  `ask` (a direct chat counts as "to him").
- Phone model lines took 4–8 s each; a 70-line run takes ~6 minutes and Transsion's memory manager
  killed the first attempt (signal 9 at ~5 min) — the test now logs line by line.

## Update — the Dell marks a reading its line does not back as unsure (2026-10-09, M5)

`checked()` now asks the line, as the phone's rules ask theirs: a move needs a move word and a time, a
cancel a word for "off", a venue a room, a confirm a word for "on", a task words to him, an ask a
question or a direct chat. A reading its own words do not back keeps its kind at confidence 0.3, which
`applyModel` does not act on. Built from the phone's rules, not from the held-out lines.

| Reader | held-out kind | held-out wrong & confident | p50 |
|---|---|---|---|
| Dell, qwen3:4b (serving) | 27/40 → **32/40** | 9 → **1** | 2.3 s |
| Dell, qwen3:1.7b | 31/40 → 31/40 | 4 → **1** | 0.6 s |

The 4B stays the reader (one more held-out line right); the 1.7B is the fallback that is nearly as good
at a quarter of the time. qwen3:8b could not be measured: the download from Ollama's store ran at
~100 KB/s and stalled at 0 of 5 GB, so it was stopped — it needs a night on this link.

