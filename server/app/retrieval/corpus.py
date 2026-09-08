"""Building and searching the document corpus.

Hybrid retrieval: a vector ranking and a lexical ranking, fused with Reciprocal
Rank Fusion. RRF needs no score calibration between the two, which is exactly
why it is robust on a corpus this small (Cormack et al. 2009).

**Filter first, then rank.** Restricting to a unit or a document type is cheap
and eliminates most wrong answers before similarity is ever computed.
"""

from __future__ import annotations

import logging
import math
import re
from dataclasses import dataclass
from datetime import UTC, datetime

from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.memory.embeddings import Embedder, embed_batch, is_stub, safe_embed
from app.models import Document, DocumentChunk, DocumentPage
from app.retrieval.chunking import NOT_CHUNKED, chunk_pages
from app.retrieval.duplicates import pages_differ_materially

logger = logging.getLogger(__name__)

_WORD = re.compile(r"[a-z0-9]+")
_RRF_K = 60
# How many candidates each ranking contributes before fusion.
_CANDIDATES = 30
# At most this many passages from any one document in the final results.
#
# Without it, a long document or a set of near-duplicates takes every slot. Both
# happen here: one project document is two thirds of the corpus by chunk count,
# and five sittings of the same exam paper all answer "how long is the exam".
# Filling k with variations of one source looks like confidence and is actually
# the opposite — it hides the document that would have answered better.
_MAX_PER_DOCUMENT = 2


class RetrievalUnavailable(RuntimeError):
    """Retrieval cannot be served — usually because embeddings are the stub."""


@dataclass(frozen=True)
class Passage:
    chunk_id: str
    document_id: str
    document_title: str
    page_no: int
    heading: str | None
    text: str
    course_code: str | None
    score: float


def _tokens(text: str) -> set[str]:
    return set(_WORD.findall(text.lower()))


def _cosine(a: list[float], b: list[float]) -> float:
    if not a or not b or len(a) != len(b):
        return 0.0
    dot = sum(x * y for x, y in zip(a, b, strict=False))
    na = math.sqrt(sum(x * x for x in a))
    nb = math.sqrt(sum(y * y for y in b))
    return dot / (na * nb) if na and nb else 0.0


# --- building ---------------------------------------------------------------


async def index_document(session: AsyncSession, document: Document, *, embedder: Embedder) -> int:
    """(Re)build the chunks for one document. Idempotent.

    Existing chunks are removed first, so retrying after a failure cannot leave
    two copies of the same passage — which would let one document outvote every
    other in the fused ranking.
    """
    if document.doc_type in NOT_CHUNKED:
        logger.info(
            "skipping chunking for %s (%s is rows, not prose)", document.id, document.doc_type
        )
        return 0

    pages = list(
        (
            await session.execute(
                select(DocumentPage.id, DocumentPage.page_no, DocumentPage.text)
                .where(DocumentPage.document_id == document.id)
                .order_by(DocumentPage.page_no)
            )
        ).all()
    )
    page_id_by_no = {page_no: page_id for page_id, page_no, _ in pages}
    chunks = chunk_pages(
        [(page_no, text) for _, page_no, text in pages], doc_type=document.doc_type
    )

    await session.execute(delete(DocumentChunk).where(DocumentChunk.document_id == document.id))
    await session.flush()
    if not chunks:
        return 0

    vectors = await embed_batch(embedder, [chunk.text for chunk in chunks])
    now = datetime.now(UTC)
    for chunk, vector in zip(chunks, vectors, strict=False):
        session.add(
            DocumentChunk(
                user_id=document.user_id,
                document_id=document.id,
                page_id=page_id_by_no.get(chunk.page_no),
                page_no=chunk.page_no,
                course_id=document.course_id,
                doc_type=document.doc_type,
                ordinal=chunk.ordinal,
                heading=chunk.heading,
                text=chunk.text,
                embedding=vector,
                embedding_model=getattr(embedder, "model_version", "unknown"),
                embedding_version=getattr(embedder, "model_version", "unknown"),
                embedding_created_at=now if vector is not None else None,
            )
        )
    await session.flush()
    logger.info("indexed %d chunk(s) for %s", len(chunks), document.id)
    return len(chunks)


# --- searching --------------------------------------------------------------


async def search(
    session: AsyncSession,
    user_id: str,
    query: str,
    *,
    embedder: Embedder,
    course_id: str | None = None,
    doc_type: str | None = None,
    limit: int = 6,
) -> list[Passage]:
    """Hybrid search over the user's course material.

    Refuses rather than serving nonsense when embeddings are the stub: arbitrary
    neighbours returned with full confidence is the exact failure mode the
    citation rule exists to prevent.
    """
    if is_stub(embedder):
        raise RetrievalUnavailable(
            "Retrieval is not configured: embeddings are running on the development stub."
        )
    if not query.strip():
        return []

    # Filter first — cheap, and it removes most of the wrong answers before any
    # similarity is computed.
    stmt = (
        select(DocumentChunk, Document)
        .join(Document, Document.id == DocumentChunk.document_id)
        .where(
            DocumentChunk.user_id == user_id,
            Document.deleted_at.is_(None),
        )
    )
    if course_id:
        stmt = stmt.where(DocumentChunk.course_id == course_id)
    if doc_type:
        stmt = stmt.where(DocumentChunk.doc_type == doc_type)
    rows = list((await session.execute(stmt)).all())
    if not rows:
        return []

    query_vector = await safe_embed(embedder, query)
    query_tokens = _tokens(query)

    lexical: list[tuple[float, int]] = []
    vector_ranked: list[tuple[float, int]] = []
    for index, (chunk, document) in enumerate(rows):
        # The title counts as content. People say "according to lecture-5.pdf"
        # or "in my compilers notes", and where two documents are otherwise
        # interchangeable — two scans of one paper — naming one is the only
        # signal that distinguishes them.
        overlap = len(query_tokens & (_tokens(chunk.text) | _tokens(document.filename)))
        if overlap:
            lexical.append((overlap / max(len(query_tokens), 1), index))
        if query_vector is not None and chunk.embedding is not None:
            vector_ranked.append((_cosine(query_vector, list(chunk.embedding)), index))

    lexical.sort(reverse=True)
    vector_ranked.sort(reverse=True)

    # Reciprocal Rank Fusion: combine by rank, not by score, so the two
    # rankings need no shared scale.
    fused: dict[int, float] = {}
    for rank, (_score, index) in enumerate(lexical[:_CANDIDATES]):
        fused[index] = fused.get(index, 0.0) + 1.0 / (_RRF_K + rank + 1)
    for rank, (_score, index) in enumerate(vector_ranked[:_CANDIDATES]):
        fused[index] = fused.get(index, 0.0) + 1.0 / (_RRF_K + rank + 1)

    ranked = sorted(fused.items(), key=lambda item: item[1], reverse=True)

    # Diversify: take the best from each document first, then allow seconds,
    # rather than letting one source fill every slot.
    #
    # Documents grouped as near-duplicates are counted as one source here, so
    # two scans of the same paper cannot take two slots for the same sentence.
    # They can still both appear where their pages genuinely diverge — the
    # papers may be identical for four pages and differ on the fifth, and that
    # fifth page is exactly what someone is asking about.
    per_document: dict[str, int] = {}
    group_texts: dict[str, list[str]] = {}
    best: list[tuple[int, float]] = []
    overflow: list[tuple[int, float]] = []
    for index, score in ranked:
        chunk, document = rows[index]
        key = document.duplicate_group_id or document.id

        if document.duplicate_group_id is not None:
            seen_here = group_texts.setdefault(key, [])
            if any(not pages_differ_materially(chunk.text, other) for other in seen_here):
                overflow.append((index, score))
                continue
            seen_here.append(chunk.text)

        if per_document.get(key, 0) < _MAX_PER_DOCUMENT:
            per_document[key] = per_document.get(key, 0) + 1
            best.append((index, score))
        else:
            overflow.append((index, score))
        if len(best) == limit:
            break
    # If diversity left slots empty, fall back to the next best regardless.
    if len(best) < limit:
        best.extend(overflow[: limit - len(best)])

    passages: list[Passage] = []
    for index, score in best:
        chunk, document = rows[index]
        passages.append(
            Passage(
                chunk_id=chunk.id,
                document_id=document.id,
                document_title=document.filename,
                page_no=chunk.page_no,
                heading=chunk.heading,
                text=chunk.text,
                course_code=None,
                score=round(score, 5),
            )
        )
    return passages
