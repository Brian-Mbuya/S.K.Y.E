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
from datetime import UTC, datetime, timedelta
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
# Never true at all. A retroactive correction — "I was wrong, it was always
# Monday" — does not end an interval, it deletes one. Keeping the mistake as
# history would turn an error into something Jarvis could later recount.
RETRACTED = "retracted"

SUPERSEDES = "supersedes"
CONTRADICTS = "contradicts"
CLARIFIES = "clarifies"
CONFIRMS = "confirms"
RETRACTS = "retracts"

# What can honestly be said about a moment.
DEFINITE = "definite"
UNCERTAIN = "uncertain"
NO_EVIDENCE = "no_evidence"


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
    # A retracted claim was never true at any moment, so no historical mode may
    # reach it. Retirement and retraction differ exactly here: a retired fact is
    # history, a retracted one is a mistake, and letting a mistake be recounted
    # as "what was true then" is the subtler half of the false-memory problem.
    not_retracted = Claim.status != RETRACTED
    if query.mode is TemporalMode.AS_OF:
        at = _as_utc(query.as_of or moment)
        return and_(
            not_retracted,
            or_(Claim.valid_from.is_(None), Claim.valid_from <= at),
            or_(Claim.valid_to.is_(None), Claim.valid_to > at),
        )
    if query.mode is TemporalMode.BETWEEN:
        start, end = _as_utc(query.start or moment), _as_utc(query.end or moment)
        return and_(
            not_retracted,
            or_(Claim.valid_from.is_(None), Claim.valid_from <= end),
            or_(Claim.valid_to.is_(None), Claim.valid_to > start),
        )
    # HISTORY: every version that was ever true, including retired ones. Still
    # not the retracted ones — they never were.
    return not_retracted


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

    # A claim that arrives already closed is a historical insertion — "I lived
    # in Nairobi from May to July", said in September. It describes a finished
    # span and has no business retiring whatever is true now.
    if incoming.valid_to is not None and existing.valid_to is None:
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

    # Equal strength. Whether "newer wins" is right depends on what kind of fact
    # this is, and that is the distinction a timeless claim carries.
    #
    # A *state* has a moment at which it changed: "I live in Embu" then "I live
    # in Nairobi" is one life with two chapters, and the later claim supersedes.
    #
    # A *fixed fact* has no such moment. "The exam is in LT3" then "the exam is
    # in LT7" are two accounts of one unchanging thing, and one of them is
    # simply wrong. Picking the later one is not a resolution, it is a guess
    # dressed as an answer — so the record stays conflicted until better
    # evidence arrives.
    if existing.valid_from is None and incoming.valid_from is None:
        return CONTRADICTS
    if incoming.valid_from is not None and existing.valid_from is not None:
        # Normalised: SQLite hands these back naive, Postgres aware, and a
        # comparison that raises here would abort a write path.
        if _as_utc(incoming.valid_from) <= _as_utc(existing.valid_from):
            # A competing account of the same or an earlier period, not a change.
            return CONTRADICTS
    return SUPERSEDES


def fuzzy_window(instant: datetime, precision: str) -> tuple[datetime, datetime]:
    """The span a bound could actually fall in, given how well it is known.

    "Sometime in August" is a point somewhere in August, not the 1st. Any
    question about a moment inside that span cannot be answered from this bound
    — and answering anyway is inventing the precision that was never there.
    """
    at = _as_utc(instant)
    if precision in ("exact", "day"):
        start = at.replace(hour=0, minute=0, second=0, microsecond=0)
        return start, start + timedelta(days=1)
    if precision == "month":
        start = at.replace(day=1, hour=0, minute=0, second=0, microsecond=0)
        end = (
            start.replace(year=start.year + 1, month=1)
            if start.month == 12
            else start.replace(month=start.month + 1)
        )
        return start, end
    if precision == "year":
        start = at.replace(month=1, day=1, hour=0, minute=0, second=0, microsecond=0)
        return start, start.replace(year=start.year + 1)
    # "unknown": the bound gives no usable information about any moment.
    return datetime.min.replace(tzinfo=UTC), datetime.max.replace(tzinfo=UTC)


def verdict_for(claim: Claim, at: datetime) -> str:
    """Whether this claim definitely covers ``at``, definitely does not, or cannot say."""
    moment = _as_utc(at)
    if claim.status == RETRACTED:
        return NO_EVIDENCE

    if claim.valid_from is not None:
        lo, hi = fuzzy_window(claim.valid_from, claim.valid_from_precision)
        if lo <= moment < hi:
            return UNCERTAIN
        if moment < lo:
            return NO_EVIDENCE
    if claim.valid_to is not None:
        lo, hi = fuzzy_window(claim.valid_to, claim.valid_to_precision)
        if lo <= moment < hi:
            return UNCERTAIN
        if moment >= hi:
            return NO_EVIDENCE
    return DEFINITE


async def answer_as_of(session: AsyncSession, user_id: str, *, at: datetime, text: str = "") -> str:
    """What can honestly be said about ``at``, across everything on record.

    ``UNCERTAIN`` wins over ``DEFINITE``: if any claim's bounds are too coarse to
    place this moment, the record does not support a confident yes or no, and
    saying so is the correct answer rather than a failure to produce one.
    """
    stmt = _base(user_id)
    if text.strip():
        stmt = stmt.where(Memory.content.ilike(f"%{text.strip()}%"))
    rows = (await session.execute(stmt)).all()

    seen_definite = False
    for claim, _memory in rows:
        verdict = verdict_for(claim, at)
        if verdict == UNCERTAIN:
            return UNCERTAIN
        if verdict == DEFINITE:
            seen_definite = True
    return DEFINITE if seen_definite else NO_EVIDENCE
