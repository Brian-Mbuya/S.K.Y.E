"""Deterministic segmentation of a typeset exam paper into question rows.

University papers are set to a house style: ``QUESTION ONE (30 MARKS)``,
lettered subparts ``a)`` / ``(a)``, roman sub-items ``i.`` inside them, marks
in brackets after each part, ``SECTION B`` headings and an instruction line
that says how many of the section's questions must be attempted. Everything the
extraction pipeline needs is printed; a small local model could not be made to
read it reliably (ADR 0011, 2026-09-16: subpart F1 0.00 on both candidates),
and the working agreement says a feature that can be done without the model
must be.

So this reads the print. It produces the same ``ExtractedPaper`` the model
does. The pipeline uses the reading when the print yielded marked rows, and
flags for review any question that does not add up — no total printed, a typo
in the heading, one part left unmarked (see ``Segmented.verdict``). A paper the
print does not yield at all falls back to the model, as before; a paper it can
read costs nothing and is right.

Conventions (shared with ``evals/extraction/README.md``): one row per question
or lettered subpart; roman sub-items fold into their subpart with their marks
summed; a printed subpart mark wins over the sum of its items.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field

from app.academics.papers import ExtractedPaper, ExtractedQuestion, ExtractedSection

_NUMBER_WORDS = (
    "one two three four five six seven eight nine ten eleven twelve thirteen "
    "fourteen fifteen sixteen seventeen eighteen nineteen twenty"
).split()
_WORD_TO_INT = {word: index + 1 for index, word in enumerate(_NUMBER_WORDS)}

_NUMBER_TOKEN = "|".join(_NUMBER_WORDS) + r"|\d+"
# ``QUESTION ONE (30 MARKS)``, ``Question 2``, ``QUESTION ONE: 30 MARKS``,
# ``Question FOUR-20 Marks``. The number must be a number, so a rubric line
# such as "Question number 1 is compulsory" is not a heading.
_QUESTION = re.compile(
    rf"^\s*question\s+(?P<number>{_NUMBER_TOKEN})(?![a-z])(?P<rest>.*)$", re.IGNORECASE
)
_SECTION = re.compile(r"^\s*section\s+(?P<name>[a-z])(?![a-z])(?P<rest>.*)$", re.IGNORECASE)
# ``a)``, ``(a)``, ``a.`` at the start of a line. Whether the letter is a
# subpart or a roman item (``i.``) is decided in context, not here.
_SUBPART = re.compile(r"^\s*\(?(?P<letter>[a-z])[).]\s*(?P<rest>.*)$", re.IGNORECASE)
_ROMAN = re.compile(
    r"^\s*\(?(?P<numeral>x{0,2}(?:ix|iv|v?i{0,3}))[).]\s*(?P<rest>.*)$", re.IGNORECASE
)
# ``(4 marks)``, ``[6 Marks]``, ``(8Marks)``, ``(10 mks)``, ``[4]``. A bracketed
# topic tag such as ``[COSC434-T09 Execution Environments]`` matches none.
_MARKS = re.compile(r"[\(\[]\s*(?P<marks>\d+)\s*(?:marks?|mks?)?\s*[\)\]]", re.IGNORECASE)
# Headings also print totals bare: ``QUESTION ONE: 30 MARKS``.
_BARE_MARKS = re.compile(r"(?P<marks>\d+)\s*(?:marks?|mks?)\b", re.IGNORECASE)
# A mark wrapped at the margin: ``(3`` at the end of one line, ``marks)`` on the next.
_SPLIT_MARKS = re.compile(r"([\(\[])\s*(\d+)\s*\n\s*(marks?|mks?)\s*([\)\]])", re.IGNORECASE)
# Where the questions end and the answers begin. A bare "answer" is not it: that
# is how "…using examples to illustrate your answer" wraps at the margin.
_STOP = re.compile(
    r"^\s*(marking\s+(guide|scheme)|(model|suggested)\s+answers?\b|answer\s+key\b)",
    re.IGNORECASE,
)
_FURNITURE = (
    re.compile(r"^\s*page\s+\d+\s+of\s+\d+\s*$", re.IGNORECASE),
    re.compile(r"^\s*[A-Z]{3,5}\s?\d{3}\s*$"),  # a bare unit code: "COSC 473"
    re.compile(r"^\s*[-_=]{5,}\s*$"),
)
# "any other TWO", "any THREE", "choose only two".
_ANY = re.compile(
    rf"\b(?:any(?:\s+other)?|choose(?:\s+only)?)\s+(?P<count>{_NUMBER_TOKEN})\b", re.IGNORECASE
)
_NAMED_SECTION = re.compile(r"\bsection\s+(?P<name>[a-z])(?![a-z])", re.IGNORECASE)
_COMPULSORY = re.compile(r"compulsory|answer\s+all|attempt\s+all", re.IGNORECASE)
# Letters that are also roman numerals: a subpart only when they are next in
# the alphabet after the previous subpart, an item otherwise.
_AMBIGUOUS = frozenset("ivx")
_YEAR = re.compile(r"\b(?P<year>20\d{2})\b")
_SUPPLEMENTARY = re.compile(r"supplementary|special\s+exam", re.IGNORECASE)
_CAT = re.compile(r"\bCAT\b|continuous\s+assessment", re.IGNORECASE)


def _as_int(token: str) -> int | None:
    token = token.lower()
    if token.isdigit():
        return int(token)
    return _WORD_TO_INT.get(token)


def _printed_number(token: str) -> str:
    """``ONE`` → ``One``; digits stay digits. The pipeline stores as printed."""
    return token if token.isdigit() else token.capitalize()


def display_number(number: str, subpart: str | None) -> str:
    """``("One", "a")`` → ``"1a"``: the short form a list on a phone wants."""
    token = number.strip().lower()
    short = str(_WORD_TO_INT.get(token, token))
    return f"{short}{subpart.strip().lower()}" if subpart else short


def _marks_in(text: str) -> tuple[int | None, str]:
    """The first bracketed mark in ``text``, and the text with every mark removed."""
    found = _MARKS.search(text)
    marks = int(found.group("marks")) if found else None
    return marks, _MARKS.sub("", text)


def _heading_total(rest: str) -> int | None:
    """The total printed on a heading line, bracketed or bare."""
    marks, _ = _marks_in(rest)
    if marks is not None:
        return marks
    bare = _BARE_MARKS.search(rest)
    return int(bare.group("marks")) if bare else None


def _only_marks(line: str) -> int | None:
    """A line that is nothing but a mark, such as ``[30 Marks]`` under a heading."""
    marks, rest = _marks_in(line)
    if marks is not None and not rest.strip():
        return marks
    bare = _BARE_MARKS.fullmatch(line.strip())
    return int(bare.group("marks")) if bare else None


def _is_furniture(line: str) -> bool:
    return any(pattern.match(line) for pattern in _FURNITURE)


@dataclass
class _Row:
    number: str
    subpart: str | None
    page: int
    section: str | None
    lines: list[str] = field(default_factory=list)
    own_marks: int | None = None
    item_marks: int = 0
    saw_items: bool = False

    @property
    def marks(self) -> int | None:
        if self.own_marks is not None:
            return self.own_marks
        return self.item_marks if self.saw_items and self.item_marks else None

    @property
    def text(self) -> str:
        return " ".join(" ".join(self.lines).split())


@dataclass
class _Question:
    number: str
    total: int | None
    page: int
    section: str | None
    rows: list[_Row] = field(default_factory=list)
    stem: str = ""
    last_letter: str = ""

    def accepts(self, letter: str) -> bool:
        """Whether a lettered marker starts a new subpart here.

        Subparts run a, b, c… and a paper may skip one, so the next letter or
        the one after is accepted; anything else is an item nested inside the
        current subpart, or prose (``O.orderdate`` in a SQL fragment). ``i``,
        ``v`` and ``x`` are roman items unless they are the very next letter —
        ``i`` after ``h`` is a subpart, ``i`` after ``b`` is the first item of
        ``b``.
        """
        if letter in _AMBIGUOUS:
            return bool(self.last_letter) and ord(letter) == ord(self.last_letter) + 1
        if not self.last_letter:
            return letter in ("a", "b", "c")  # a paper has been seen to start at c)
        return 1 <= ord(letter) - ord(self.last_letter) <= 2


@dataclass
class _Section:
    name: str
    compulsory: bool
    total: int | None = None
    questions: list[str] = field(default_factory=list)
    required: int | None = None


@dataclass(frozen=True)
class Verdict:
    accepted: bool
    # Question numbers whose rows a human should check.
    review: frozenset[str]
    summary: str


@dataclass
class Segmented:
    """What the print said, before it is shaped into an ``ExtractedPaper``."""

    questions: list[_Question] = field(default_factory=list)
    sections: list[_Section] = field(default_factory=list)
    instructions: list[str] = field(default_factory=list)
    year: int | None = None
    exam_type: str | None = None

    def consistent(self) -> bool:
        """Every question's printed total is accounted for by its rows."""
        return bool(self.questions) and not any(self.doubts(q) for q in self.questions)

    @staticmethod
    def doubts(question: _Question) -> str | None:
        """Why a human should look at this question, or ``None``."""
        if not question.rows:
            return "no rows"
        marks = [row.marks for row in question.rows]
        unmarked = sum(1 for mark in marks if mark is None)
        if unmarked:
            return f"{unmarked} row(s) without a printed mark"
        if question.total is None:
            return "no total printed"
        total = sum(mark for mark in marks if mark is not None)
        if total != question.total:
            return f"parts sum to {total}, heading says {question.total}"
        return None

    def verdict(self) -> Verdict:
        """Whether the pipeline should use this reading, and what to flag.

        The print is trusted when it produced marked rows: marks are the
        evidence that the structure was read, not guessed. A question that
        then fails to add up — no total printed, a typo in the heading, one
        part left unmarked — is still the paper's own print, so it is kept and
        flagged for a human rather than handed to a model that cannot split
        subparts at all (ADR 0011, 2026-09-16). A paper with mostly unmarked
        rows was not read; that one goes to the model.
        """
        rows = [row for question in self.questions for row in question.rows]
        if not rows:
            return Verdict(False, frozenset(), "no questions found in the print")
        marked = sum(1 for row in rows if row.marks is not None)
        # One part left unmarked is a paper's omission (seen in the wild); a
        # tenth of them is a print that was not read.
        if len(rows) - marked > max(1, len(rows) // 10):
            return Verdict(False, frozenset(), f"only {marked} of {len(rows)} rows carry a mark")
        review = {q.number: reason for q in self.questions if (reason := self.doubts(q))}
        if not review:
            return Verdict(True, frozenset(), f"{len(rows)} rows, every question adds up")
        detail = "; ".join(f"Q{number}: {reason}" for number, reason in review.items())
        return Verdict(True, frozenset(review), f"{len(rows)} rows, review {detail}")

    def as_paper(self) -> ExtractedPaper:
        questions = [
            ExtractedQuestion(
                question_number=question.number,
                subpart=row.subpart,
                # A stem shared by the subparts is part of what each one asks.
                text=f"{question.stem} {row.text}".strip() if row.subpart else row.text,
                marks=row.marks,
                page_no=row.page,
                section=question.section,
            )
            for question in self.questions
            for row in question.rows
            if row.text
        ]
        sections = []
        for section in self.sections:
            offered = len(section.questions)
            if offered == 0:
                continue
            required = (
                offered if section.compulsory or section.required is None else section.required
            )
            sections.append(
                ExtractedSection(
                    name=section.name,
                    questions_offered=offered,
                    questions_required=min(required, offered),
                )
            )
        return ExtractedPaper(
            year=self.year, exam_type=self.exam_type, sections=sections, questions=questions
        )


def segment(pages: list[tuple[int, str]]) -> Segmented:
    """Read a paper's pages into questions, subparts, marks and sections."""
    result = Segmented()
    question: _Question | None = None
    row: _Row | None = None
    section: _Section | None = None
    in_items = False
    stopped = False

    for page_no, text in pages:
        if stopped:
            break
        for raw in _SPLIT_MARKS.sub(r"\1\2 \3\4", text).splitlines():
            line = raw.strip()
            if not line or _is_furniture(line):
                continue
            if _STOP.match(line):
                stopped = True
                break

            if heading := _SECTION.match(line):
                rest = heading.group("rest")
                section = _Section(
                    name=heading.group("name").upper(),
                    compulsory=bool(_COMPULSORY.search(rest)),
                    total=_heading_total(rest),
                )
                # "SECTION B (Answer any TWO questions from this section)".
                if rule := _ANY.search(rest):
                    section.required = _as_int(rule.group("count"))
                result.sections.append(section)
                question, row, in_items = None, None, False
                continue

            if heading := _QUESTION.match(line):
                question = _Question(
                    number=_printed_number(heading.group("number")),
                    total=_heading_total(heading.group("rest")),
                    page=page_no,
                    section=section.name if section else None,
                )
                result.questions.append(question)
                if section is not None:
                    section.questions.append(question.number)
                row, in_items = None, False
                continue

            if question is not None and not question.rows and question.total is None:
                # "Question ONE" with "[30 Marks]" on the line below.
                if (total := _only_marks(line)) is not None:
                    question.total = total
                    continue

            if question is None:
                # Preamble: the date, the sitting, and the attempt rule live here.
                if _ANY.search(line) or _COMPULSORY.search(line):
                    result.instructions.append(line)
                if result.year is None and (year := _YEAR.search(line)):
                    result.year = int(year.group("year"))
                if result.exam_type is None:
                    if _SUPPLEMENTARY.search(line):
                        result.exam_type = "supplementary"
                    elif _CAT.search(line):
                        result.exam_type = "CAT"
                continue

            part = _SUBPART.match(line)
            if part and question.accepts(part.group("letter").lower()):
                if len(question.rows) == 1 and question.rows[0].subpart is None:
                    stem = question.rows[0]
                    if stem.own_marks is None and not stem.saw_items:
                        # Prose between the heading and (a) is the stem the
                        # subparts share, not a row of its own.
                        question.stem = stem.text
                        question.rows.clear()
                marks, rest = _marks_in(part.group("rest"))
                row = _Row(
                    number=question.number,
                    subpart=part.group("letter").lower(),
                    page=page_no,
                    section=question.section,
                    lines=[rest] if rest.strip() else [],
                    own_marks=marks,
                )
                question.rows.append(row)
                question.last_letter = row.subpart or ""
                in_items = False
                continue

            nested = part is not None and part.group("letter").lower() not in _AMBIGUOUS
            item = _ROMAN.match(line)
            if nested or (item and item.group("numeral")):
                # A roman item, or a lettered one nested inside the current
                # subpart ("b) … a) … b) …"): its marks belong to the subpart.
                marker = part if nested else item
                assert marker is not None
                if row is None:
                    # Items straight under the heading: the question is one
                    # row, and these are its parts.
                    row = _Row(
                        number=question.number, subpart=None, page=page_no, section=question.section
                    )
                    question.rows.append(row)
                marks, rest = _marks_in(marker.group("rest"))
                row.saw_items = True
                in_items = True
                if marks is not None:
                    row.item_marks += marks
                if rest.strip():
                    row.lines.append(rest)
                continue

            marks, rest = _marks_in(line)
            if row is None:
                # Text under the heading with no lettered part: the question is
                # its own single row.
                row = _Row(
                    number=question.number, subpart=None, page=page_no, section=question.section
                )
                question.rows.append(row)
            if marks is not None:
                if in_items:
                    row.item_marks += marks
                else:
                    row.own_marks = marks if row.own_marks is None else row.own_marks
            if rest.strip():
                row.lines.append(rest)

    _apply_instructions(result)
    _apply_section_totals(result)
    _fill_single_rows(result)
    return result


def _apply_section_totals(result: Segmented) -> None:
    """``SECTION A (30 MARKS)`` with one question in it is that question's total."""
    by_number = {question.number: question for question in result.questions}
    for section in result.sections:
        if section.total is None or len(section.questions) != 1:
            continue
        question = by_number.get(section.questions[0])
        if question is not None and question.total is None:
            question.total = section.total


def _apply_instructions(result: Segmented) -> None:
    """``Attempt question ONE and any other TWO from SECTION B`` → required counts.

    The count binds to the section named nearest after it on the same line,
    else to the one non-compulsory section, else to nothing.
    """
    optional = [s for s in result.sections if not s.compulsory]
    for line in result.instructions:
        for match in _ANY.finditer(line):
            count = _as_int(match.group("count"))
            if count is None:
                continue
            target = None
            if named := _NAMED_SECTION.search(line, match.end()):
                wanted = named.group("name").upper()
                target = next((s for s in result.sections if s.name == wanted), None)
            if target is None and len(optional) == 1:
                target = optional[0]
            if target is not None and target.required is None:
                target.required = count


def _fill_single_rows(result: Segmented) -> None:
    """A question with one unlettered row and no printed mark is worth its total."""
    for question in result.questions:
        if len(question.rows) == 1 and question.rows[0].subpart is None:
            only = question.rows[0]
            if only.own_marks is None and not only.saw_items and question.total is not None:
                only.own_marks = question.total


@dataclass(frozen=True)
class Reading:
    paper: ExtractedPaper
    verdict: Verdict


def read_paper(pages: list[tuple[int, str]]) -> Reading | None:
    """The paper as read from print, or ``None`` when the print was not readable."""
    result = segment(pages)
    verdict = result.verdict()
    if not verdict.accepted:
        return None
    return Reading(paper=result.as_paper(), verdict=verdict)
