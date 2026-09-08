"""Structure-aware chunking.

Chunk boundaries decide what a citation can point at, so they follow the shape
of the document rather than a fixed character count:

* **Notes** split on headings, then on paragraphs when a section is long.
* **Past papers** split on question boundaries, so a chunk is a question and a
  citation can name it.
* **Timetables and transcripts are not chunked at all.** They became rows
  during import; querying them is SQL, and embedding them would invite the
  model to answer from a fuzzy match when an exact answer exists.

Everything carries its page number, because the page is the citation.
"""

from __future__ import annotations

import re
from dataclasses import dataclass

# Document types that are structured data, not prose. Answering "what class is
# next" from a vector match over a timetable image would be strictly worse than
# the SQL that already answers it.
NOT_CHUNKED = frozenset({"timetable", "transcript"})

# A heading: markdown, an all-caps line, or a numbered section title.
_HEADING = re.compile(
    r"^(?:#{1,6}\s+\S.*|[A-Z][A-Z0-9 ,'&/()-]{4,80}|(?:\d+(?:\.\d+)*)[.)]\s+\S.{0,80})$"
)
# A question opener: "1.", "Q3", "Question 4", "(a)" at the start of a line.
_QUESTION = re.compile(r"^\s*(?:QUESTION\s+\d+|Q\s*\d+|\d{1,2}\s*[.)])(?:\s|$)", re.IGNORECASE)

TARGET_CHARS = 1200
MAX_CHARS = 2000
# Prose fragments shorter than this are noise — a stray header, a page number.
MIN_CHARS = 80
# Questions are different: "3. Define a regular grammar. (5 marks)" is short and
# is still the whole question. Dropping it would lose content the paper
# analytics later depend on.
MIN_QUESTION_CHARS = 20


@dataclass(frozen=True)
class Chunk:
    text: str
    page_no: int
    heading: str | None
    ordinal: int


def _flush(
    buffer: list[str], page_no: int, heading: str | None, ordinal: int, minimum: int
) -> list[Chunk]:
    text = "\n".join(buffer).strip()
    if len(text) < minimum:
        return []
    return [Chunk(text=text, page_no=page_no, heading=heading, ordinal=ordinal)]


def _split_oversized(chunk: Chunk, minimum: int = MIN_CHARS) -> list[Chunk]:
    """Break a section that is too long on paragraph boundaries."""
    if len(chunk.text) <= MAX_CHARS:
        return [chunk]
    parts: list[Chunk] = []
    buffer: list[str] = []
    size = 0
    for paragraph in chunk.text.split("\n\n"):
        if size + len(paragraph) > TARGET_CHARS and buffer:
            parts.append(
                Chunk(
                    text="\n\n".join(buffer).strip(),
                    page_no=chunk.page_no,
                    heading=chunk.heading,
                    ordinal=chunk.ordinal + len(parts),
                )
            )
            buffer, size = [], 0
        buffer.append(paragraph)
        size += len(paragraph)
    if buffer:
        parts.append(
            Chunk(
                text="\n\n".join(buffer).strip(),
                page_no=chunk.page_no,
                heading=chunk.heading,
                ordinal=chunk.ordinal + len(parts),
            )
        )
    return [part for part in parts if len(part.text) >= minimum]


def chunk_page(text: str, *, page_no: int, doc_type: str, start_ordinal: int = 0) -> list[Chunk]:
    """Split one page into retrievable chunks."""
    if doc_type in NOT_CHUNKED or not text.strip():
        return []

    by_question = doc_type in {"past_paper", "cat", "exam"}
    boundary = _QUESTION if by_question else _HEADING
    minimum = MIN_QUESTION_CHARS if by_question else MIN_CHARS
    chunks: list[Chunk] = []
    buffer: list[str] = []
    heading: str | None = None
    ordinal = start_ordinal

    for line in text.splitlines():
        stripped = line.strip()
        if stripped and boundary.match(stripped) and buffer:
            produced = _flush(buffer, page_no, heading, ordinal, minimum)
            for chunk in produced:
                chunks.extend(_split_oversized(chunk, minimum))
                ordinal += 1
            buffer = []
            heading = stripped[:500]
        elif stripped and boundary.match(stripped):
            heading = stripped[:500]
        buffer.append(line)

    for chunk in _flush(buffer, page_no, heading, ordinal, minimum):
        chunks.extend(_split_oversized(chunk, minimum))

    # Renumber so ordinals are contiguous within the page.
    return [
        Chunk(text=c.text, page_no=c.page_no, heading=c.heading, ordinal=start_ordinal + index)
        for index, c in enumerate(chunks)
    ]


def chunk_pages(pages: list[tuple[int, str]], *, doc_type: str) -> list[Chunk]:
    """Chunk a whole document, keeping ordinals monotonic across pages."""
    chunks: list[Chunk] = []
    for page_no, text in sorted(pages):
        chunks.extend(
            chunk_page(text, page_no=page_no, doc_type=doc_type, start_ordinal=len(chunks))
        )
    return chunks
