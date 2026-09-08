# Phase 5 gate — RAG evaluation

Run 2026-09-08 against the live corpus, through the production retrieval →
generation → citation path. **Phase 5 is still open**, but for a smaller and
much better understood reason than last time.

## The four metrics

| Metric | Score | | Previous run |
|---|---|---|---|
| Retrieval hit@k (k=6) | **93%** | 26/28 | 89% |
| Key-point coverage | **92%** | 54/59 | 93% |
| Citation correctness | **64%** | 18/28 | 46% → 54% |
| Abstention | **100%** | 12/12 | 100% |

Benchmark: 40 approved cases — 28 grounded, 12 unanswerable. `a160`–`a171` are
still absent; their definitions have not reached the repository.

## The number that matters

Citation correctness is not one number. Split by whether the source document
has near-identical siblings in the corpus:

| | Citation | Retrieval |
|---|---|---|
| Documents with no duplicate family | **9/10** | **10/10** |
| The COSC 434 family — five sittings | **9/18** | 16/18 |

And split by whether the question says which paper it means:

| | Citation |
|---|---|
| Questions naming their paper | **4/5** |
| Questions that do not | 14/23 |

Every remaining COSC 434 failure is a question that does not identify which of
five sittings it is asking about. On material where that ambiguity does not
exist, citation correctness is 90% and retrieval is perfect.

## What changed

### Claim-level citation

The real fix, and a design change rather than a tune. Generation used to return
an answer plus a flat list of sources, so nothing tied a citation to the
sentence it supported and the prompt could only *ask* for restraint.

It now returns claims, each bound to the passages carrying that statement:

```
{"claims": [{"text": "The exam lasts two hours.", "passages": [1]},
            {"text": "Question One is worth 30 marks.", "passages": [2]}]}
```

The bibliography is derived from those bindings. A passage no claim points at
never becomes a source, so over-citation is structurally impossible rather than
discouraged. The rendered answer still reads as prose — the structure is
underneath it. `QaResponse.claims` exposes the bindings; `QaResponse.sources`
remains the union for callers that want a plain bibliography.

The anti-over-citation prompt is kept, but nothing now depends on it.

### Near-duplicate grouping

Detected at ingestion by content shingling — five-word runs, Jaccard — with no
knowledge of filenames, doc types or courses. A document joins the group of
anything it duplicates; both originals are kept, separately inspectable, with
their own pages and provenance. Nothing is merged or deleted.

**The threshold is 0.85, and the corpus is why.** Measured pairwise:

| | |
|---|---|
| `COSC 434 (2).pdf` vs `(3).pdf` | **0.91** — one paper scanned twice |
| `Exam Draft` vs `(1).pdf` | 0.79 — a draft and its final version |
| `COSC 434.pdf` vs `(2).pdf` | 0.77 — a 2023 sitting reusing the 2021 questions |
| anything unrelated | 0.03 |

Everything from 0.7 to 0.8 is a *family* of papers sharing a question bank while
disagreeing about the date, the page count and the marks — exactly what gets
asked about. My first threshold of 0.75 sat inside that band and grouped the
draft with the final paper, which would have hidden one of them from every
search. 0.85 sits above the family and below the copy.

Applied to the live corpus it grouped **one** pair: `(2).pdf` and `(3).pdf`.
Both remain in the database and both remain citable.

Retrieval counts a duplicate group as one source when filling its six slots, so
two scans cannot take two slots for the same sentence — but a group member is
still admitted where its page diverges materially from one already chosen. The
papers may be identical for four pages and differ on the fifth, and that fifth
page is what someone is asking about.

### Titles count as content

`according to COSC 434 (2).pdf` is the only signal that separates two otherwise
identical scans, so the document title now joins the chunk text in the lexical
ranking. General: people say "in my compilers notes" too.

### Five questions now name their paper

`a000`, `a030`, `a031`, `a090`, `a091`. `a031` and `a091` accept both pages,
because the Section B claim genuinely spans them — `SECTION B (Answer any TWO)`
and Question Two's marks are on page 1, Questions Three to Five on page 2.

Four of the five now pass. (An earlier version of this report said Section B's
marks were only on page 2; the header and Question Two are on page 1.)

## The remaining 10 failures

| Case | Category | Why |
|---|---|---|
| `a001` | citation | "the instructions for answering questions" — which paper? Cited three. |
| `a011` | citation | "page 2 of this exam paper" — "this" refers to nothing. |
| `a020` | citation | "the total mark allocation for Question Five" — of which sitting? |
| `a021` | retrieval, citation | "Which exam paper is this page from" — unanswerable as written. |
| `a031` | citation | Names its paper, but retrieval returned only page 2 of it, so the model correctly refused. |
| `a041` | citation | "the questions on this page" — which page, in which paper? |
| `a070` | citation | "the COSC 434 exam" — five of them. |
| `a071` | retrieval, citation | "this exam paper" — unnamed. |
| `a081` | citation | "the exam" — unnamed. |
| `a131` | coverage | The roadmap does not state where to save itself. Genuine benchmark defect. |

Eight of these are the **same defect** already fixed in the five named cases.
`a031` is the one real system issue left: the duplicate-group collapse kept
`(3).pdf` page 1 over `(2).pdf` page 1, so the paper the question named was
only half retrieved and the model — correctly — declined to answer.

## What I have not done, and why

Rewriting those eight questions is benchmark ground truth, and ground truth has
been yours to approve since this suite was built. The proposed rewrites follow
the same pattern as the five:

| Case | Proposed |
|---|---|
| `a001` | According to COSC 434 (1).pdf, what are the instructions for answering questions and the point value for Question 1? |
| `a011` | According to COSC 434 (1).pdf, what broad topics are covered by the questions on page 2? |
| `a020` | According to COSC 434 (1).pdf, what is the total mark allocation for Question Five and how is it distributed across its subsections? |
| `a021` | According to COSC 434 (1).pdf, which page of the paper is Question Five on, and is it the final question? |
| `a041` | According to COSC 434 (2).pdf, what technical topics are covered by the questions on page 2? |
| `a070` | According to COSC 434 Exam Draft.pdf, what are the instructions and time duration for the exam? |
| `a071` | According to COSC 434 Exam Draft.pdf, how are the marks distributed across the sections? |
| `a081` | According to COSC 434 Exam Draft.pdf, what are the primary topics covered across questions three, four and five? |

`a131` needs its second key point dropped or the case retired: the roadmap
genuinely does not say where the roadmap should live, so the only correct
answer is the one the system already gives.

## Closure

Not yet. Citation correctness improved materially — 46% to 64%, and 90% on
material without a duplicate family — but the headline number is still held
down by eight questions carrying a defect you have already ruled on once. Say
the word on the rewrites above and the gate can be rerun immediately.

`a160`–`a171` remain outstanding and will not be invented.

## Preserved

Per-document retrieval diversification, anti-over-citation prompting, repeated
tool-call reuse, the forced tools-free final answer, structured turn
observability, persisted failed messages with Retry, and conversation working
memory: all unchanged. No per-filename ranking, no source favouritism, no
benchmark-specific logic.
