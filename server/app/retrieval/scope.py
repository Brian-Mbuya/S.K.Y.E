"""Which corpus a query is allowed to see.

Synthetic fixtures exist so Phase 6 can be tested against material with a
published answer key. They are indistinguishable from real papers by design —
same course code, same structure, same examination language — which is exactly
why nothing may reach them by accident. A generated paper answering "when is my
exam" would be confident, correctly cited, and false.

So the default everywhere is PRODUCTION, and fixture access is something a
caller has to ask for by name. There is one filter, used by every path that
reads documents: retrieval, question answering, past-paper analytics, topic
signals, the benchmark runner, and anything the planner later consumes. Adding
a new reader means adding this filter, not remembering a convention.
"""

from __future__ import annotations

from enum import StrEnum

from sqlalchemy import ColumnElement, true

from app.models import Course, Document

# Provenance of material generated for testing rather than uploaded by the user.
SYNTHETIC_SOURCE_KIND = "synthetic_fixture"
NON_AUTHORITATIVE = "non_authoritative"


class CorpusScope(StrEnum):
    """What a caller is asking to read.

    PRODUCTION is the default on every function that takes a scope. FIXTURE and
    ALL are opt-in: a test harness, an ingestion script, or an explicitly
    scoped debugging query.
    """

    PRODUCTION = "production"
    FIXTURE = "fixture"
    ALL = "all"


# The semester the fixture ingester stamps on its course. Structural rather
# than a title substring, so filtering on it cannot be defeated by a rename.
FIXTURE_SEMESTER = "FIXTURE"


def course_filter(scope: CorpusScope = CorpusScope.PRODUCTION) -> ColumnElement[bool]:
    """The WHERE clause that keeps fixture *units* out of real lists.

    The document boundary was never enough on its own. A fixture course is
    isolated from retrieval but still appeared in the unit list, the dashboard
    and the planner's candidates — so Study showed eight units when there were
    seven, and every count derived from that list was quietly wrong.

    A wrong count is worse than a missing feature: it is the thing that makes a
    user stop believing the rest of the screen.
    """
    if scope is CorpusScope.PRODUCTION:
        return Course.semester != FIXTURE_SEMESTER
    if scope is CorpusScope.FIXTURE:
        return Course.semester == FIXTURE_SEMESTER
    return true()


def document_filter(scope: CorpusScope = CorpusScope.PRODUCTION) -> ColumnElement[bool]:
    """The WHERE clause for a scope, to be ANDed into any document query."""
    if scope is CorpusScope.PRODUCTION:
        return Document.synthetic.is_(False)
    if scope is CorpusScope.FIXTURE:
        return Document.synthetic.is_(True)
    return true()


def excludes_synthetic(scope: CorpusScope) -> bool:
    return scope is CorpusScope.PRODUCTION


def label(document: Document) -> str | None:
    """A warning to carry alongside an answer drawn from this document.

    Synthetic status has to survive summarisation: an answer built on fixture
    material must say so, or the isolation only holds inside the database.
    """
    if document.synthetic:
        return "Synthetic test material — not official course content."
    return None


# A guard for query construction: if a caller hands us something that is not a
# CorpusScope we fail closed rather than silently widening the corpus.
def coerce(scope: CorpusScope | str | None) -> CorpusScope:
    if scope is None:
        return CorpusScope.PRODUCTION
    if isinstance(scope, CorpusScope):
        return scope
    try:
        return CorpusScope(scope)
    except ValueError:
        return CorpusScope.PRODUCTION


__all__ = [
    "NON_AUTHORITATIVE",
    "SYNTHETIC_SOURCE_KIND",
    "CorpusScope",
    "coerce",
    "document_filter",
    "excludes_synthetic",
    "label",
]
