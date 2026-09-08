"""The evaluation harness itself.

A benchmark runner that silently scores the wrong thing is worse than no
benchmark, so the scoring rules get their own tests.
"""

from __future__ import annotations

from pathlib import Path

import pytest

from evals.rag.benchmark import Benchmark, Case, load, merge_candidates, save
from evals.rag.runner import CaseResult, Report


def _case(**kwargs) -> Case:
    base = dict(
        id="q1",
        question="What is parsing?",
        answerable=True,
        expected_key_points=["A parser builds a tree from tokens."],
        expected_documents=["compilers.pdf"],
        expected_pages=[3],
    )
    base.update(kwargs)
    return Case(**base)


# --- ground truth ----------------------------------------------------------


def test_a_suggested_case_is_not_ground_truth_until_approved() -> None:
    """The whole point: a question written by a model is a candidate."""
    benchmark = Benchmark(cases=[_case(approved=False, source="suggested")])
    assert benchmark.approved == []
    assert len(benchmark.pending) == 1


def test_only_approved_cases_are_scored() -> None:
    benchmark = Benchmark(cases=[_case(id="yes", approved=True), _case(id="no", approved=False)])
    assert [c.id for c in benchmark.approved] == ["yes"]


def test_re_suggesting_never_disturbs_a_reviewed_case() -> None:
    existing = Benchmark(cases=[_case(id="mine", approved=True, question="What is parsing?")])
    merged, added = merge_candidates(
        existing,
        [
            _case(id="dupe", question="what is PARSING?  ", approved=False),
            _case(id="fresh", question="What is a lexer?", approved=False),
        ],
    )
    assert added == 1
    assert [c.id for c in merged.cases] == ["mine", "fresh"]
    assert merged.cases[0].approved is True


# --- case validation -------------------------------------------------------


def test_an_answerable_case_needs_a_source_and_key_points() -> None:
    assert _case().check() == []
    assert "no expected document" in " ".join(_case(expected_documents=[]).check())
    assert "no expected key points" in " ".join(_case(expected_key_points=[]).check())


def test_an_unanswerable_case_must_not_expect_a_source() -> None:
    """Expecting a citation for a question with no answer would score a correct
    abstention as a failure."""
    good = Case(id="u1", question="What is on the exam?", answerable=False)
    assert good.check() == []
    bad = Case(
        id="u2",
        question="What is on the exam?",
        answerable=False,
        expected_documents=["notes.pdf"],
    )
    assert "should not expect a source" in " ".join(bad.check())


def test_a_benchmark_round_trips_through_disk(tmp_path: Path) -> None:
    path = tmp_path / "benchmark.json"
    save(Benchmark(name="t", cases=[_case(approved=True)]), path)
    loaded = load(path)
    assert loaded.name == "t"
    assert loaded.cases[0].expected_pages == [3]


# --- the four metrics ------------------------------------------------------


def _report(*results: CaseResult) -> Report:
    return Report(benchmark="t", k=6, results=list(results))


def test_the_four_metrics_are_counted_separately() -> None:
    """They fail for different reasons and are fixed by different work, so a
    single blended score would hide which one broke."""
    report = _report(
        CaseResult(
            case_id="a",
            question="q",
            answerable=True,
            retrieval_hit=True,
            key_points_total=2,
            key_points_covered=2,
            citation_correct=True,
        ),
        CaseResult(
            case_id="b",
            question="q",
            answerable=True,
            retrieval_hit=False,
            key_points_total=2,
            key_points_covered=0,
            citation_correct=False,
        ),
        CaseResult(case_id="c", question="q", answerable=False, abstention_correct=True),
    )

    assert report.retrieval_hit_at_k() == (1, 2)
    assert report.key_point_coverage() == (2, 4)
    assert report.citation_correctness() == (1, 2)
    assert report.abstention() == (1, 1)


def test_unanswerable_cases_are_excluded_from_retrieval_scoring() -> None:
    """There is no right page to retrieve, so counting it would drag the
    retrieval number down for correct behaviour."""
    report = _report(
        CaseResult(case_id="u", question="q", answerable=False, abstention_correct=True)
    )
    assert report.retrieval_hit_at_k() == (0, 0)
    assert report.as_dict()["metrics"]["retrieval_hit_at_k"]["pct"] is None


def test_the_report_names_what_a_miss_means() -> None:
    report = _report(
        CaseResult(
            case_id="b",
            question="Why did this fail?",
            answerable=True,
            retrieval_hit=False,
            citation_correct=False,
            key_points_total=1,
            key_points_covered=0,
        )
    )
    markdown = report.markdown()
    assert "Retrieval hit@k" in markdown
    assert "Cases needing attention" in markdown
    assert "Why did this fail?" in markdown
    # The report is honest about which number is model-judged.
    assert "judged by a model" in markdown


def test_a_clean_run_says_so() -> None:
    report = _report(
        CaseResult(case_id="a", question="q", answerable=False, abstention_correct=True)
    )
    assert "Every case passed." in report.markdown()


def test_results_serialise_for_machines() -> None:
    report = _report(
        CaseResult(
            case_id="a",
            question="q",
            answerable=True,
            retrieval_hit=True,
            citation_correct=True,
            key_points_total=1,
            key_points_covered=1,
            retrieved_documents=["notes.pdf"],
            retrieved_pages=[4],
        )
    )
    data = report.as_dict()
    assert data["metrics"]["retrieval_hit_at_k"]["pct"] == 100.0
    assert data["results"][0]["retrieved"] == ["notes.pdf p.4"]


@pytest.mark.parametrize(
    "expected,title,should_match",
    [
        (["COSC 434.pdf"], "COSC 434.pdf", True),
        (["cosc 434"], "COSC 434 (1).pdf", True),
        (["COSC 428"], "COSC 434.pdf", False),
    ],
)
def test_document_matching_is_forgiving_about_exact_filenames(
    expected: list[str], title: str, should_match: bool
) -> None:
    """A human writing the benchmark should not have to reproduce a filename
    character for character."""
    from evals.rag.runner import _matches

    assert _matches(expected, title) is should_match
