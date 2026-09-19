# Extraction eval (M6)

The measured half of M6. `scripts/validate_phase6.py` checks that extraction on
the synthetic pack produces the right *counts*; this scores extraction on real
papers against rows a human read off the page, and reports precision, recall
and F1 — the numbers the FYP write-up needs and the ones a prompt or model
change has to be judged by.

`app/questions/service.py` has an older, text-similarity `evaluate_extraction`
over the M6a `questions` table. This eval scores the live pipeline instead —
`past_paper_questions` and `question_topics`, keyed on (question, subpart) —
because those are the rows the review queue, the topic signals and the planner
read, and marks, page and topic are what they depend on.

## Format

`gold.json` — one file, edited by hand, frozen by `MANIFEST.json`.

```json
{
  "id": "cosc-473-exam",
  "filename": "COSC 473 Exam.pdf",
  "unit": "COSC 473",
  "notes": "",
  "approved": true,
  "source": "hand",
  "questions": [
    {"number": "One", "subpart": "a", "marks": 4, "page": 1, "topics": ["<topic id>"]},
    {"number": "One", "subpart": "b", "marks": 6, "page": 1, "topics": []}
  ]
}
```

- `number` and `subpart` are matched after normalisation: `"One"`, `"1"`,
  `"Q1"` and `"Question One"` are the same question; `"(a)"`, `"a."` and `"A"`
  the same subpart.
- One row per question or lettered subpart, matching the extraction rule. Roman
  sub-items (`i`, `ii`, `iii` under `1(a)`) are not rows of their own: they
  fold into their subpart and their marks are summed, so `1(a)` with three
  2-mark items is one row worth 6.
- `marks: null` means the row genuinely prints no mark of its own. The system
  leaving a *printed* mark blank is counted as missing, never as zero.
- `page` is the printed page; leave it null if you did not check.
- `topics` are canonical ids from the unit's approved taxonomy, primary first.
  An empty list measures nothing rather than scoring the row wrong.
- `approved` is the only field that decides whether a paper counts. A draft
  from `suggest` is the system's own output and stays unapproved until a human
  has corrected it.

## Commands (from `server/`)

```bash
uv run python -m evals.extraction validate
uv run python -m evals.extraction suggest "COSC 473 Exam.pdf"
uv run python -m evals.extraction run
uv run python -m evals.extraction run --extract
uv run python -m evals.extraction run --extract --model-only
uv run python -m evals.extraction run --freeze
```

`run` scores what the database already holds; `--extract` re-runs extraction
and classification first (needs the configured models; the local roles work).
`--freeze` records the gold hash and the current scores as the floor after a
deliberate, reviewed edit of `gold.json`.

## The numbers

| Metric | Answers | A miss means |
|---|---|---|
| `segmentation_precision` / `recall` / `f1` | Were the right question/subpart rows found? | precision: invented subparts; recall: merged or skipped ones |
| `marks_accuracy` | Over found rows, the printed mark exactly | mark parsing |
| `marks_missing_rate` | Over found rows with a printed mark, how many the system left blank — **may only fall** | the flagged-not-zero rule |
| `page_accuracy` | Over found rows, the right page | citations |
| `primary_topic_accuracy` | Over found rows with gold topics, the model's most confident topic is the labeller's first | classification |
| `topic_f1` | The full topic set, pooled | classification breadth |

Metrics are pooled over all approved papers (micro-averaged), and a metric no
paper measures is `null`, never 100%.

## Measurements (provisional until the gold papers are approved)

**2026-09-16, model path.** `COSC 473 Exam.pdf`, 17 hand-read rows, scored so
the model choice for the `extraction` role could be made from evidence (see
ADR 0011): both `qwen3:1.7b` and `qwen3:4b` under `json_schema_mode` emit one
row per question and no subparts — segmentation F1 **0.00** for both. The 4B
reads the right page and a mark on every row; the 1.7B does neither.

**2026-09-18, print path.** `app/academics/segment.py` reads the typeset paper
without a model. Three papers in three house styles (COSC 473, COSC 464, COSC
451 supplementary; 51 rows): segmentation F1 **1.00**, marks 100 %, pages
100 %, 0 s. `run --extract --model-only` still measures the model on its own.
The FYP's before/after is 0.00 → 1.00 on the same rows.

Since 2026-09-18 (later the same day) the pipeline this eval measures is the
production one: ingest runs it on every past paper (`app/ingest/questions.py`),
and the phone's `POST /documents/{id}/questions/extract` projects its rows.
`run --extract` re-runs the same code path the app uses.

## Two tiers

**Tier 1, on the push gate:** the scoring rules and the freeze
(`tests/test_extraction_eval.py`). No database, no model, reproducible to the
digit. Once a floor is recorded, the gate also asserts the stored extraction has
not fallen below it.

**Tier 2, on demand:** `run --extract` against the real database. It costs a
model call per paper and is how a prompt or model change is judged.
