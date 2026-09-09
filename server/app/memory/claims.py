"""Recording a claim, and reconciling it with what was already believed.

The write side of temporal memory. One rule shapes it: **a new statement does
not automatically retire an old one**. Which of two conflicting claims wins is a
question about evidence, not about arrival order, and the strength that decides
it comes from the provenance relation 7B already records — stated beats
extracted beats derived.

That is what makes the CAT case come out right. "I think my CAT is on Friday" is
an inference about a belief; "the lecturer confirmed the CAT is Monday" is a
stated fact. The second retires the first because it is better evidence, and
would still do so if it had arrived in the same minute. The reverse — a hedge
arriving after a confirmation — leaves the confirmation standing and marks the
hedge disputed.
"""

from __future__ import annotations

from datetime import UTC, datetime

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.memory.temporal import (
    ACTIVE,
    CLARIFIES,
    CONFIRMS,
    CONTRADICTS,
    DISPUTED,
    PRECISIONS,
    RETIRED,
    RETRACTED,
    RETRACTS,
    STRENGTH,
    SUPERSEDES,
    classify_relation,
)
from app.models import Claim, ClaimRelation, Entity, EntityAlias, Memory


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


async def ensure_entity(
    session: AsyncSession, user_id: str, name: str, *, kind: str = "thing"
) -> Entity:
    """Get or create an entity by canonical name. Deterministic — no model involved."""
    from app.memory.temporal import resolve_entity

    found = await resolve_entity(session, user_id, name)
    if found is not None:
        return found
    entity = Entity(user_id=user_id, kind=kind, canonical_name=name.strip())
    session.add(entity)
    await session.flush()
    return entity


async def add_alias(
    session: AsyncSession, user_id: str, entity_id: str, alias: str, *, origin: str = "stated"
) -> EntityAlias | None:
    """Record another name for an entity. Idempotent; an alias belongs to one entity."""
    text = alias.strip()
    if not text:
        return None
    existing = (
        await session.execute(
            select(EntityAlias).where(EntityAlias.user_id == user_id, EntityAlias.alias.ilike(text))
        )
    ).scalar_one_or_none()
    if existing is not None:
        return existing
    row = EntityAlias(user_id=user_id, entity_id=entity_id, alias=text, origin=origin)
    session.add(row)
    await session.flush()
    return row


async def record_claim(
    session: AsyncSession,
    user_id: str,
    *,
    memory: Memory,
    predicate: str | None = None,
    subject_text: str | None = None,
    subject_entity_id: str | None = None,
    object_text: str | None = None,
    object_entity_id: str | None = None,
    relation: str = "stated",
    asserted_at: datetime | None = None,
    valid_from: datetime | None = None,
    valid_to: datetime | None = None,
    valid_from_precision: str = "exact",
    valid_to_precision: str = "exact",
    confidence: float = 1.0,
    timeless: bool = False,
    corrects_memory_id: str | None = None,
    now: datetime | None = None,
) -> tuple[Claim, list[ClaimRelation]]:
    """Write a claim and reconcile it against the ones already held.

    ``valid_from`` is **world time** and defaults to when the statement was made
    only because that is the common case, not because they are the same thing.
    A caller who knows the fact became true earlier passes it, with the
    precision it actually has — "sometime in August" is ``month``, and storing
    it as midnight on the 1st would be inventing knowledge.
    """
    moment = _as_utc(now or datetime.now(UTC))
    asserted = _as_utc(asserted_at) if asserted_at else moment
    if valid_from_precision not in PRECISIONS or valid_to_precision not in PRECISIONS:
        raise ValueError(f"precision must be one of {PRECISIONS}")

    claim = Claim(
        user_id=user_id,
        memory_id=memory.id,
        subject_entity_id=subject_entity_id,
        subject_text=subject_text,
        predicate=predicate,
        object_entity_id=object_entity_id,
        object_text=object_text,
        confidence=confidence,
        strength=STRENGTH.get(relation, 2),
        recorded_at=moment,
        asserted_at=asserted,
        # A timeless claim has no moment at which it became true. Defaulting it
        # to the assertion time would make every second opinion look like a
        # change of state, and quietly overwrite the first account.
        valid_from=None if timeless else (_as_utc(valid_from) if valid_from else asserted),
        valid_to=_as_utc(valid_to) if valid_to else None,
        valid_from_precision=valid_from_precision,
        valid_to_precision=valid_to_precision,
        status=ACTIVE,
    )
    session.add(claim)
    await session.flush()

    # An interval that was already over when it was reported — "I lived in
    # Nairobi from May to July", said in September — is not a current fact. If
    # the memory behind it stays open, ordinary recall offers a finished chapter
    # of the user's life as though it were today.
    if claim.valid_to is not None and memory.valid_to is None:
        memory.valid_to = claim.valid_to
        claim.status = RETIRED
        await session.flush()

    relations: list[ClaimRelation] = []
    if corrects_memory_id:
        retracted = await retract_claim(session, user_id, memory_id=corrects_memory_id, by=claim)
        if retracted is not None:
            relations.append(retracted)
        # A correction settles the matter; there is nothing left to reconcile
        # against, and running reconciliation would resurrect the mistake as a
        # competing claim.
        return claim, relations

    relations.extend(await reconcile(session, user_id, claim, now=moment))
    return claim, relations


async def reconcile(
    session: AsyncSession, user_id: str, incoming: Claim, *, now: datetime | None = None
) -> list[ClaimRelation]:
    """Relate a new claim to existing ones about the same subject and predicate.

    Only claims that are *currently* believed are candidates: reconciling
    against something already retired would resurrect a closed argument.
    """
    moment = _as_utc(now or datetime.now(UTC))
    if incoming.predicate is None:
        # An unstructured claim has nothing to conflict with. It is still a
        # temporal claim; it simply cannot be reconciled automatically.
        return []

    candidates = (
        (
            await session.execute(
                select(Claim).where(
                    Claim.user_id == user_id,
                    Claim.id != incoming.id,
                    Claim.deleted_at.is_(None),
                    Claim.predicate == incoming.predicate,
                    Claim.status.in_([ACTIVE, DISPUTED]),
                    Claim.valid_to.is_(None),
                )
            )
        )
        .scalars()
        .all()
    )

    written: list[ClaimRelation] = []
    for existing in candidates:
        relation = classify_relation(existing, incoming)
        if relation is None:
            continue
        written.append(await _link(session, user_id, incoming, existing, relation))

        if relation == SUPERSEDES:
            # The old fact stops being true in the world when the new one
            # starts, not when we happened to write it down.
            existing.valid_to = incoming.valid_from or moment
            existing.valid_to_precision = incoming.valid_from_precision
            existing.status = RETIRED
            # And the memory behind it stops being current, from the same
            # decision. Two places deciding what is current is two places to
            # disagree, and the disagreement would surface as a fact that is
            # retired in one layer and live in the other.
            retired_memory = await session.get(Memory, existing.memory_id)
            if retired_memory is not None and retired_memory.valid_to is None:
                retired_memory.valid_to = existing.valid_to
        elif relation == CONTRADICTS:
            incoming.status = DISPUTED
            if incoming.strength == existing.strength:
                # Two equally good accounts of one fixed fact. Neither is
                # evidence against the other, so neither may be reported as
                # settled — the honest state of the record is "these disagree".
                existing.status = DISPUTED
        elif relation == CONFIRMS:
            existing.confidence = min(1.0, existing.confidence + 0.1)
            # Corroboration is not a second copy of the fact.
            incoming.status = RETIRED
            incoming.valid_to = incoming.valid_from
        elif relation == CLARIFIES:
            # Same value, better dating: keep the sharper interval on the row
            # that already exists rather than starting a new history.
            existing.valid_from = incoming.valid_from
            existing.valid_from_precision = incoming.valid_from_precision
            incoming.status = RETIRED
            incoming.valid_to = incoming.valid_from

    await session.flush()
    return written


async def _link(
    session: AsyncSession, user_id: str, claim: Claim, related: Claim, relation: str
) -> ClaimRelation:
    row = ClaimRelation(
        user_id=user_id,
        claim_id=claim.id,
        related_claim_id=related.id,
        relation=relation,
        reason=(
            f"strength {claim.strength} vs {related.strength}"
            if relation in (SUPERSEDES, CONTRADICTS)
            else None
        ),
    )
    session.add(row)
    await session.flush()
    return row


async def retire_claim(
    session: AsyncSession,
    user_id: str,
    *,
    memory_id: str,
    at: datetime | None = None,
    precision: str = "exact",
    reason: str | None = None,
) -> Claim | None:
    """End a fact's validity when nothing replaces it.

    Supersession and expiry are different events and only one of them is
    detectable. "I moved to Nairobi" competes with "I live in Embu" and
    ``reconcile`` can see the conflict. "The semester is over" competes with
    nothing — no claim about *what units I take* arrives to displace the old
    one — so without this the fact stays live for ever and eventually gets
    reported as current. That is the exact failure mode temporal reach
    introduces, and it needs its own door rather than a cleverer inference.

    The *decision* comes from outside: the user saying it ended, ``forget``, or
    extraction emitting a DELETE. What happens then — placing the interval in
    world time and closing the memory behind it — is the system's job.
    """
    moment = _as_utc(at or datetime.now(UTC))
    claim = (
        await session.execute(
            select(Claim).where(
                Claim.user_id == user_id,
                Claim.memory_id == memory_id,
                Claim.deleted_at.is_(None),
                Claim.valid_to.is_(None),
            )
        )
    ).scalar_one_or_none()

    memory = await session.get(Memory, memory_id)
    if memory is not None and memory.user_id == user_id and memory.valid_to is None:
        memory.valid_to = moment

    if claim is None:
        return None
    claim.valid_to = moment
    claim.valid_to_precision = precision if precision in PRECISIONS else "exact"
    claim.status = RETIRED
    await session.flush()
    return claim


async def retract_claim(
    session: AsyncSession,
    user_id: str,
    *,
    memory_id: str,
    by: Claim,
) -> ClaimRelation | None:
    """Mark a claim as never having been true.

    Distinct from retirement, and the distinction matters. "I moved to Nairobi"
    ends the Embu interval — Embu *was* true, and a question about last month
    should still find it. "I was wrong, it was always Monday" does not end the
    Friday interval; there never was one. Retiring it instead would leave the
    mistake reachable as history, and Jarvis would one day recount it as
    something that had been the case.
    """
    target = (
        await session.execute(
            select(Claim).where(
                Claim.user_id == user_id,
                Claim.memory_id == memory_id,
                Claim.deleted_at.is_(None),
            )
        )
    ).scalar_one_or_none()
    if target is None:
        return None

    target.status = RETRACTED
    # Zero-length: true at no moment. Not "true until now".
    target.valid_to = target.valid_from
    memory = await session.get(Memory, memory_id)
    if memory is not None and memory.user_id == user_id and memory.valid_to is None:
        memory.valid_to = _as_utc(by.recorded_at)

    row = ClaimRelation(
        user_id=user_id,
        claim_id=by.id,
        related_claim_id=target.id,
        relation=RETRACTS,
        reason="retroactive correction: the earlier claim was never true",
    )
    session.add(row)
    await session.flush()
    return row
