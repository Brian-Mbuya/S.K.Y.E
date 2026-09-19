# ADR 0011 — Local models for background roles, hosted for the interactive one

Status: accepted (2026-09-10)

## Context

Gemini is charged per call and the bill is driven by volume, not by the calls
Brian notices. Memory extraction runs in a `BackgroundTask` after **every**
turn; embeddings run per message and per document chunk. The interactive chat
turn — the one where latency is visible — is a small share of the calls and the
only one where speed is worth paying for.

Ollama was installed on this host with `qwen3:1.7b` and `qwen3:4b`. Measured on
the actual machine (i3-8100, 15.8 GB RAM, CPU only):

| | cold load (HDD) | cold load (SSD) | warm tok/s | 120 tokens |
|---|---|---|---|---|
| `qwen3:1.7b` | — | 8.4 s | 7.8 | 15.8 s |
| `qwen3:4b` | **77.8 s** | 13.6 s | 3.8 | 32.3 s |

The models had been installed on `B:`, which is a WD5000AVDS — a 5400 rpm
mechanical disk. `C:` is an Intel SATA SSD. Loading the 4B model from the HDD
took 78 seconds, which alone nearly exhausts the 100-second interactive budget
in ADR 0009.

## Decision

**Models live on the SSD.** `OLLAMA_MODELS=C:\JarvisAI\models`, and
`OLLAMA_KEEP_ALIVE=30m` so a working session pays the load once rather than
every five minutes. The Ollama application itself stays on `B:` — the binary is
read at startup, the weights are read on every cold load, and only the second
one is worth SSD space.

**Local runs the background roles; hosted runs the interactive one.** At 3.8
tokens per second a 200-token answer takes nearly a minute, so a local model
cannot serve `default` without making Jarvis unusable — the exact complaint
this work exists to fix. But extraction has nobody waiting: 10–15 seconds in a
background task is free, and it happens after every single turn.

So `extraction` → `ollama_chat/qwen3:1.7b`; `default`, `cheap` and
`multimodal_ocr` stay on Gemini for now.

**The switch is a row, not a code change.** `provider.py` already splats a
model row's `params` into LiteLLM, so `api_base` reaches Ollama from the
`models` table. This keeps the V3 rule intact: no model-string literal in
Python, and the choice is auditable in one place.

```sql
UPDATE models SET
  model_string = 'ollama_chat/qwen3:1.7b',
  params = '{"api_base": "http://host.docker.internal:11434",
             "timeout": 180, "instructor_mode": "json_mode", "think": false}'
WHERE role = 'extraction';
```

**Instructor's mode is configuration, because it is a fact about the endpoint.**
Instructor defaults to tool-calling. Hosted models do that well; asked for a
tool call, Qwen3 1.7B returned 1,835 tokens of reasoning about whether it should
call the tool, and no call. The same model answers a JSON-schema request first
time. `instructor_mode` therefore travels in `params` beside `api_base` and is
popped before LiteLLM sees it, since LiteLLM rejects unknown arguments. A typo
falls back to the default rather than taking structured output down with it.

`think: false` is set for the same reason: Qwen3 emits a reasoning channel by
default, and paying seconds for deliberation about a two-field schema is waste.

**The container reaches Ollama over `host.docker.internal`.** Verified, and it
works with Ollama still bound to loopback — Docker Desktop proxies it. Ollama is
**not** bound to `0.0.0.0`, so it is not exposed to the tailnet or the LAN.

## Consequences

* Memory extraction stops costing money. It is the highest-frequency model call
  in the system and now runs on hardware already paid for.
* Extraction latency rises from roughly a second to 10–15. Nothing waits on it,
  and a failure was already best-effort.
* Ollama must be running for extraction to work. It is best-effort, so a stopped
  Ollama loses extraction for that turn rather than the turn itself — but it
  will be silent, and that is worth a health check later.
* About 3.6 GB of SSD is committed to model weights.

## Not done, deliberately

**Embeddings stay on Gemini.** They are the other high-volume cost and moving
them is tempting, but embedding dimensions are fixed at index creation and the
standing rule is that every embedding row records `model_version` and re-embeds
A/B before cutover, never in place. Switching `EMBEDDING_PROVIDER` would leave
existing vectors silently incomparable with new ones — retrieval would degrade
quietly, which is worse than the bill. This needs a re-embedding migration and
an A/B on JarvisMemEval, not a config flip.

**`cheap` stays hosted.** It is used on paths where a user is waiting.

**No wallet or cost ledger.** Worth having, but it is a separate piece of work
and this ADR is about where the calls run.

---

## Update, 2026-09-15 — the key gate follows the row

The row was the switch, but four endpoints still gated on `settings.gemini_api_key`
before building a brain, and the self-knowledge probe reported "no model key
configured" as "no brain". A server whose every role was local therefore refused
to chat. That contradicted the decision above, so:

- `ModelSpec.self_hosted` is true when the row carries `api_base` — the same
  fact this ADR chose. `model_config.unavailable_reason(models, settings, role)`
  is the one rule: a hosted row needs the key, a self-hosted row does not.
  `/chat`, practice-paper generation, timetable preview, question extraction,
  the background extraction trigger and the capability probe all ask it.
- `/readyz` verifies self-hosted rows against the endpoint they name
  (`GET {api_base}/api/tags`) and demands the key only for the hosted rows, so
  the detail now says *which* role is blocked and why.

**Running `default` locally is permitted, and this is what it costs.** Brian
chose to run fully offline while waiting for a Tesla P4. Measured on the same
i3-8100 with `qwen3:1.7b` served from the SSD (Ollama 0.33.3, `think: false`):
6 s cold load, ~11 tok/s warm — but a Jarvis turn is prefill-bound, not
generation-bound. The system prompt plus 58 tool schemas is ~2,000 tokens, and
the 1.7B model **ignored the tools** at that size (`tool_calls=0`, 42 s) while
calling `list_units` correctly in 5 s when offered that one tool directly. A
deterministic route narrows it to one tool and gets the right answer, but still
pays two model rounds (call, then phrase): 58 s. So on CPU the interactive role
is correct on routed questions and unreliable on open ones, and every answer is
slow. `multimodal_ocr` stays hosted: a text model cannot read a scan, and
Tesseract already covers printed pages. Revisit when the GPU arrives — prefill
is where it helps most.

## Update, 2026-09-16 — extraction: the mode, the model, and what the eval says

Everything below is a row change; no pipeline code moved.

**`json_mode` is the wrong mode for a small local model on a long schema.**
On the real `COSC 473 Exam.pdf` (3 pages, 1,100 prompt tokens), `qwen3:1.7b`
under Instructor's `json_mode` returned a *valid, empty* `ExtractedPaper` after
204 s: every field has a default, so `{}`-shaped output passes validation.
`json_schema_mode` sends the schema as Ollama's constrained `format` (LiteLLM
maps `response_format.json_schema` → `format`), and the same model then
produced rows. The `extraction` row's `instructor_mode` is now
`json_schema_mode`. `qwen3:4b` under the *direct* constrained call emitted `{}`
in 2 tokens with `think: false` — the constrained grammar's shortest valid path
— but under Instructor's prompt-plus-schema it produced rows too.

**Both models fail the same way, and the eval says how.** Scored with
`evals/extraction` against the hand-read gold rows for that paper (17 rows,
provisional until Brian approves them):

| candidate | time | rows | subpart rows | pages right | marks read | segmentation F1 |
|---|---|---|---|---|---|---|
| `qwen3:1.7b` json_schema_mode | 74 s | 5 | 0 of 17 | 3 of 5 | 0 of 5 | 0.00 |
| `qwen3:4b` json_schema_mode | 328 s | 5 | 0 of 17 | 5 of 5 | 5 of 5 | 0.00 |

Neither splits a question into its lettered subparts, which the extraction
rule requires and the signals depend on; both emit one row per question. The
F1 cannot separate them, but the secondary numbers can: the 4B reads the page
and a mark for every row. **`extraction` → `ollama_chat/qwen3:4b`.** It is
4.4× slower and nobody waits on it. `default` and `cheap` stay on 1.7B.

**Integration finding, not fixed here.** `papers.extract_questions` /
`classify_questions` — the pipeline the review queue, topic signals and planner
read — has no production caller. Only `scripts/validate_phase6.py` and the eval
runner invoke it; the phone's `POST /documents/{id}/questions/extract` writes
the older M6a `questions` table. With subpart F1 at 0.0 on CPU models, wiring
it to the phone now would ship rows the signals cannot use. Make it
production-facing when the eval shows subparts being found, not before.

## Update, 2026-09-18 — extraction reads the print; the model is the fallback

The 0.00 above was the model's number. The papers are typeset to a house
style, so `app/academics/segment.py` now reads the print first — headings,
lettered subparts, roman items, bracketed marks, section rules — and
`extract_questions` uses that reading whenever it yielded marked rows, flagging
for review any question that does not add up (no total printed, a typo in the
heading, one part left unmarked). The model runs only when the print yields
nothing, or when the eval asks for it (`--model-only`).

Measured on the same gold rows, now three papers in three house styles (51
rows; COSC 473, COSC 464, COSC 451 supplementary — all still awaiting Brian's
approval):

| path | segmentation F1 | marks | pages | time |
|---|---|---|---|---|
| model (`qwen3:4b`, json_schema_mode) | 0.00 | — | — | 328 s |
| print (`segment.py`) | **1.00** | 100 % | 100 % | 0 s |

Across all 63 papers on this machine the print reads 46 with every question
adding up and a further 17 with marked rows that do not (the paper's own
omissions and typos) — those are kept and flagged, not guessed. None fell back
to the model.

**The interactive role was measured too.** With `default` on `qwen3:4b`, a
routed turn took 161.7 s, blew the 100 s interactive budget and was escalated
to a durable job — the lanes did their job, and the answer is that on this CPU
the 1.7B is the best model for anything a user waits on. So, until the P4:
`default`/`cheap` → `qwen3:1.7b`; `extraction` → `qwen3:4b` as the fallback
behind the segmenter; `multimodal_ocr` hosted.

The integration finding above still stands, but its condition is now met for
typeset papers: the eval shows subparts being found. Making the pipeline
production-facing is the next step, and a deliberate one.

## Update, 2026-09-18 (later) — the pipeline is production-facing

Done the same day, once the eval justified it. Three changes, no schema change:

- **Ingest reads the paper unasked.** `app/ingest/questions.py` is a stage
  after indexing: a `past_paper` or `cat` that finished OCR is read for its
  questions (print first, model fallback), classified onto the unit's topics
  when an approved list exists, and recorded on the ingestion job
  (`stage = "questions"`). Best-effort, like indexing: a failure is logged and
  never loses the pages.
- **The phone's rows are a projection, not a second extraction.**
  `questions/service.extract_questions` — behind
  `POST /documents/{id}/questions/extract`, which the app calls — now runs the
  past-paper pipeline and mirrors its rows into the older `questions` table
  (`"1a"` numbering), so the app's list/verify/attempt flow sees the same rows
  the signals and planner use. A verified row is a human's word and is never
  shadowed by a re-read. The two tables stay because `attempts` and the FSRS
  `review_states` key on `questions.id`; folding them is a migration for
  another day.
- **Jarvis can say what he read.** `GET /documents` and `GET /documents/{id}`
  carry `questions: {rows, needs_review, verified}`, and the reasoning loop has
  `get_papers_read(course_id)`: per paper, rows read, rows to check, rows
  confirmed, and a one-word status. The system prompt tells him papers are
  read on upload and to report those counts as given.

Live, on this host: `COSC 434.pdf` uploaded to a new unit → 20 rows with
subparts, marks and pages in the phone's list, 0.2 s through the endpoint, no
model call.

**`extraction` is back on the 1.7B (2026-09-19).** The 4B had been chosen for
paper extraction, but the print now handles that and the role's remaining
daily work is the memory pass after every chat turn — on which the 4B was
observed running a single call for 12+ minutes at 100 % CPU, slowing every
other request and the next turn. Roles until the P4: `default`, `cheap`,
`extraction` → `qwen3:1.7b` (`extraction` in `json_schema_mode`);
`multimodal_ocr` hosted. The 4B stays pulled for the GPU. One dev-loop caveat: uvicorn `--reload` restarts the process when
a file under `server/` changes and kills in-flight background tasks, so a
paper ingested during an edit can be left unread; production runs without
`--reload`, and the phone's extract endpoint re-reads any paper in 0.2 s.

**Profiles, and a hosted attempt (2026-09-19).** Moving roles between hosts
was a hand-written SQL update each time; it is now
`uv run python -m scripts.model_profile hosted|local`, with both profiles as
data in `scripts/model_profiles.json` (the seed rows and the ADR 0011 rows
respectively). Brian supplied a Gemini key for testing while the Dell has no
GPU: `/readyz` verified all four roles through it, but every generation call
returned 429 "prepayment credits are depleted" for that key's project, so the
table went back to `local` the same hour. The switch is one command once the
project has credit, and needs no restart.