# Phase 5 gate — RAG evaluation

Run 2026-09-08 against the live corpus, through the production retrieval →
generation → citation path. **Phase 5 is not closed.** Two conditions of the
gate are unmet; the detail is below.

## The four metrics

Reported separately. They fail for different reasons and are fixed by different
work, so averaging them would hide exactly what matters.

| Metric | Score | | |
|---|---|---|---|
| Retrieval hit@k (k=6) | **89%** | 25/28 | strong |
| Key-point coverage | **93%** | 55/59 | strong (model-judged, an estimate) |
| Citation correctness | **54%** | 15/28 | **fails the gate** |
| Abstention | **100%** | 12/12 | near-perfect, as required |

Benchmark: 40 approved cases — 28 grounded, 12 unanswerable. `a050`, `a051`,
`a060`, `a061` are removed. **`a160`–`a171` are not present** (see Blockers).

## What changed before this run

**Paired citation ground truth.** `expected_documents` × `expected_pages` as
independent lists accepts combinations nobody verified — the right paper at the
wrong page. `accepted_sources` is a list of `{document, page}` pairs instead,
and a citation passes only if it matches one whole pair. Cases written before
this keep working through the old fields.

**Nine cases widened, nine deliberately pinned.** Every pair was checked
against the text actually stored in the corpus (`evals/rag/widen.py` records
the reasoning per case). A case is widened only when *all* of its key points
hold on the added page.

Two of the supplied pairings disagreed with the corpus and were **not** applied
as given:

- *"Answer Question 1 and any other two"* was listed for `COSC 434 (2).pdf`,
  `(3).pdf` and `COSC 434.pdf` p.1. Those three papers do not contain that
  instruction — they say *"SECTION A: Answer all questions in this section"*.
  Applying it would have made the metric accept citations to pages that do not
  support the claim, which is the opposite of its purpose. The verified set is
  `COSC 434 (1).pdf` p.1 and `COSC 434 Exam Draft.pdf` p.1.
- *"Exam duration = 2 hours"* omitted `COSC 434 Exam Draft.pdf` p.1, which does
  carry `TIME: 2 HOURS`. Not added, since it was not in the verified list.

**Citation discipline in the QA prompt** — general, no filenames or source
favouritism: check that the specific thing you said is in *that* passage; when
near-identical documents agree, cite one, not four; never cite a document you
said nothing about. This moved citation correctness 46% → 54%.

## Why citation still fails

13 of 28 grounded cases fail. Three distinct causes:

### Retrieval never fetched the right page — 3 cases (real system defect)

`a000`, `a021`, `a071`. Five sittings of COSC 434 share most of their text, so a
query like *"scheduling details and duration for the COSC 434 exam"* matches all
of them nearly equally and the intended paper is not ranked into the top 6.
Citation cannot be right when the page was never retrieved.

`COSC 434 (2).pdf` and `COSC 434 (3).pdf` are the **same paper scanned twice** —
same date, same questions, same marks. No retrieval system can reliably prefer
one over the other, because there is no difference to prefer on.

### The question does not say which paper it means — 5 cases (benchmark defect)

`a030`, `a090`, `a091`, `a031`, and `a000` again. *"What are the scheduled date
and time duration for the COSC 434 exam?"* has five different answers in this
corpus. The system does the sensible thing — names each sitting and cites it —
and the benchmark, which expects one paper, marks that wrong.

`a091` and `a031` have a second problem: the answer genuinely spans two pages
(Section A's marks are on page 1, Section B's on page 2) while the case accepts
only one.

These are not fixable by tuning. The questions need to identify their paper.

### Genuine over-citation or the wrong sitting — 5 cases (real system defect)

`a001`, `a010`, `a011`, `a020`, `a070`, `a081`. Two shapes:

- *Extra*: `a001` and `a070` cite `COSC 434.pdf` p.1 alongside the correct
  source. That page has `QUESTION ONE (30 Marks)` but not the instruction the
  question asks about — it supports part of the answer, not the claim.
- *Wrong sitting*: `a010` cites `Exam Draft` p.1 and `a011` cites `(2).pdf` p.2
  when the retrieved and correct source was `(1).pdf` p.2. The right page was
  fetched and a near-identical one was cited instead.

This is the honest residual, and it is the same underlying weakness as the
retrieval misses: near-identical documents are not being told apart.

### A correction

Last session I concluded the citation failures were **entirely** a benchmark
specification defect and declined to tune. That was wrong. With paired ground
truth in place, roughly a third of the remaining failures are the system citing
a page that does not carry the claim. The benchmark was part of it, not all of
it.

## Blockers

**1. `a160`–`a171` were never provided.** They are not in `benchmark.json`, not
in `candidates-review.md`, and not in the copy of the benchmark downloaded on
2026-09-08. The instruction was to use the verified definitions *exactly as
provided* and not to reconstruct them from model knowledge — so they cannot be
added. The benchmark stands at 40 cases, not the specified 52.

**2. Citation correctness is 54%.** The gate asks for citation correctness that
reflects real evidential support. It does not.

## What would actually fix it

In the order I would do them:

1. **Resolve the duplicate paper.** `COSC 434 (2).pdf` and `(3).pdf` are the
   same document. Ingestion should detect near-duplicate documents (not just
   identical hashes) and either merge them or mark one canonical. This removes
   an entire class of unanswerable "which paper" question.
2. **Make the under-specified questions identify their paper.** Five cases ask
   about "the exam" when five exist. This is benchmark editing, and it needs
   your judgement, not mine.
3. **Claim-level citation.** Today the model returns an answer plus a flat list
   of sources, so nothing ties a citation to the sentence it supports. Having
   it return `{claim, sources}` pairs would make over-citation structurally
   impossible rather than something the prompt asks it not to do. This is the
   real fix, and it is a design change rather than a tune.

## Preserved

Per-document retrieval diversification, anti-over-citation prompting, repeated
tool-call reuse, the forced tools-free final answer, structured turn
observability, persisted failed messages with Retry, and conversation working
memory are all unchanged and still in place. Nothing benchmark-specific was
added: no per-filename ranking, no source favouritism.
