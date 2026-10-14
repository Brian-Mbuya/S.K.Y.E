# The P4 reading his days (the reflection eval)

Brief v2, milestone 2 (2026-10-14): pick the reflect role's model by how it reads Brian's days, not
by its size. Each day goes through the real path, `render` → the model → `vouch`, as
`reflect_one` reads it, without the backlog, the budget or database writes.

```
uv run python -m evals.reflection validate
uv run python -m evals.reflection export --out B:/JarvisAI/evals/digests.jsonl
uv run python -m evals.reflection run --real B:/JarvisAI/evals/digests.jsonl            # serving reflect role
uv run python -m evals.reflection run --real B:/JarvisAI/evals/digests.jsonl --model ollama_chat/qwen3:8b
```

On the Dell set `OLLAMA_BASE_URL=http://127.0.0.1:11434`. `--model` overrides the role for the run
only; the `models` rows are never edited. Opt-in, never on the push gate (it needs the card and
tens of minutes). `tests/test_reflection_eval.py` checks the scoring on every push.

## The days

- `fixtures.jsonl`: ten synthetic days in his shapes (class days, a Saturday sleep-in, an unnamed
  place, the field, a club evening, thin days). Seven have a plain answer for one open key; two are
  thin and should get no guess; one keeps the old digest shape (every open question listed) to
  measure guesses filed under the wrong kind of day.
- His real days: exported from `day_digests` to a file **outside the repo**, as the message corpus
  is. What each model said about them goes beside that file (`reflections-<model>.md`), never here.

## The numbers

Per model, over every day read `--repeat` times (3 by default):

| column | what it counts |
|---|---|
| sentences_kept | summary sentences `vouch()` keeps (every time and number from the day) |
| empty_summary | runs where nothing of the summary survived |
| block_as_stay | runs that said a block of the clock as a stay ("at home from 08:00 to 12:00") |
| guesses_kept | guesses `vouch()` keeps: an open key this day speaks to, a listed value |
| wrong_day | guesses filed under another kind of day ("band:classday|…" on a Saturday) |
| plain_answer | synthetic days only: the guess the day makes plain was made |
| restraint | synthetic thin days only: no guess was kept |
| consistent | days whose kept guesses were the same on every repeat |
| p50_s, p95_s | seconds per day |

Under each table: how much of the model sat on the card (Ollama's `/api/ps`) and the card's peak
temperature, memory and power while the run went (`nvidia-smi` every two seconds).

Usefulness is measured live, not here: how often he takes the P4's guess on Skye's questions.
