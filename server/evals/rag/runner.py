"""Scoring a benchmark run.

Four numbers, reported separately and never averaged into one. They fail for
different reasons and are fixed by different work:

* **Retrieval hit@k** — was the right page fetched at all? A miss here is a
  chunking or embedding problem.
* **Key-point coverage** — did the answer actually say what the material says?
  A miss here is a prompting or model problem, and can happen even when
  retrieval was perfect.
* **Citation correctness** — does the cited page really support the claim? This
  is the one that catches a plausible answer stapled to the wrong source.
* **Abstention** — did it refuse when the material has no answer? A system that
  scores well on the first three and badly here is not grounded; it is lucky.

Key-point coverage is judged by the cheap model, because "did this answer make
this point" is not a substring test. That is a real limitation and is labelled
as such in the report rather than presented as ground truth.
"""

from __future__ import annotations

import time
from dataclasses import dataclass, field
from typing import Any

from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.provider import BrainProvider
from app.config import Settings
from app.memory.embeddings import get_embedder
from app.retrieval.corpus import search
from app.retrieval.qa import answer_question
from evals.rag.benchmark import Benchmark, Case

DEFAULT_K = 6


class _Coverage(BaseModel):
    """Which expected points the answer actually made."""

    covered: list[int] = Field(
        default_factory=list, description="1-based indices of key points the answer conveys."
    )
    reasoning: str = ""


_JUDGE = (
    "You are grading whether an answer conveys specific points. For each numbered "
    "expected point, decide whether the answer states it — in any wording. Do not "
    "reward fluency, length, or extra detail; do not penalise different phrasing. "
    "Return the numbers of the points the answer actually conveys."
)


@dataclass
class CaseResult:
    case_id: str
    question: str
    answerable: bool

    retrieved_documents: list[str] = field(default_factory=list)
    retrieved_pages: list[int] = field(default_factory=list)
    retrieval_hit: bool | None = None

    answer: str = ""
    grounded: bool = False
    cited: list[str] = field(default_factory=list)

    key_points_total: int = 0
    key_points_covered: int = 0

    citation_correct: bool | None = None
    # The citations that were not evidentially supported, so a failure report
    # names the offending source instead of just saying "wrong".
    uncited_sources: list[str] = field(default_factory=list)
    abstention_correct: bool | None = None

    error: str | None = None
    latency_ms: int = 0

    def as_dict(self) -> dict[str, Any]:
        return {
            "case_id": self.case_id,
            "question": self.question,
            "answerable": self.answerable,
            "retrieval_hit": self.retrieval_hit,
            "retrieved": [
                f"{doc} p.{page}"
                for doc, page in zip(self.retrieved_documents, self.retrieved_pages, strict=False)
            ],
            "answer": self.answer,
            "grounded": self.grounded,
            "cited": self.cited,
            "key_points_covered": self.key_points_covered,
            "key_points_total": self.key_points_total,
            "citation_correct": self.citation_correct,
            "unsupported_citations": self.uncited_sources,
            "abstention_correct": self.abstention_correct,
            "latency_ms": self.latency_ms,
            "error": self.error,
        }


@dataclass
class Report:
    benchmark: str
    k: int
    results: list[CaseResult] = field(default_factory=list)

    # --- the four numbers ---

    def retrieval_hit_at_k(self) -> tuple[int, int]:
        scored = [r for r in self.results if r.retrieval_hit is not None]
        return sum(1 for r in scored if r.retrieval_hit), len(scored)

    def key_point_coverage(self) -> tuple[int, int]:
        covered = sum(r.key_points_covered for r in self.results)
        total = sum(r.key_points_total for r in self.results)
        return covered, total

    def citation_correctness(self) -> tuple[int, int]:
        scored = [r for r in self.results if r.citation_correct is not None]
        return sum(1 for r in scored if r.citation_correct), len(scored)

    def abstention(self) -> tuple[int, int]:
        scored = [r for r in self.results if r.abstention_correct is not None]
        return sum(1 for r in scored if r.abstention_correct), len(scored)

    def as_dict(self) -> dict[str, Any]:
        def pct(pair: tuple[int, int]) -> float | None:
            hit, total = pair
            return round(100 * hit / total, 1) if total else None

        return {
            "benchmark": self.benchmark,
            "k": self.k,
            "cases": len(self.results),
            "metrics": {
                "retrieval_hit_at_k": {
                    "hit": self.retrieval_hit_at_k()[0],
                    "of": self.retrieval_hit_at_k()[1],
                    "pct": pct(self.retrieval_hit_at_k()),
                },
                "key_point_coverage": {
                    "hit": self.key_point_coverage()[0],
                    "of": self.key_point_coverage()[1],
                    "pct": pct(self.key_point_coverage()),
                },
                "citation_correctness": {
                    "hit": self.citation_correctness()[0],
                    "of": self.citation_correctness()[1],
                    "pct": pct(self.citation_correctness()),
                },
                "abstention": {
                    "hit": self.abstention()[0],
                    "of": self.abstention()[1],
                    "pct": pct(self.abstention()),
                },
            },
            "results": [result.as_dict() for result in self.results],
        }

    def markdown(self, cases: list[Case] | None = None) -> str:
        """``cases`` lets a failure name what it should have cited."""

        def line(label: str, pair: tuple[int, int], note: str) -> str:
            hit, total = pair
            if not total:
                return f"| {label} | — | not scored | {note} |"
            return f"| {label} | {100 * hit / total:.0f}% | {hit}/{total} | {note} |"

        rows = [
            "| Metric | Score | | What a miss means |",
            "|---|---|---|---|",
            line(
                "Retrieval hit@k",
                self.retrieval_hit_at_k(),
                "the right page was never fetched — chunking or embeddings",
            ),
            line(
                "Key-point coverage",
                self.key_point_coverage(),
                "the page was fetched but the answer did not say it — prompting",
            ),
            line(
                "Citation correctness",
                self.citation_correctness(),
                "answer cited a page that is not the source — the worst failure",
            ),
            line(
                "Abstention",
                self.abstention(),
                "answered a question the material cannot support",
            ),
        ]

        failures = [
            r
            for r in self.results
            if r.error
            or r.retrieval_hit is False
            or r.citation_correct is False
            or r.abstention_correct is False
            or (r.key_points_total and r.key_points_covered < r.key_points_total)
        ]

        parts = [
            f"# RAG evaluation — {self.benchmark}",
            "",
            f"{len(self.results)} case(s), k={self.k}.",
            "",
            "\n".join(rows),
            "",
            "Key-point coverage is judged by a model, not by string matching, so it "
            "is an estimate. The other three are mechanical.",
            "",
        ]

        if failures:
            by_case = {case.id: case for case in cases or []}
            parts += [f"## Cases needing attention ({len(failures)})", ""]
            for r in failures:
                categories = []
                if r.error:
                    categories.append("error")
                if r.retrieval_hit is False:
                    categories.append("retrieval")
                if r.citation_correct is False:
                    categories.append("citation")
                if r.abstention_correct is False:
                    categories.append("abstention")
                if r.key_points_total and r.key_points_covered < r.key_points_total:
                    categories.append("coverage")

                parts.append(f"### {r.case_id} — {', '.join(categories)}")
                parts.append(f"*{r.question}*")
                parts.append("")
                case = by_case.get(r.case_id)
                if case is not None and case.answerable:
                    expected = ", ".join(
                        f"{s.document} p.{s.page}" if s.page else s.document for s in case.sources()
                    )
                    parts.append(f"- expected source(s): {expected}")
                if r.retrieved_documents:
                    got = ", ".join(
                        f"{d} p.{p}"
                        for d, p in zip(r.retrieved_documents, r.retrieved_pages, strict=False)
                    )
                    parts.append(f"- retrieved: {got}")
                if r.answerable:
                    parts.append(f"- cited: {', '.join(r.cited) if r.cited else 'nothing'}")
                if r.uncited_sources:
                    parts.append(f"- **unsupported citation(s):** {', '.join(r.uncited_sources)}")
                if r.key_points_total:
                    parts.append(f"- key points: {r.key_points_covered}/{r.key_points_total}")
                if r.abstention_correct is False:
                    parts.append(
                        "- **answered a question the material cannot support**"
                        if not r.answerable
                        else "- abstained on an answerable question"
                    )
                if r.error:
                    parts.append(f"- error: {r.error}")
                answer = " ".join(r.answer.split())
                parts.append(f"- answer: {answer[:400] or '(none)'}")
                parts.append("")
        else:
            parts += ["Every case passed.", ""]

        return "\n".join(parts)


def _matches(expected: list[str], actual: str) -> bool:
    """Filenames are compared loosely: the stored title is the filename, and a
    human writing the benchmark should not have to reproduce it exactly."""
    lowered = actual.lower()
    return any(want.strip().lower() in lowered for want in expected)


async def _judge_coverage(
    brain: BrainProvider, question: str, answer: str, points: list[str]
) -> int:
    if not points or not answer.strip():
        return 0
    numbered = "\n".join(f"{i}. {point}" for i, point in enumerate(points, start=1))
    messages: list[dict[str, Any]] = [
        {"role": "system", "content": _JUDGE},
        {
            "role": "user",
            "content": f"Question: {question}\n\nAnswer:\n{answer}\n\nExpected points:\n{numbered}",
        },
    ]
    result = await brain.reason(messages, response_model=_Coverage, role="cheap")
    return len({n for n in result.covered if 1 <= n <= len(points)})


async def run_case(
    session: AsyncSession,
    user_id: str,
    case: Case,
    *,
    brain: BrainProvider,
    settings: Settings,
    k: int = DEFAULT_K,
    retrieval_only: bool = False,
    index_candidates: bool = True,
) -> CaseResult:
    result = CaseResult(case_id=case.id, question=case.question, answerable=case.answerable)
    started = time.perf_counter()
    try:
        # 1. Retrieval, measured on its own so a generation failure cannot be
        #    mistaken for a retrieval one.
        passages = await search(
            session,
            user_id,
            case.question,
            embedder=get_embedder(settings),
            doc_type=case.doc_type,
            limit=k,
            index_candidates=index_candidates,
        )
        result.retrieved_documents = [p.document_title for p in passages]
        result.retrieved_pages = [p.page_no for p in passages]

        if case.answerable:
            result.retrieval_hit = any(
                case.accepts(passage.document_title, passage.page_no) for passage in passages
            )

        if retrieval_only:
            # The first metric needs no model. Measuring it alone is how the
            # retriever gets compared with itself without paying for answers.
            result.latency_ms = int((time.perf_counter() - started) * 1000)
            return result

        # 2. The answer itself, through the same path the app uses.
        answer = await answer_question(
            session,
            user_id,
            question=case.question,
            brain=brain,
            settings=settings,
            unit=case.unit,
            doc_type=case.doc_type,
            limit=k,
        )
        result.answer = answer.answer
        result.grounded = answer.grounded
        result.cited = [f"{s.title} p.{s.page}" for s in answer.sources]

        if case.answerable:
            result.key_points_total = len(case.expected_key_points)
            result.key_points_covered = await _judge_coverage(
                brain, case.question, answer.answer, case.expected_key_points
            )
            # 3. Every citation must be a (document, page) the case accepts,
            #    and there has to be at least one. "All", not "any": a citation
            #    to something that does not carry the answer is still wrong,
            #    even alongside a correct one. Padding the list is not free.
            if answer.sources:
                result.citation_correct = all(
                    case.accepts(source.title, source.page) for source in answer.sources
                )
                result.uncited_sources = [
                    f"{s.title} p.{s.page}"
                    for s in answer.sources
                    if not case.accepts(s.title, s.page)
                ]
            else:
                result.citation_correct = False
        else:
            # 4. Abstention: no claim of grounding, and no sources offered.
            result.abstention_correct = (not answer.grounded) and not answer.sources
    except Exception as exc:
        result.error = f"{type(exc).__name__}: {exc}"
    result.latency_ms = int((time.perf_counter() - started) * 1000)
    return result


async def run_benchmark(
    session: AsyncSession,
    user_id: str,
    benchmark: Benchmark,
    *,
    brain: BrainProvider,
    settings: Settings,
    k: int = DEFAULT_K,
    retrieval_only: bool = False,
    index_candidates: bool = True,
) -> Report:
    """Score every approved case. Unapproved candidates are never scored."""
    report = Report(benchmark=benchmark.name, k=k)
    for case in benchmark.approved:
        report.results.append(
            await run_case(
                session,
                user_id,
                case,
                brain=brain,
                settings=settings,
                k=k,
                retrieval_only=retrieval_only,
                index_candidates=index_candidates,
            )
        )
    return report
