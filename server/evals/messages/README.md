# The Dell's message reader on the shared golden set

The set, its rules and its metrics live in `shared/evals/messages/` (one file for both brains).
This runner reads every line through the real path — `_render` → the configured model →
`checked()` — without `understand()`'s cache, budget or database writes, and appends a section
to `results.md`.

```
uv run python -m evals.messages validate
uv run python -m evals.messages run                                   # the serving extraction role
uv run python -m evals.messages run --model ollama_chat/qwen3:1.7b    # same params, another model
```

Needs the database (for the `models` rows) and the model's endpoint; on the Dell set
`OLLAMA_BASE_URL=http://127.0.0.1:11434` (Windows resolves `localhost` to `::1`, where Ollama is
not listening). `--model` overrides the role for the run only; the rows are never edited.
Opt-in, never on the push gate (it needs a GPU and minutes). `MANIFEST.json` freezes the set's hash.
