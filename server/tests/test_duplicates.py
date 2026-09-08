"""Near-duplicate documents: grouped for ranking, never merged.

Two scans of one exam paper have different bytes and different hashes, so
sha256 deduplication never saw them. They answer every question identically,
which let them take two slots in a six-slot result page for the same sentence —
and gave retrieval nothing to prefer one on.
"""

from __future__ import annotations

from app.models import Document, DocumentPage
from app.retrieval.duplicates import (
    assign_duplicate_group,
    pages_differ_materially,
    regroup_all,
    same_document,
    shingles,
    similarity,
)

USER = "brian"

PAPER = """CHUKA UNIVERSITY UNIVERSITY EXAMINATIONS
COSC 434: COMPONENT BASED ARCHITECTURES
STREAMS: COMP SCI Y4S1 TIME: 2 HOURS
DAY/DATE: TUESDAY 21/09/2021 8.30 A.M. - 10.30 A.M.
SECTION A: Answer all questions in this section
QUESTION ONE (30 Marks)
a) Differentiate between SOAP and WSDL as used in web services. [6 Marks]
b) How do you describe the deployment model in a component infrastructure? [4 Marks]
c) Discuss the strengths and weaknesses of UML as a modeling language to support
the design of component-based software systems. [6 Marks]
d) List different forms of components along with brief explanations. [4 Marks]
e) Discuss the two kinds of developing activities in component engineering. [4 Marks]
Question Three [20 marks]
a) Describe the communications between CCM CORBA components. [6 Marks]
b) What is the difference between BOA and POA? [4 Marks]
c) What is the difference between CLR and JVM? [6 Marks]
"""

# The same paper through a worse scanner: spacing gone, a word dropped.
RESCAN = """CHUKA UNIVERSITY UNIVERSITY EXAMINATIONS
COSC 434: COMPONENT BASED ARCHITECTURES
STREAMS: COMP SCI Y4S1 TIME: 2 HOURS
DAY/DATE: TUESDAY 21/09/2021 8.30 A.M. - 10.30 A.M.
SECTION A: Answer all questions in this section
QUESTION ONE (30 Marks)
a) Differentiate between SOAP and WSDL as used in web services. [6 Marks]
b) How do you describe the deployment model in a component infrastructure? [4]
c) Discuss the strengths and weaknesses of UML as a modeling language to support
the design of component-based software systems. [6 Marks]
d) List different forms of components along with brief explanations. [4 Marks]
e) Discuss the two kinds of developing activities in component engineering. [4 Marks]
Question Three [20 marks]
a) Describe the communications between CCM CORBA components. [6 Marks]
b) What is the difference between BOA and POA? [4 Marks]
c) What is the difference between CLR and JVM? [6 Marks]
"""

OTHER_PAPER = """CHUKA UNIVERSITY UNIVERSITY EXAMINATIONS
COSC 434: COMPONENT BASED ARCHITECTURES
STREAMS: BSC COMP SCI Y4S1 TIME: 2 HOURS
DAY/DATE: WEDNESDAY 24/03/2021 2.30 P.M. - 4.30 P.M.
INSTRUCTIONS: ANSWER QUESTION 1 AND ANY OTHER TWO
QUESTION ONE (30 Marks)
a) In component-oriented programming, we require that a component is in binary
form and to be independently deployable. Discuss why. [4 Marks]
b) List any Four different forms of components with brief explanation. [4 Marks]
"""


async def _document(session, filename: str, text: str) -> Document:
    document = Document(user_id=USER, filename=filename, sha256=filename, doc_type="past_paper")
    session.add(document)
    await session.flush()
    session.add(DocumentPage(document_id=document.id, page_no=1, text=text, ocr_engine="none"))
    await session.flush()
    return document


# --- the similarity primitives ---------------------------------------------


def test_a_rescan_of_the_same_paper_is_the_same_document() -> None:
    assert same_document(PAPER, RESCAN)


def test_a_different_sitting_is_not_the_same_document() -> None:
    """Both are COSC 434 with the same header and the same 2 hours. Only the
    questions and the date differ — and that has to be enough."""
    assert not same_document(PAPER, OTHER_PAPER)


def test_similarity_is_symmetric_and_bounded() -> None:
    a, b = shingles(PAPER), shingles(OTHER_PAPER)
    assert similarity(a, b) == similarity(b, a)
    assert 0.0 <= similarity(a, b) <= 1.0
    assert similarity(a, a) == 1.0


def test_empty_text_matches_nothing() -> None:
    assert similarity(shingles(""), shingles(PAPER)) == 0.0
    assert not same_document("", "")


def test_pages_that_diverge_are_worth_showing_separately() -> None:
    assert pages_differ_materially(PAPER, OTHER_PAPER)
    assert not pages_differ_materially(PAPER, RESCAN)


# --- grouping at ingestion --------------------------------------------------


async def test_a_duplicate_joins_a_group_and_both_survive(db_session) -> None:
    first = await _document(db_session, "COSC 434 (2).pdf", PAPER)
    second = await _document(db_session, "COSC 434 (3).pdf", RESCAN)

    decision = await assign_duplicate_group(db_session, second, user_id=USER)
    assert decision is not None
    assert first.duplicate_group_id == second.duplicate_group_id
    # The first one in is the representative, and neither is destroyed.
    assert second.canonical_document_id == first.id
    assert first.deleted_at is None and second.deleted_at is None
    assert first.filename != second.filename


async def test_a_different_paper_is_left_alone(db_session) -> None:
    await _document(db_session, "COSC 434 (2).pdf", PAPER)
    other = await _document(db_session, "COSC 434 (1).pdf", OTHER_PAPER)

    assert await assign_duplicate_group(db_session, other, user_id=USER) is None
    assert other.duplicate_group_id is None


async def test_a_third_copy_joins_the_existing_group(db_session) -> None:
    first = await _document(db_session, "a.pdf", PAPER)
    second = await _document(db_session, "b.pdf", RESCAN)
    await assign_duplicate_group(db_session, second, user_id=USER)
    third = await _document(db_session, "c.pdf", PAPER)
    await assign_duplicate_group(db_session, third, user_id=USER)

    assert third.duplicate_group_id == first.duplicate_group_id
    assert third.canonical_document_id == first.id


async def test_another_users_documents_are_never_grouped_together(db_session) -> None:
    theirs = Document(user_id="someone-else", filename="x.pdf", sha256="x", doc_type="past_paper")
    db_session.add(theirs)
    await db_session.flush()
    db_session.add(DocumentPage(document_id=theirs.id, page_no=1, text=PAPER, ocr_engine="none"))
    mine = await _document(db_session, "mine.pdf", RESCAN)

    assert await assign_duplicate_group(db_session, mine, user_id=USER) is None
    assert theirs.duplicate_group_id is None


async def test_a_document_with_no_text_is_not_a_duplicate_of_anything(db_session) -> None:
    """An image whose OCR found nothing has no content to duplicate."""
    await _document(db_session, "paper.pdf", PAPER)
    blank = await _document(db_session, "blurry.jpg", "   ")
    assert await assign_duplicate_group(db_session, blank, user_id=USER) is None


async def test_regrouping_covers_material_ingested_before_grouping_existed(db_session) -> None:
    await _document(db_session, "a.pdf", PAPER)
    await _document(db_session, "b.pdf", RESCAN)
    await _document(db_session, "c.pdf", OTHER_PAPER)

    grouped = await regroup_all(db_session, USER)
    assert grouped == 2, "the pair groups; the different sitting does not"


# The same question bank, a different sitting: most of the text matches, but
# the date, the page count and the marks — the things students actually ask
# about — do not. Grouping these would hide one paper from every search.
REUSED_QUESTIONS = """CHUKA UNIVERSITY UNIVERSITY EXAMINATIONS
COSC 434: COMPONENT BASED ARCHITECTURES
STREAMS: BSC COMP SCI TIME: 2 HOURS
DAY/DATE: MONDAY 11/12/2023 2.30 P.M. - 4.30 P.M.
SECTION A: COMPULSORY: Answer all questions in this section
QUESTION ONE (30 Marks)
a) Differentiate between SOAP and WSDL as used in web services. [6 Marks]
b) How do you describe the deployment model in a component infrastructure? [4 Marks]
c) Discuss the strengths and weaknesses of UML as a modeling language to support
the design of component-based software systems. [6 Marks]
d) List different forms of components along with brief explanations. [4 Marks]
e) Discuss the two kinds of developing activities in component engineering. [4 Marks]
Question Three [20 marks]
a) Describe the communications between CCM CORBA components. [6 Marks]
b) What is the difference between BOA and POA? [4 Marks]
c) What is the difference between CLR and JVM? [6 Marks]
"""


def test_a_different_sitting_reusing_the_questions_is_not_a_duplicate() -> None:
    """The hard case, and the one that set the threshold: these two share most
    of their text and disagree about the date, which is what gets asked."""
    assert not same_document(PAPER, REUSED_QUESTIONS)
    # Mirrors the live corpus, where a reused question bank scores ~0.77 and a
    # rescan ~0.91. If this drops the test has stopped exercising the gap.
    assert 0.6 < similarity(shingles(PAPER), shingles(REUSED_QUESTIONS)) < 0.85


async def test_a_reused_question_bank_stays_separately_searchable(db_session) -> None:
    await _document(db_session, "COSC 434 (2).pdf", PAPER)
    later = await _document(db_session, "COSC 434.pdf", REUSED_QUESTIONS)

    assert await assign_duplicate_group(db_session, later, user_id=USER) is None
    assert later.duplicate_group_id is None
