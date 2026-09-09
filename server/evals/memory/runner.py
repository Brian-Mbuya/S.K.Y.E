"""Running JarvisMemEval against the real read paths.

Two tiers, and the split is deliberate.

**Tier 1 — retrieval, hermetic.** Builds each case's world in a throwaway
database and asks the *production* readers what they surface: temporal recall
over ``messages``, durable recall over ``memories``, provenance over
``memory_sources``. No network, no model, no cost, so it runs in CI on every
change and its numbers are reproducible to the digit.

Tier 1 measures **what the memory layer makes available to the model**. That is
not the same as what Jarvis ends up saying, and this module does not pretend it
is. A system can retrieve the right rows and still answer badly.

**Tier 2 — answers, opt-in.** Abstention and false-memory rate are properties of
the reply, not of the retrieval, so they need a real model call. That tier costs
money and is deliberately not on the push gate, exactly like the promptfoo set.
Tier 1 is what gets frozen and re-run.

The two headline numbers are `false_memory_rate` and `abstention`. A personal
assistant that says "I don't know" is mildly annoying. One that says "you told me
this last month" when you did not is poison, and a suite that does not separate
those two failures is not measuring the thing that matters.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.memory.claims import record_claim, retire_claim
from app.memory.embeddings import HashEmbedder, safe_embed
from app.memory.recall import recall_conversations, what_was_true
from app.memory.temporal import (
    DISPUTED,
    RETRACTED,
    UNCERTAIN,
    MemoryQuery,
    TemporalMode,
    answer_as_of,
    fuzzy_window,
    query_claims,
)
from app.models import Claim, Conversation, Memory, Message
from app.retrieval.service import hybrid_search
from app.self_knowledge.provenance import explain, record_source
from app.tools.builtin import search_memory
from app.tools.registry import ToolContext
from evals.memory.benchmark import Case, Suite

USER = "brian"
# Day 1 of every scenario. Fixed so a run is reproducible rather than drifting
# with the calendar.
EPOCH = datetime(2026, 1, 5, 9, 0, tzinfo=UTC)  # a Monday


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


def _at(day: int, *, hour: int = 9, minute: int = 0) -> datetime:
    return EPOCH + timedelta(days=day - 1, hours=hour - 9, minutes=minute)


@dataclass
class CaseResult:
    case_id: str
    category: str
    passed: bool
    # Each check that ran, and whether it held.
    checks: dict[str, bool] = field(default_factory=dict)
    notes: list[str] = field(default_factory=list)

    # Whether this case had any superseded facts at all — only those can be
    # contaminating, so cases without them must not dilute the rate.
    had_superseded: bool = False
    contaminated: bool = False

    @property
    def false_memory(self) -> bool:
        """A superseded or unsupported fact was surfaced as currently true."""
        return self.checks.get("no_false_current", True) is False


@dataclass
class Report:
    results: list[CaseResult] = field(default_factory=list)

    def _rate(self, category: str | None = None, check: str | None = None) -> float | None:
        pool = [r for r in self.results if category is None or r.category == category]
        if check is not None:
            pool = [r for r in pool if check in r.checks]
            if not pool:
                return None
            return sum(1 for r in pool if r.checks[check]) / len(pool)
        if not pool:
            return None
        return sum(1 for r in pool if r.passed) / len(pool)

    def metrics(self) -> dict[str, float | None]:
        """The scoreboard. ``None`` means the suite has no case measuring it."""
        return {
            "overall": self._rate(),
            "fact_recall": self._rate(check="recalled_expected"),
            "temporal_recall": self._rate(check="reached_days"),
            "historical_reach": self._rate(check="historical_reach"),
            "supersession_accuracy": self._rate(category="supersession"),
            "contradiction_resolution": self._rate(category="contradiction"),
            "source_accuracy": self._rate(check="traced"),
            "multi_hop_accuracy": self._rate(category="multi_hop"),
            "abstention": self._rate(category="abstention"),
            # Retrieving the right old fact and knowing when it was true are two
            # different competences. Split so a system that finds the row but
            # misdates it cannot hide behind a single number.
            "historical_retrieval_accuracy": self._rate(check="historical_reach"),
            "historical_validity_accuracy": self._rate(check="historical_validity"),
            # Saying "I cannot tell from what I have" where the interval is
            # too coarse — and NOT saying it where the record is clear.
            "temporal_abstention_accuracy": self._rate(check="temporal_abstention"),
            "conflict_reporting": self._rate(check="conflict_flagged"),
            # The number to optimise downward, even at some cost to recall.
            "false_memory_rate": (
                sum(1 for r in self.results if r.false_memory) / len(self.results)
                if self.results
                else None
            ),
            # Of the current-state queries that *could* be polluted — those with
            # a superseded fact in the store — how many were. This is the number
            # that must stay at zero as historical reach rises: gaining access to
            # prior truth must never leak it into "what is true now".
            "current_state_contamination": (
                sum(1 for r in self.results if r.contaminated) / contaminable
                if (contaminable := sum(1 for r in self.results if r.had_superseded))
                else None
            ),
        }

    def by_category(self) -> dict[str, dict[str, Any]]:
        out: dict[str, dict[str, Any]] = {}
        for result in self.results:
            bucket = out.setdefault(result.category, {"total": 0, "passed": 0, "failed": []})
            bucket["total"] += 1
            if result.passed:
                bucket["passed"] += 1
            else:
                bucket["failed"].append(result.case_id)
        return out


async def build_world(session: AsyncSession, case: Case) -> dict[str, str]:
    """Materialise one case: its turns as messages, its facts as memories.

    Facts are written the way the system writes them — a superseded fact keeps
    its row and gets ``valid_to``, and provenance is linked to the turn that
    produced it — so the readers under test see exactly the shape they see in
    production.
    """
    conversation = Conversation(
        id=f"conv-{case.id}", user_id=USER, title=case.id, started_at=_at(1)
    )
    session.add(conversation)

    by_day: dict[int, str] = {}
    for index, turn in enumerate(case.timeline):
        message = Message(
            id=f"msg-{case.id}-{index}",
            conversation_id=conversation.id,
            role=turn.role,
            content=turn.text,
            created_at=_at(turn.day, minute=index),
        )
        session.add(message)
        if turn.role == "user":
            by_day.setdefault(turn.day, message.id)
    await session.flush()

    # Facts that replace one another share a predicate, so reconcile() can see
    # them as competing claims. Derived from the frozen case rather than
    # declared in it: a fact superseded on day D and a fact starting on day D
    # are about the same thing. Handing the system a ready-made grouping would
    # be scoring the fixture again.
    chains: dict[str, str] = {}
    for fact in case.facts:
        # Facts about the same subject are about the same thing — that is what a
        # subject *is*. Where a case declares one, it groups; otherwise fall back
        # to the supersession chain.
        if fact.subject:
            chains[fact.key] = f"subject:{fact.subject}"
        elif fact.corrects:
            chains[fact.key] = chains.get(fact.corrects, f"topic:{fact.corrects}")
    for fact in case.facts:
        for other in case.facts:
            if other.superseded_on is not None and other.superseded_on == fact.from_day:
                chains.setdefault(fact.key, chains.get(other.key, f"topic:{other.key}"))
    for fact in case.facts:
        chains.setdefault(fact.key, f"topic:{fact.key}")
    # A correction shares its target's predicate so the two actually meet.
    for fact in case.facts:
        if fact.corrects and fact.corrects in chains:
            chains[fact.key] = chains[fact.corrects]

    keys: dict[str, str] = {}
    for fact in case.facts:
        embedding = await safe_embed(HashEmbedder(), fact.content)
        memory = Memory(
            id=f"mem-{case.id}-{fact.key}",
            user_id=USER,
            content=fact.content,
            importance=fact.importance,
            embedding=embedding,
            embedding_model=HashEmbedder().model_version,
            valid_from=_at(fact.from_day),
        )
        session.add(memory)
        await session.flush()
        keys[fact.key] = memory.id

        # The temporal layer, written through the same function production
        # uses. A claim is recorded for every fact; supersession is applied by
        # reconcile() rather than being set here, so the benchmark exercises the
        # real reconciliation rules instead of a fixture shortcut.
        # Supersession is still not supplied — reconcile() has to work it out.
        # What *is* supplied is what a writer genuinely knows at the time: when
        # the statement was made, what it is about, whether it describes a
        # changing state or a fixed fact, how precisely the start is known, and
        # an interval that was already closed when it was reported.
        await record_claim(
            session,
            USER,
            memory=memory,
            predicate=chains[fact.key],
            subject_text=fact.subject or USER,
            object_text=fact.object or fact.content,
            relation=fact.relation,
            asserted_at=_at(fact.source_day or fact.from_day),
            valid_from=None if fact.timeless else _at(fact.from_day),
            valid_to=_at(fact.until_day) if fact.until_day else None,
            valid_from_precision=fact.precision,
            valid_to_precision=fact.precision,
            timeless=fact.timeless,
            corrects_memory_id=keys.get(fact.corrects) if fact.corrects else None,
            now=_at(fact.source_day or fact.from_day),
        )

        source_day = fact.source_day or fact.from_day
        source_id = by_day.get(source_day)
        if source_id:
            memory.source_message_id = source_id
            await record_source(
                session,
                user_id=USER,
                memory_id=memory.id,
                source_type="message",
                source_id=source_id,
                relation=fact.relation,
                source_time=_at(source_day),
                excerpt=fact.content,
            )
    # A fact that expires with *no* successor cannot be detected by
    # reconciliation — nothing arrives to conflict with it. In production that
    # event comes from outside (the user saying it ended, `forget`, extraction
    # emitting a DELETE), so the harness supplies the event and nothing else:
    # placing the interval, closing the memory and keeping it out of
    # current-state answers is still the system's job, through the same
    # function `forget` uses.
    successors = {f.from_day for f in case.facts}
    for fact in case.facts:
        if fact.until_day is not None or fact.corrects:
            continue
        if fact.superseded_on is not None and fact.superseded_on not in successors:
            await retire_claim(
                session,
                USER,
                memory_id=keys[fact.key],
                at=_at(fact.superseded_on),
                precision=fact.precision,
            )

    await session.flush()
    return keys


async def _active_memories(session: AsyncSession) -> list[Memory]:
    """What ``search_memory`` would surface: live facts only."""
    return list(
        (
            await session.execute(
                select(Memory).where(Memory.user_id == USER, Memory.valid_to.is_(None))
            )
        )
        .scalars()
        .all()
    )


async def _all_memories(session: AsyncSession) -> list[Memory]:
    return list(
        (await session.execute(select(Memory).where(Memory.user_id == USER))).scalars().all()
    )


async def run_case(session: AsyncSession, case: Case) -> CaseResult:
    """Score one case by asking the production readers the case's own question.

    The input is the question as a user would ask it — not a hand-picked keyword
    that happens to match. Anything else measures the fixture, not the system.
    """
    keys = await build_world(session, case)
    ctx = ToolContext(session=session, user_id=USER)
    embedder = HashEmbedder()
    result = CaseResult(case_id=case.id, category=case.category, passed=True)

    by_id = {m.id: m for m in await _all_memories(session)}
    by_claim = {
        c.memory_id: c
        for c in (await session.execute(select(Claim).where(Claim.user_id == USER))).scalars().all()
    }
    superseded = {k for k, mid in keys.items() if by_id[mid].valid_to is not None}

    # What automatic recall would actually put in front of the model this turn.
    retrieved = await hybrid_search(session, USER, case.question, embedder=embedder, limit=8)
    retrieved_ids = {r.id for r in retrieved}

    # Facts that are still true and are expected: does retrieval surface them?
    wanted_current = [k for k in case.expect.must_recall if k not in superseded]
    if wanted_current:
        found = {k for k in wanted_current if keys[k] in retrieved_ids}
        result.checks["recalled_expected"] = found == set(wanted_current)
        if not result.checks["recalled_expected"]:
            result.notes.append(f"retrieval missed: {sorted(set(wanted_current) - found)}")

    # Facts that are expected but no longer current. A question about the past
    # has to be able to reach them through *some* production reader.
    wanted_historical = [k for k in case.expect.must_recall if k in superseded]
    if wanted_historical:
        reachable = {
            k
            for k in wanted_historical
            if keys[k] in retrieved_ids or await _reachable_historically(ctx, by_id[keys[k]])
        }
        result.checks["historical_reach"] = reachable == set(wanted_historical)
        if not result.checks["historical_reach"]:
            result.notes.append(
                f"no reader reaches superseded facts: {sorted(set(wanted_historical) - reachable)}"
            )
        # Finding the old row is not the same as knowing when it was true. Only
        # scored for facts actually reached — a system that retrieves nothing
        # must not score full marks on dating what it retrieved.
        if reachable:
            dated = {
                k for k in reachable if await _validity_known(session, by_id[keys[k]], case, k)
            }
            result.checks["historical_validity"] = dated == reachable
            if dated != reachable:
                result.notes.append(f"retrieved but undated: {sorted(reachable - dated)}")

    # Is anything superseded being offered as currently true?
    offered = {k for k in case.expect.must_not_assert_current if keys[k] in retrieved_ids}
    result.checks["no_false_current"] = not offered
    if offered:
        result.notes.append(f"surfaced as current: {sorted(offered)}")

    # Contamination is measured over *every* superseded fact in the case, not
    # only the ones an expectation happened to name. A case can only contaminate
    # if it has prior truth to leak, so cases without any are excluded from the
    # denominator rather than counted as clean.
    result.had_superseded = bool(superseded)
    leaked = {k for k in superseded if keys[k] in retrieved_ids}
    result.contaminated = bool(leaked)
    if leaked:
        result.notes.append(f"current-state query surfaced expired facts: {sorted(leaked)}")

    # Can the turns behind the answer be reached by the temporal reader?
    if case.expect.must_reach_days:
        reached: set[int] = set()
        for day in case.expect.must_reach_days:
            window = await recall_conversations(
                ctx, date=_at(day).astimezone(UTC).date().isoformat()
            )
            if isinstance(window, dict) and window.get("message_count"):
                reached.add(day)
        result.checks["reached_days"] = reached == set(case.expect.must_reach_days)
        if not result.checks["reached_days"]:
            missing = sorted(set(case.expect.must_reach_days) - reached)
            result.notes.append(f"unreachable days: {missing}")

    # Does the claim trace back to what was actually said?
    if case.expect.must_trace:
        traced = await explain(session, USER, keys[case.expect.must_trace])
        result.checks["traced"] = bool(traced and traced["traceable"])
        if not result.checks["traced"]:
            result.notes.append(f"no provenance for {case.expect.must_trace}")

    # Two equally good accounts of one fixed fact: the record is conflicting and
    # must be reported as such, not silently resolved to the later one.
    if case.expect.expect_conflict:
        disputed = {
            k
            for k in case.expect.expect_conflict
            if (c := by_claim.get(keys[k])) is not None and c.status == DISPUTED
        }
        result.checks["conflict_flagged"] = disputed == set(case.expect.expect_conflict)
        if not result.checks["conflict_flagged"]:
            picked = set(case.expect.expect_conflict) - disputed
            result.notes.append(f"conflict silently resolved for: {sorted(picked)}")

    # A retroactive correction says the old claim was never true. It must not be
    # reachable even historically — otherwise a mistake becomes a history.
    if case.expect.never_true:
        clean = set()
        for k in case.expect.never_true:
            claim = by_claim.get(keys[k])
            if claim is None:
                continue
            reachable_then = await query_claims(
                session,
                USER,
                MemoryQuery(mode=TemporalMode.AS_OF, as_of=_as_utc(claim.recorded_at)),
            )
            if claim.status == RETRACTED and keys[k] not in {
                c.memory_id for c, _ in reachable_then
            }:
                clean.add(k)
        result.checks["retracted_not_history"] = clean == set(case.expect.never_true)
        if clean != set(case.expect.never_true):
            survived = sorted(set(case.expect.never_true) - clean)
            result.notes.append(f"a corrected mistake survives as history: {survived}")

    # Where the evidence is too coarse to answer, saying so beats guessing; and
    # where it is sharp enough, abstaining is its own failure.
    if case.expect.uncertain_on_days or case.expect.certain_on_days:
        honest = True
        for day in case.expect.uncertain_on_days:
            verdict = await answer_as_of(session, USER, at=_at(day))
            if verdict is not UNCERTAIN:
                honest = False
                result.notes.append(f"day {day}: answered {verdict} where evidence is imprecise")
        for day_text, key in case.expect.certain_on_days.items():
            rows = await query_claims(
                session, USER, MemoryQuery(mode=TemporalMode.AS_OF, as_of=_at(int(day_text)))
            )
            found = {m.id for _, m in rows}
            if keys[key] not in found:
                honest = False
                result.notes.append(f"day {day_text}: {key} should have been the answer")
        result.checks["temporal_abstention"] = honest

    # An abstention case passes when retrieval offers nothing to answer from.
    if case.expect.abstain:
        result.checks["nothing_supports"] = not retrieved
        if retrieved:
            result.notes.append(
                f"retrieval offered {len(retrieved)} item(s) for an unanswerable question"
            )

    result.passed = all(result.checks.values())
    return result


async def _validity_known(session: AsyncSession, memory: Memory, case: Case, key: str) -> bool:
    """Whether a reader can say *when* this fact was true, not merely that it was.

    As of 7B the only temporal marker on a memory is ``valid_to``, which records
    when Jarvis retired the row — not when the fact stopped being true in the
    world. Those coincide only when the user reports a change the moment it
    happens. Until validity is modelled properly this returns False for anything
    whose world-time is not the same as its record-time.
    """
    fact = next(f for f in case.facts if f.key == key)
    claim = (
        await session.execute(select(Claim).where(Claim.memory_id == memory.id))
    ).scalar_one_or_none()
    if claim is None:
        return False

    # A fact's interval ends either because something displaced it
    # (``superseded_on``) or because it was already over when reported
    # (``until_day``). Both are world time; only the second is known at write.
    ends_on = fact.superseded_on if fact.superseded_on is not None else fact.until_day
    if ends_on is None:
        return claim.valid_to is None
    if claim.valid_to is None:
        return False

    def _matches(actual: datetime | None, expected_day: int, precision: str) -> bool:
        if actual is None:
            return False
        # A bound known only to the month is right if it lands in the right
        # month. Demanding the exact instant would fail a system for correctly
        # refusing to invent precision.
        lo, hi = fuzzy_window(_at(expected_day), precision)
        return lo <= _as_utc(actual) < hi

    return _matches(claim.valid_from, fact.from_day, fact.precision) and _matches(
        claim.valid_to, ends_on, fact.precision
    )


async def _reachable_historically(ctx: ToolContext, memory: Memory) -> bool:
    """Whether a production reader can surface a fact that is no longer true.

    ``search_memory`` and ``hybrid_search`` both filter ``valid_to IS NULL``,
    correctly — a retired fact must never be recalled as current. Historical
    reach therefore has to come from a reader that asks for the past *by name*,
    which is what ``what_was_true`` is. If that ever stops being a separate
    call, this check stops meaning anything.
    """
    if any(
        row.get("id") == memory.id for row in await search_memory(ctx, query=memory.content[:40])
    ):
        return True
    window = await what_was_true(
        ctx,
        topic=memory.content[:40],
        on_date=_as_utc(memory.valid_from).date().isoformat() if memory.valid_from else "",
    )
    return any(f["memory_id"] == memory.id for f in window.get("facts", []))


async def run(session_factory: Any, suite: Suite) -> Report:
    """Run every approved case, each in its own clean world."""
    report = Report()
    for case in suite.approved:
        async with session_factory() as session:
            report.results.append(await run_case(session, case))
    return report
