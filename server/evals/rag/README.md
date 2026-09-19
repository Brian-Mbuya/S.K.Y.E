# RAG benchmark

The Phase 5 exit gate. Four numbers, reported separately, because they fail for
different reasons and are fixed by different work.

## Format

`benchmark.json` — one JSON file, edited by hand, versioned in git.

```json
{
  "id": "a000",
  "question": "What are the scheduling details and duration for the COSC 434 exam?",
  "answerable": true,
  "expected_key_points": ["The exam duration is 2 hours."],
  "expected_documents": ["COSC 434.pdf"],
  "expected_pages": [1],
  "unit": null,
  "doc_type": null,
  "notes": "",
  "approved": false,
  "source": "suggested"
}
```

`approved` is the only field that decides whether a case counts. A question
drafted by a model is a **candidate**; scoring against it would be measuring
the system against its own guesses. The runner skips anything unapproved and
says so.

For `answerable: false` cases, leave `expected_documents`, `expected_pages` and
`expected_key_points` empty — expecting a citation for a question with no
answer would score a correct refusal as a failure. `validate` enforces that.

## Commands

Run inside the server container, which has the database and the key:

```bash
docker compose -f docker/docker-compose.yml --env-file server/.env exec -T server uv run --no-sync python -m evals.rag suggest
```

```bash
docker compose -f docker/docker-compose.yml --env-file server/.env exec -T server uv run --no-sync python -m evals.rag validate
```

```bash
docker compose -f docker/docker-compose.yml --env-file server/.env exec -T server uv run --no-sync python -m evals.rag run
```

Two flags on `run` exist for the retriever alone. `--retrieval-only` scores
hit@k and nothing else — it needs embeddings, not the model, so it is what to
run on a host with no key and a slow CPU. `--scan-all` scores every chunk
instead of the index candidates (the pre-M8 path); the two must agree on a
corpus smaller than the candidate cap and may differ above it, and the diff is
the cost of pruning. From `server/` on the host:

```bash
uv run python -m evals.rag run --retrieval-only
```

```bash
uv run python -m evals.rag run --retrieval-only --scan-all
```

`suggest` drafts candidates from the real corpus and writes
`candidates-review.md` to read. It never touches a case you have already
approved. `run` writes `results.json` and `results.md`.

## The four metrics

| Metric | Question it answers | A miss means |
|---|---|---|
| Retrieval hit@k | Was the right page fetched at all? | chunking or embeddings |
| Key-point coverage | Did the answer say what the material says? | prompting or model |
| Citation correctness | Does the cited page support the claim? | the worst failure — a plausible answer on the wrong source |
| Abstention | Did it refuse when the material cannot answer? | not grounded, just lucky |

Coverage is judged by the cheap model, because "did this answer make this
point" is not a substring test. The report says so; the other three are
mechanical.

## Writing cases for exam papers

A past paper contains questions, **not** answers. Asking one of its exam
questions and grading against an invented answer rewards hallucination and
punishes a correct refusal — the exact inversion of what this measures. For
papers, ask what the paper itself answers: what a question asks, what it is
worth, the rubric, which topics appear. The suggester does this automatically
for `past_paper`, `cat` and `exam` documents.

A benchmark over lecture notes measures something different and more useful —
whether Jarvis can answer a subject question from your own material. That needs
notes in the corpus.

## Two benchmarks, measuring different things

**`benchmark.json` — the technical RAG benchmark.** Exam papers, programme
documents, the roadmap. It measures whether retrieval finds the right page and
whether citations point at it. It does **not** measure whether Jarvis can teach:
a past paper contains questions, so the best it can test is metadata and
structure.

**A subject-learning benchmark — not built yet.** Once lecture notes are in the
corpus, a second set should ask what the material *teaches*: explain a concept,
compare two ideas, work through a definition. That measures something the first
one cannot, and a good score on one says nothing about the other. Keep them
separate rather than merging them into an average.

## Near-duplicate documents break citation scoring

Five sittings of the same exam paper all say "TIME: 2 HOURS" and "answer
Question One and any two others". A question about that is genuinely answered by
all five, so which one an answer cites is arbitrary — but a case drafted from
one page names only that page.

When that happens, the fix is in the benchmark, not the system: list every
document that genuinely carries the fact in `expected_documents`. Reserve
single-document expectations for facts that really are specific to one paper,
like its date — and word those questions so they identify which paper.

Tuning the retriever against a case like this optimises for an arbitrary choice
and teaches you nothing.
