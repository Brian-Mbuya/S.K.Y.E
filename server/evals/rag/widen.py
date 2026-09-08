"""Apply verified multi-source citation ground truth.

Several COSC 434 sittings ask the same question, so a fact can legitimately be
cited from more than one paper. Scoring those against a single expected
document marks correct answers wrong.

Every pair below was checked against the text actually stored in the corpus,
not inferred. A case is only widened when *all* of its key points hold on the
added page; anything carrying a date, a page number, or a mark that differs
between sittings stays pinned to its own paper.

Run once:  uv run python -m evals.rag.widen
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

# Left deliberately pinned to one paper, with the reason.
PINNED = {
    "a000": "names the 24/03/2021 sitting",
    "a010": "Section B header appears only in (1).pdf",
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

    for case_id, reason in PINNED.items():
        if case_id in by_id:
            print(f"  {case_id}: pinned — {reason}")

    save(benchmark, path)
    print(f"\n{changed} case(s) widened, {len(PINNED)} left pinned.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
