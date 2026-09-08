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
from collections.abc import Iterable
from dataclasses import dataclass
from datetime import UTC, datetime

from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.memory.embeddings import Embedder, embed_batch, is_stub, safe_embed
from app.models import Document, DocumentChunk, DocumentPage
from app.retrieval.chunking import NOT_CHUNKED, chunk_pages
from app.retrieval.duplicates import pages_differ_materially
from app.retrieval.scope import CorpusScope, document_filter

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


def _named_documents(documents: Iterable[Document], query_tokens: set[str]) -> set[str]:
    """Documents the question asked for by name.

    Scored on what distinguishes a filename from the others, not on what they
    share: every paper here is called "COSC 434 something", so those tokens
    carry no information and the "(2)" is the entire signal. A question that
    names nothing produces an empty set and everything ranks normally.
    """
    titles = {d.id: _tokens(d.filename) for d in documents}
    if len(titles) < 2:
        return set()
    common = set.intersection(*titles.values())
    return {
        document_id for document_id, tokens in titles.items() if query_tokens & (tokens - common)
    }


def _group_preferences(documents: Iterable[Document]) -> dict[str, set[str]]:
    """The tokens that distinguish each duplicate group's members from each
    other.

    Deliberately computed *within* the group rather than across the corpus.
    "COSC 434 (2).pdf" and "COSC 434 (3).pdf" differ by exactly one character;
    measured against the whole library they both look named by any question
    mentioning COSC 434, and the group ends up with two winners and therefore
    none. Measured against each other, the "2" is the entire signal.
    """
    groups: dict[str, dict[str, set[str]]] = {}
    for document in documents:
        if document.duplicate_group_id is not None:
            groups.setdefault(document.duplicate_group_id, {})[document.id] = _tokens(
                document.filename
            )
    return {
        group_id: set.intersection(*members.values())
        for group_id, members in groups.items()
        if len(members) > 1
    }


def _preferred_member(
    documents: Iterable[Document], shared: dict[str, set[str]], query_tokens: set[str]
) -> dict[str, str]:
    """The one member of each group the question actually asked for, if any."""
    scores: dict[str, dict[str, int]] = {}
    for document in documents:
        group_id = document.duplicate_group_id
        if group_id is None or group_id not in shared:
            continue
        distinctive = _tokens(document.filename) - shared[group_id]
        scores.setdefault(group_id, {})[document.id] = len(query_tokens & distinctive)

    preferred: dict[str, str] = {}
    for group_id, members in scores.items():
        best = max(members.values())
        winners = [document_id for document_id, score in members.items() if score == best]
        if best > 0 and len(winners) == 1:
            preferred[group_id] = winners[0]
    return preferred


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
    scope: CorpusScope = CorpusScope.PRODUCTION,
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
            # Synthetic fixtures are invisible unless a caller asks for them by
            # name. They read exactly like real papers, which is the point.
            document_filter(scope),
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
    # When a question names one member of a duplicate family — "according to
    # COSC 434 (2).pdf" — that member wins its group's slots. Otherwise the
    # collapse hides the very document that was asked for behind whichever
    # sibling happened to rank first, and the answer comes back as "the
    # passages only include page 2 of the paper you named".
    documents = [document for _chunk, document in rows]
    named = _named_documents(documents, query_tokens)
    preferred = _preferred_member(documents, _group_preferences(documents), query_tokens)

    per_document: dict[str, int] = {}
    group_texts: dict[str, list[tuple[str, str]]] = {}  # group -> (text, document id)
    best: list[tuple[int, float]] = []
    overflow: list[tuple[int, float]] = []
    for index, score in ranked:
        chunk, document = rows[index]
        key = document.duplicate_group_id or document.id

        if document.duplicate_group_id is not None:
            seen_here = group_texts.setdefault(key, [])
            same_page = next(
                (entry for entry in seen_here if not pages_differ_materially(chunk.text, entry[0])),
                None,
            )
            if same_page is not None:
                # The same page from two scans. Keep the named one if the
                # question named one, otherwise keep whoever got here first.
                if preferred.get(key) == document.id and same_page[1] != document.id:
                    best = [(i, s) for i, s in best if rows[i][0].text != same_page[0]]
                    seen_here.remove(same_page)
                    seen_here.append((chunk.text, document.id))
                    best.append((index, score))
                    continue
                # Dropped outright, not held in overflow: a second copy of a
                # page already selected can never be worth a slot, so it must
                # not come back when the fallback pads the results out.
                continue
            seen_here.append((chunk.text, document.id))

        # A question that names a document is *about* that document, so the
        # generic per-source cap must not keep its third page out. The cap
        # exists to stop one source crowding out others; here there are no
        # others being asked for.
        cap = limit if document.id in named else _MAX_PER_DOCUMENT
        if per_document.get(key, 0) < cap:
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
