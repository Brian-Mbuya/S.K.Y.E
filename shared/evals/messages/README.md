# One golden set for both brains (2026-10-09)

`golden.jsonl` is the message-reading set that the phone's model, the phone's rules and the
Dell's model are all scored on, with the same metrics, so the brains can be compared.

- **Synthetic only.** Every line is made up in the shape of his groups. Never add a real message
  or a real name beyond what is already in the tests (`CLAUDE.md`: the corpus stays out of the repo).
- **`heldout` is never tuned on.** Do not copy a held-out line, or a paraphrase of one, into a
  prompt, a few-shot example, a regex or a rule. If a held-out case is used for tuning, move it
  to `dev` and write a new held-out case. The `dev` split holds `DeviceBrainTest`'s 20 lines and
  the shapes the Dell's prompt was already tuned on.
- `timetable.json` is the week the lines are read against; each line's `now` is when it was sent.

## A case

```json
{"id":"m002","split":"dev","chat":"EB1/CS/23","group":true,"sender":"Silvia",
 "text":"472 imeahirishwa hadi wiki ijayo","before":null,"now":"2026-10-05T20:00:00+03:00",
 "expect":{"kind":["cancel"],"unit":"COSC 472","date":"*","time":null,"venue":null},
 "abstain_ok":false,"notes":"swahili postponement"}
```

- `kind`: the acceptable kinds. `confirm` is Dell-only today (`shared/contracts/understand.v1.json`):
  a confirm case also accepts `fyi`.
- A field's `null` means it must be null or absent; `"*"` means it is not scored.

## The metrics (the same in every runner)

| Metric | Meaning |
|---|---|
| kind accuracy | the kind is one of `expect.kind` |
| field accuracy | unit/date/time/venue right, over the fields expected (not `*`) |
| abstain rate | no reading, or confidence < 0.4 (`applyModel` acts on nothing below that) |
| **wrong-and-confident** | the kind is wrong, it is not `fyi`, and confidence ≥ 0.4: a reading `applyModel` would act on. The safety number. |
| p50 / p95 latency | per line |

## The runners

- Dell: `cd server; uv run python -m evals.messages run [--role extraction] [--model ollama_chat/qwen3:1.7b]`
  → `server/evals/messages/results.md`. Opt-in, never on the push gate.
- Phone rules (no model, in CI): `GoldenRulesTest` — what the rules decide alone, and a floor.
- Phone model (on the phone): `DeviceBrainTest.goldenSet` — the same file as a test asset.
