# Report for ChatGPT: how Skye could read messages better (2026-10-27)

Branch `msg-reading` (off `fixes-2026-10-27`). Research and prototypes only: **no app or server
behaviour changed, nothing installed on the phone or the Dell, nothing phone-tested.**

## What changed in the repo

| File | What |
|---|---|
| `shared/evals/messages/convo.jsonl` | New eval slice: 22 synthetic one-to-one chats (10 dev, 12 held out) with Brian's own lines marked `from: "me"`, and the plan (day, clock) a person would put in his week, or none. Shapes: he proposes, they propose and he agrees, negotiated times, tentative, declined, made then cancelled, Swahili clock (saa nne = 10:00), "in an hour", past events. No real message or name. |
| `server/evals/messages/convo.py` | Its validator and scorer (`validate`, `score <readings.jsonl> --name ... [--blind]`). Counts plans found, plans right (day and clock, 30 min slack), false plans, and how many plans only his own lines hold. |
| `server/tests/test_convo_eval.py` | 3 tests: well formed, his lines hidden in the notification view, scoring as documented. |
| `docs/research/message-reading/` | The prototypes: `head_proto.py` (tiny classifier), `head_cv.py` (threshold picked on dev only), `dateparser_check.py`, and `synthetic-train.txt` (127 hand-written training lines, Swahili/Sheng/English, after the held-out leak filter dropped 4). Need `scikit-learn` and `dateparser` (not server dependencies; not added). |

Tests: `uv run pytest -q tests/test_convo_eval.py` → 3 passed. `uv run ruff check .` → clean.
`uv run python -m evals.messages.v2 validate` → 270 lines, 148 held out, 0 problems (unchanged).

## What was measured (in the cloud sandbox, not on the phone)

1. **Half the plans are invisible today.** In the convo slice, 8 of 17 plans are held only in
   Brian's own lines. `JarvisNotificationListener.conversation()` drops lines with no person (his
   inline replies), and replies typed inside WhatsApp never reach a notification at all. A reader
   that only hears notifications can reach at most 9/17, whatever the model. (The Peggy miss.)
2. **dateparser is worse than Skye's own time code.** On the 76 dated and 52 timed lines of the v2
   set, `dateparser` (en+sw) got dates 60/76 and times 22/52, with wrong-year answers ("9am Friday"
   → 2027-09-06) and no Swahili clock ("saa tisa" = 15:00). The phone's rules already get 315/321
   held-out fields right. Do not adopt it. Duckling has no Swahili time grammar either.
3. **A tiny head plus synthetic data nearly matches the big readers.** Char 2–5-gram + word TF-IDF
   and logistic regression (the same idea as `StudentHead.kt`, ~1 ms, no model):
   - trained on the dev lines only: held-out kind 120/148 (= the Qwen 0.6B fallback);
   - plus the 127 synthetic lines: **126/148**, 1 missed class change, 4 junk tasks
     (P4 4B: 122/148; Gemma 4 E2B: 137/148).
   - As a second opinion: a confidence bar of 0.9 picked by 5-fold CV on dev (98% precise there).
     On held-out, the head is ≥0.9 sure on 4 of Gemma's 11 misses (m036, m061, v078, v081) and
     right on all 4; it is never ≥0.9 sure on a line it gets wrong. Gemma + head override ≈
     **141/148, cost ≈13 vs 21**. Caveat: Gemma's per-line readings were rebuilt from the misses
     listed in RESULTS.md, not a raw readings file; confirm with a real `DeviceBrainTest.v2Set` run.
4. EmbeddingGemma could not be tried: Hugging Face and Ollama's registry are blocked from the
   sandbox. It has to be measured on the Dell.

## Open issues / not done

- Nothing here runs on the phone yet; the head override is a proposal, not code in the app.
- The convo slice has no runner for the P4's `/messages/plan` (built by the "Dell setup" thread);
  that thread owns `plans.py`, `MessageIntake.kt`, `ChatPlans.kt`, `JarvisNotificationListener.kt`.
- Seeing his outgoing lines through the Accessibility service changes that service's promise
  ("nothing on the screen is kept") and needs Brian's OK.
- 22 chats is small; it should grow from his real chats (exported, labelled by him) without
  copying them into the repo.

The ranked plan is in the project's doc "Skye message reading: research and plan".

## Update 19:55: Brian said yes to both (Accessibility capture of his WhatsApp lines, EmbeddingGemma on the Dell)

- Added `docs/research/message-reading/embed_head.py`: numpy + httpx only (already in the server venv), calls
  Ollama's `/api/embed` with EmbeddingGemma's classification prompt, trains a balanced softmax head on dev +
  synthetic lines, scores the 148 held-out lines. Checked here only with `--fake` (hashed n-grams, 117/148)
  because Ollama's registry is blocked from the sandbox; the real run is on the Dell (not done yet).
- The Accessibility change is handed to the "Dell setup" thread, which owns the phone code. Not built or phone-tested.

## Update 20:08: EmbeddingGemma measured on the Dell (run by the "Dell setup" thread, msg-reading at 4ebcc21)

| Head on held-out (148) | kind right | junk tasks | missed class changes |
|---|---|---|---|
| EmbeddingGemma, 768 dims | 121 | 1 | 7 |
| EmbeddingGemma, 256 dims | 117 | 0 | 8 |
| char n-gram head (head_proto.py) | **126** | 4 | **1** |

The embedding head loses to the char n-gram head, mainly on class changes (7–8 missed against 1): a
sentence embedding blurs "434 moved to 3pm" and "434 today in R201" together, while n-grams keep the
words that tell them apart. Decision: EmbeddingGemma is not brought to the phone for reading (plan step 6
closed). A frozen embedding + linear head is the cheapest form of it; SetFit-style fine-tuning could
change this, but is not worth its cost while the n-gram head wins for free. The model can stay on the
Dell for memory search (`EMBEDDING_PROVIDER=ollama`), where it was already the opt-in embedder.
