"""Temporal memory: asking about now, and asking about then, are different questions.

The safety property this module exists to hold:

    Historical retrieval is never a side effect of current-state retrieval.

Before claims existed, that was guaranteed by a wall — every reader filtered
``valid_to IS NULL``, so prior truth was unreachable and therefore unleakable.
The system was safe by being forgetful. Removing the wall to gain historical
reach reintroduces exactly one dangerous failure: a fact that *was* true
returned as though it *is* true.

So the mode is not a parameter with a permissive default; it is the shape of the
call. ``CURRENT`` cannot widen into history no matter what text it is given, and
the historical modes require an explicit instant or interval — there is no way to
ask "tell me everything ever" by accident.

Validity is world time, not record time. "I stopped going to the gym in August",
said on 1 September, is *recorded* in September and *valid from* August. A
system that conflates them answers "when Jarvis heard about it" while appearing
to answer "when it was true".
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import UTC, datetime
from enum import StrEnum

from sqlalchemy import ColumnElement, Select, and_, or_, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Claim, Entity, EntityAlias, Memory

# Claim strength, from the provenance relation recorded in 7B. This is what lets
# a lecturer's confirmation outrank an earlier guess on grounds other than being
# more recent.
STRENGTH = {"stated": 3, "extracted": 2, "derived": 1}

PRECISIONS = ("exact", "day", "month", "year", "unknown")

ACTIVE = "active"
RETIRED = "retired"
DISPUTED = "disputed"

SUPERSEDES = "supersedes"
CONTRADICTS = "contradicts"
CLARIFIES = "clarifies"
CONFIRMS = "confirms"


class TemporalMode(StrEnum):
    """What span of truth a query is asking about. No default that widens."""

    CURRENT = "current"  # true now; never returns a closed interval
    AS_OF = "as_of"  # true at one instant
    BETWEEN = "between"  # true at any point in an interval
    HISTORY = "history"  # every version, ordered — for "how did this change?"


@dataclass(frozen=True)
class MemoryQuery:
    """A question, and the span of time it is about.

    The mode is required to be coherent with its bounds: AS_OF without an
    instant, or BETWEEN without an interval, is a programming error rather than
    something to guess a default for. Guessing here is how a current-state
    question quietly becomes a historical one.
    """

    text: str = ""
    mode: TemporalMode = TemporalMode.CURRENT
    as_of: datetime | None = None
    start: datetime | None = None
    end: datetime | None = None
    subject: str | None = None
    predicate: str | None = None
    limit: int = 10

    def validate(self) -> None:
        if self.mode is TemporalMode.AS_OF and self.as_of is None:
            raise ValueError("as_of mode requires an instant")
        if self.mode is TemporalMode.BETWEEN and (self.start is None or self.end is None):
            raise ValueError("between mode requires both start and end")
        if self.mode is TemporalMode.BETWEEN and self.start and self.end and self.end < self.start:
            raise ValueError("between mode requires end >= start")
        if self.mode is TemporalMode.CURRENT and (self.as_of or self.start or self.end):
            # Silently ignoring them is how a current-state call ends up
            # answering a historical question that nobody meant to ask.
            raise ValueError("current mode takes no time bounds")


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


def temporal_filter(query: MemoryQuery, *, now: datetime | None = None) -> ColumnElement[bool]:
    """The WHERE clause for a mode. The only place a time window is decided."""
    moment = _as_utc(now or datetime.now(UTC))
    if query.mode is TemporalMode.CURRENT:
        # Belt and braces: open interval AND active status. A row can only reach
        # a current answer if both say so.
        return and_(Claim.valid_to.is_(None), Claim.status == ACTIVE)
    if query.mode is TemporalMode.AS_OF:
        at = _as_utc(query.as_of or moment)
        return and_(
            or_(Claim.valid_from.is_(None), Claim.valid_from <= at),
            or_(Claim.valid_to.is_(None), Claim.valid_to > at),
        )
    if query.mode is TemporalMode.BETWEEN:
        start, end = _as_utc(query.start or moment), _as_utc(query.end or moment)
        return and_(
            or_(Claim.valid_from.is_(None), Claim.valid_from <= end),
            or_(Claim.valid_to.is_(None), Claim.valid_to > start),
        )
    # HISTORY: every version, including retired ones. Only reachable by asking
    # for it by name.
    return Claim.id.is_not(None)


def _base(user_id: str) -> Select[tuple[Claim, Memory]]:
    return (
        select(Claim, Memory)
        .join(Memory, Memory.id == Claim.memory_id)
        .where(Claim.user_id == user_id, Claim.deleted_at.is_(None))
    )


async def query_claims(
    session: AsyncSession, user_id: str, query: MemoryQuery, *, now: datetime | None = None
) -> list[tuple[Claim, Memory]]:
    """Claims matching a question within its declared span of time."""
    query.validate()
    stmt = _base(user_id).where(temporal_filter(query, now=now))

    if query.subject:
        stmt = stmt.where(
            or_(
                Claim.subject_text.ilike(f"%{query.subject}%"),
                Claim.subject_entity_id == query.subject,
            )
        )
    if query.predicate:
        stmt = stmt.where(Claim.predicate == query.predicate)
    if query.text.strip():
        stmt = stmt.where(Memory.content.ilike(f"%{query.text.strip()}%"))

    # Strongest first, then most recently true. A disputed claim never outranks
    # an active one of the same strength.
    stmt = stmt.order_by(
        (Claim.status == ACTIVE).desc(),
        Claim.strength.desc(),
        Claim.valid_from.desc().nullslast(),
    ).limit(max(1, min(query.limit, 50)))
    return [(claim, memory) for claim, memory in (await session.execute(stmt)).all()]


async def resolve_entity(session: AsyncSession, user_id: str, name: str) -> Entity | None:
    """Find an entity by canonical name or alias. Exact, case-insensitive, no guessing."""
    needle = name.strip()
    if not needle:
        return None
    direct = (
        await session.execute(
            select(Entity).where(
                Entity.user_id == user_id,
                Entity.deleted_at.is_(None),
                Entity.canonical_name.ilike(needle),
            )
        )
    ).scalar_one_or_none()
    if direct is not None:
        return direct
    alias = (
        await session.execute(
            select(Entity)
            .join(EntityAlias, EntityAlias.entity_id == Entity.id)
            .where(
                EntityAlias.user_id == user_id,
                EntityAlias.alias.ilike(needle),
                Entity.deleted_at.is_(None),
            )
        )
    ).scalar_one_or_none()
    return alias


def classify_relation(existing: Claim, incoming: Claim) -> str | None:
    """How ``incoming`` stands to ``existing``. None when they are unrelated.

    The rule the review asked for, and the reason recency alone is not enough:

    - same value → ``confirms``. Corroboration, not replacement.
    - tighter dating of the same value → ``clarifies``.
    - different value, incoming is stronger → ``supersedes``. The lecturer's
      confirmation retires the earlier guess.
    - different value, incoming is weaker → ``contradicts``. A hedge does not
      overturn a confirmed fact just by arriving later, and the incoming claim
      is the one marked disputed.
    - different value, equal strength → ``supersedes`` on recency, which is the
      only case where "newer wins" is the right rule.
    """
    if existing.predicate != incoming.predicate:
        return None
    if (existing.subject_entity_id or existing.subject_text) != (
        incoming.subject_entity_id or incoming.subject_text
    ):
        return None

    same_value = (existing.object_entity_id or existing.object_text) == (
        incoming.object_entity_id or incoming.object_text
    )
    if same_value:
        tighter = PRECISIONS.index(incoming.valid_from_precision) < PRECISIONS.index(
            existing.valid_from_precision
        )
        return CLARIFIES if tighter else CONFIRMS

    if incoming.strength > existing.strength:
        return SUPERSEDES
    if incoming.strength < existing.strength:
        return CONTRADICTS
    return SUPERSEDES
