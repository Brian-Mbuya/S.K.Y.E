"""Benchmark ground-truth maintenance: which sources a case accepts, and
which paper its question is actually about.

Two problems, both found by running the gate rather than by reading it.

Several COSC 434 sittings ask the same question, so a fact can legitimately be
cited from more than one paper. Scoring those against a single expected
document marks correct answers wrong.

And five questions asked about "the COSC 434 exam" when the corpus holds five
sittings of it. There is no right answer to "when is the exam" in that corpus,
so the system named every sitting — sensibly — and the benchmark marked it
wrong. Those questions now name their paper.

Every pair below was checked against the text actually stored in the corpus,
not inferred. A case is only widened when *all* of its key points hold on the
added page; anything carrying a date, a page number, or a mark that differs
between sittings stays pinned to its own paper.

Run:  uv run python -m evals.rag.widen
"""

from __future__ import annotations

from pathlib import Path

from evals.rag.benchmark import AcceptedSource, load, save

HERE = Path(__file__).parent

# case id -> the (document, page) pairs that genuinely carry its answer.
VERIFIED: dict[str, list[tuple[str, int]]] = {
    # "Answer Question 1 and any other two" + Question One is 30 marks.
    # Only these two papers use that instruction; the other three sittings say
    # "SECTION A: Answer all questions in this section" instead.
    "a001": [("COSC 434 (1).pdf", 1), ("COSC 434 Exam Draft.pdf", 1)],
    "a070": [("COSC 434 Exam Draft.pdf", 1), ("COSC 434 (1).pdf", 1)],
    # Question Five totals 20, split 6/4/6/4 — identical in both papers.
    "a020": [("COSC 434 (1).pdf", 3), ("COSC 434 Exam Draft.pdf", 2)],
    # The 21/09/2021 sitting was scanned twice; (2) and (3) are the same paper.
    "a030": [("COSC 434 (2).pdf", 1), ("COSC 434 (3).pdf", 1)],
    # Questions Three, Four and Five are 20 marks each in every sitting.
    "a040": [
        ("COSC 434 (2).pdf", 2),
        ("COSC 434 (3).pdf", 2),
        ("COSC 434.pdf", 2),
        ("COSC 434 Exam Draft.pdf", 2),
    ],
    "a080": [
        ("COSC 434 Exam Draft.pdf", 2),
        ("COSC 434 (2).pdf", 2),
        ("COSC 434 (3).pdf", 2),
        ("COSC 434.pdf", 2),
    ],
    "a100": [
        ("COSC 434.pdf", 2),
        ("COSC 434 (2).pdf", 2),
        ("COSC 434 (3).pdf", 2),
        ("COSC 434 Exam Draft.pdf", 2),
    ],
    # BOA/POA, CLR/JVM, MSIL/Java bytecode, EJB container, OSGi, Web service
    # protocol — the whole list holds on (2) and (3), which are the same paper.
    # COSC 434.pdf p.2 is excluded: it does not carry the EJB container item.
    "a041": [("COSC 434 (2).pdf", 2), ("COSC 434 (3).pdf", 2)],
    # The four component-oriented programming strategies in Question 4(c).
    "a101": [
        ("COSC 434.pdf", 2),
        ("COSC 434 (2).pdf", 2),
        ("COSC 434 (3).pdf", 2),
    ],
}

# Questions that named no paper, and the sources they resolve to once they do.
#
# a031 and a091 span two pages: "Section B: answer any TWO" and Question Two's
# 20 marks are on page 1, but Questions Three to Five carry their marks on page
# 2, so the full claim about Section B is only evidenced across both.
NAMED: dict[str, tuple[str, list[tuple[str, int]]]] = {
    "a000": (
        "According to COSC 434 (1).pdf, what are the scheduling details and duration of the exam?",
        [("COSC 434 (1).pdf", 1)],
    ),
    "a030": (
        "According to COSC 434 (2).pdf, what are the scheduled date and duration of the exam?",
        [("COSC 434 (2).pdf", 1), ("COSC 434 (3).pdf", 1)],
    ),
    "a031": (
        "According to COSC 434 (2).pdf, how is the mark distribution structured "
        "across the sections?",
        [("COSC 434 (2).pdf", 1), ("COSC 434 (2).pdf", 2)],
    ),
    "a090": (
        "According to COSC 434.pdf, what are the logistics and course details of the exam?",
        [("COSC 434.pdf", 1)],
    ),
    "a091": (
        "According to COSC 434.pdf, what is the structure and marking scheme of the exam?",
        [("COSC 434.pdf", 1), ("COSC 434.pdf", 2)],
    ),
    # The second batch. Same rule, and note what it does to the sources: once a
    # question names one sitting, the sibling papers stop being acceptable
    # citations for it even where they say something similar. Only (2) and (3)
    # stay paired, because those two are one document scanned twice rather than
    # two papers that resemble each other.
    "a001": (
        "According to COSC 434 (1).pdf, what are the instructions for answering "
        "questions and the point value for Question 1?",
        [("COSC 434 (1).pdf", 1)],
    ),
    "a011": (
        "According to COSC 434 (1).pdf, what broad computer science topics are "
        "covered by the questions on page 2?",
        [("COSC 434 (1).pdf", 2)],
    ),
    "a020": (
        "According to COSC 434 (1).pdf, what is the total mark allocation for "
        "Question Five, and how is it distributed across its subsections?",
        [("COSC 434 (1).pdf", 3)],
    ),
    "a021": (
        "According to COSC 434 (1).pdf, which page of the paper is Question Five "
        "on, and is it the final question?",
        [("COSC 434 (1).pdf", 3)],
    ),
    "a041": (
        "According to COSC 434 (2).pdf, what technical topics are covered by the "
        "questions on page 2?",
        [("COSC 434 (2).pdf", 2), ("COSC 434 (3).pdf", 2)],
    ),
    "a070": (
        "According to COSC 434 Exam Draft.pdf, what are the instructions and time "
        "duration for the exam?",
        [("COSC 434 Exam Draft.pdf", 1)],
    ),
    # Multi-page for the same reason as a031 and a091: "SECTION B: ATTEMPT ANY
    # TWO QUESTIONS (40 MARKS)" and Question Two's 20 are on page 1, Questions
    # Three to Five carry theirs on page 2. Citing page 2 for "each Section B
    # question is worth 20" is correct, not padding.
    "a071": (
        "According to COSC 434 Exam Draft.pdf, how are the marks distributed "
        "across the sections?",
        [("COSC 434 Exam Draft.pdf", 1), ("COSC 434 Exam Draft.pdf", 2)],
    ),
    "a081": (
        "According to COSC 434 Exam Draft.pdf, what are the primary topics covered "
        "across questions three, four and five?",
        [("COSC 434 Exam Draft.pdf", 2)],
    ),
}

# Left deliberately pinned to one paper, with the reason.
PINNED = {
    "a000": "names the 24/03/2021 sitting",
    # Every paper announces Section B; only (1).pdf p.2 states its 40-mark
    # total, which is what this case asks for.
    "a010": "the 40-mark Section B total is stated only in (1).pdf",
    "a011": "page 2 of (1).pdf has its own question set",
    "a021": "says 'page 3 of 3', true of (1).pdf alone",
    "a031": "section structure as stated holds only for (2).pdf",
    "a071": "Section B worth 40 marks is the Draft's own wording",
    "a081": "Question Three of the Draft is unique to it",
    "a090": "names the 11/12/2023 sitting",
    "a091": "'Section A: COMPULSORY' is COSC 434.pdf's wording",
}


def main() -> int:
    path = HERE / "benchmark.json"
    benchmark = load(path)
    by_id = {case.id: case for case in benchmark.cases}

    changed = 0
    for case_id, pairs in VERIFIED.items():
        case = by_id.get(case_id)
        if case is None:
            print(f"  ! {case_id} not in the benchmark")
            continue
        case.accepted_sources = [AcceptedSource(document=d, page=p) for d, p in pairs]
        print(f"  {case_id}: {', '.join(f'{d} p.{p}' for d, p in pairs)}")
        changed += 1

    for case_id, (question, pairs) in NAMED.items():
        case = by_id.get(case_id)
        if case is None:
            print(f"  ! {case_id} not in the benchmark")
            continue
        case.question = question
        case.accepted_sources = [AcceptedSource(document=d, page=p) for d, p in pairs]
        print(f"  {case_id}: names its paper — {', '.join(f'{d} p.{p}' for d, p in pairs)}")
        changed += 1

    for case_id, reason in PINNED.items():
        if case_id in by_id and case_id not in NAMED:
            print(f"  {case_id}: pinned — {reason}")

    save(benchmark, path)
    print(f"\n{changed} case(s) widened, {len(PINNED)} left pinned.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
