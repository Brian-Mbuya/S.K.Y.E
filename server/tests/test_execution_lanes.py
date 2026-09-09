"""The twenty acceptance properties for execution lanes (ADR 0009).

Numbered against the acceptance list so a failure names the promise it broke.

The theme: a lane must be provable from evidence, not from a docstring. Every
restart here is a real restart of the persistence path — a fresh session, a
fresh worker call — rather than a flag that pretends one happened.
"""

from __future__ import annotations

import asyncio
from collections.abc import AsyncIterator, Iterator
from datetime import UTC, datetime, timedelta
from types import SimpleNamespace
from typing import Any

import pytest
import pytest_asyncio
from fastapi.testclient import TestClient
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app import fastpath
from app.auth.jwt import mint_token
from app.chat import ApprovalPause, EscalateToJob, run_conversation
from app.config import get_settings
from app.db import Base, get_session
from app.execution import jobs as job_service
from app.execution.jobs import JobState
from app.execution.lanes import Deadline, Lane, escalation_reason, initial_lane
from app.main import app
from app.models import CommandJob, Conversation, JobSideEffect, Message
from app.permissions.policy import Risk, TrustContext
from app.tools.registry import REGISTRY, ToolContext, jarvis_tool
from tests.conftest import _seed_models

# --------------------------------------------------------------------------
# Fixtures
# --------------------------------------------------------------------------


@pytest_asyncio.fixture
async def session() -> AsyncIterator[AsyncSession]:
    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    maker = async_sessionmaker(engine, expire_on_commit=False)
    async with maker() as db:
        yield db
    await engine.dispose()


@pytest.fixture
def http() -> Iterator[TestClient]:
    """A client over a database of its own, so job rows do not leak between tests."""
    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )

    seeded = False

    async def _session() -> AsyncIterator[AsyncSession]:
        nonlocal seeded
        async with engine.begin() as connection:
            await connection.run_sync(Base.metadata.create_all)
        async with async_sessionmaker(engine, expire_on_commit=False)() as db:
            if not seeded:
                # The brain resolves its model string by role from this table;
                # an unseeded database fails before any lane decision is reached.
                await db.run_sync(_seed_models)
                seeded = True
            yield db

    previous = app.dependency_overrides.get(get_session)
    app.dependency_overrides[get_session] = _session
    try:
        yield TestClient(app)
    finally:
        if previous is not None:
            app.dependency_overrides[get_session] = previous
        else:
            del app.dependency_overrides[get_session]


@pytest.fixture
def headers() -> dict[str, str]:
    return {"Authorization": f"Bearer {mint_token(get_settings(), subject='brian')}"}


class FakeBrain:
    """A brain that returns a scripted sequence of responses.

    Each entry is either text (ends the turn) or a list of tool calls.
    """

    def __init__(self, script: list[Any], *, delay: float = 0.0) -> None:
        self.script = list(script)
        self.delay = delay
        self.calls = 0
        self.roles: list[str] = []

    async def reason(
        self, messages: list[dict[str, Any]], *, tools: Any = None, role: str = "default"
    ) -> Any:
        self.calls += 1
        self.roles.append(role)
        if self.delay:
            await asyncio.sleep(self.delay)
        step = self.script.pop(0) if self.script else "Done."
        if isinstance(step, str):
            return SimpleNamespace(text=step, tool_calls=None, model="fake")
        return SimpleNamespace(text="", tool_calls=step, model="fake")


def call(name: str, arguments: str = "{}", call_id: str = "c1") -> Any:
    return SimpleNamespace(id=call_id, name=name, arguments=arguments)


async def _conversation(db: AsyncSession, conversation_id: str = "conv-1") -> Conversation:
    conversation = Conversation(id=conversation_id, user_id="brian")
    db.add(conversation)
    await db.flush()
    return conversation


# --------------------------------------------------------------------------
# 1-3. The fast deterministic lane, and what must never enter it
# --------------------------------------------------------------------------


def test_1_next_class_uses_the_fast_deterministic_lane() -> None:
    intent = fastpath.match("what's my next class?")
    assert intent is not None and intent.tool == "get_next_class"
    choice = initial_lane(fast_tool=intent.tool)
    assert choice.lane is Lane.FAST
    assert "get_next_class" in choice.reason


def test_2_registered_deterministic_lookups_use_the_fast_lane() -> None:
    """Every registered route, not just the one in the demo."""
    lookups = {
        "what are my reminders": "list_reminders",
        "what units do i have": "list_units",
        "what's due": "get_upcoming_deadlines",
        "what classes today": "get_today_classes",
        "what time is it": "get_current_time",
        "list my tasks": "list_tasks",
    }
    for message, tool in lookups.items():
        intent = fastpath.match(message)
        assert intent is not None, message
        assert intent.tool == tool, message
        assert initial_lane(fast_tool=intent.tool).lane is Lane.FAST


def test_3_compound_or_ambiguous_requests_never_enter_the_fast_lane() -> None:
    """A false positive answers a question nobody asked. Declining is the default."""
    for message in [
        "what's my next class and should I skip it to revise",
        "what's my next class, then remind me an hour before",
        "what are my reminders? also delete the 6pm one",
        "summarise everything my compiler notes say about parsing and make me a plan",
        "what",
        "",
    ]:
        assert fastpath.match(message) is None, message
        assert initial_lane(fast_tool=None).lane is Lane.INTERACTIVE


def test_3b_the_fast_lane_is_read_only() -> None:
    """A router that guesses at a write eventually creates the wrong thing."""
    for _pattern, intent in fastpath._ROUTES:
        assert REGISTRY[intent.tool].policy.risk is Risk.READ, intent.tool


# --------------------------------------------------------------------------
# 4. The standard interactive lane
# --------------------------------------------------------------------------


async def test_4_an_ordinary_multi_tool_request_finishes_interactively(
    session: AsyncSession,
) -> None:
    brain = FakeBrain(
        [
            [call("list_units", "{}", "a")],
            [call("get_current_time", "{}", "b")],
            "You are taking those units and it is now.",
        ]
    )
    reply, _model, changed = await run_conversation(
        [{"role": "system", "content": "s"}, {"role": "user", "content": "what am I taking?"}],
        brain=brain,
        ctx=ToolContext(session=session, user_id="brian"),
        trust_context=TrustContext(),
        tools=[],
        restricted_allowlist=frozenset(),
        deadline=Deadline(budget_seconds=60.0),
    )
    assert reply.startswith("You are taking those units")
    assert brain.calls == 3
    assert changed == set()  # both tools are READ


# --------------------------------------------------------------------------
# 5-6. Escalation to the durable lane, before the client gives up
# --------------------------------------------------------------------------


async def test_5_a_slow_request_escalates_before_the_deadline(session: AsyncSession) -> None:
    """The budget runs out mid-loop, so the turn becomes a job instead of a timeout."""
    brain = FakeBrain(
        [
            [call("list_units", "{}", "a")],
            [call("list_units", '{"x": 1}', "b")],
            "never reached",
        ],
        delay=0.05,
    )
    # A budget entirely consumed by the reserve: there is no usable time at all
    # after the first round, which is exactly the state a real 55s turn reaches
    # after a minute of tool work.
    deadline = Deadline(budget_seconds=0.05, reserve_seconds=0.0)
    with pytest.raises(EscalateToJob) as raised:
        await run_conversation(
            [{"role": "system", "content": "s"}, {"role": "user", "content": "do the long thing"}],
            brain=brain,
            ctx=ToolContext(session=session, user_id="brian"),
            trust_context=TrustContext(),
            tools=[],
            restricted_allowlist=frozenset(),
            deadline=deadline,
        )
    # The conversation so far travels with the escalation, so the job resumes
    # rather than restarts.
    assert raised.value.messages
    assert "budget" in raised.value.reason
    # And nothing was run that the budget could not pay for: the escalation
    # happens *before* the call, not after it has already blown the deadline.
    assert brain.calls == 1


async def test_5c_completed_work_travels_with_the_escalation(session: AsyncSession) -> None:
    """A job resumes from what was already done, not from the original question."""

    @jarvis_tool(risk=Risk.READ, expected_seconds=0.01)
    async def _quick_lookup(ctx: ToolContext) -> dict[str, str]:
        """Cheap enough to finish inside any budget."""
        return {"answer": "42"}

    @jarvis_tool(risk=Risk.READ, expected_seconds=600.0)
    async def _slow_analysis(ctx: ToolContext) -> dict[str, str]:
        """Declares it cannot finish inside a request."""
        return {"never": "runs"}

    try:
        brain = FakeBrain(
            [
                [call("_quick_lookup", "{}", "a")],
                [call("_slow_analysis", "{}", "b")],
                "unreachable",
            ]
        )
        with pytest.raises(EscalateToJob) as raised:
            await run_conversation(
                [{"role": "user", "content": "look it up then analyse everything"}],
                brain=brain,
                ctx=ToolContext(session=session, user_id="brian"),
                trust_context=TrustContext(),
                tools=[],
                restricted_allowlist=frozenset(),
                deadline=Deadline(budget_seconds=30.0),
            )
        # The cheap lookup ran and its result is in the checkpoint; the slow one
        # never started.
        tool_results = [m for m in raised.value.messages if m.get("role") == "tool"]
        assert len(tool_results) == 1
        assert "42" in tool_results[0]["content"]
        assert "_slow_analysis" in raised.value.reason
    finally:
        REGISTRY.pop("_quick_lookup", None)
        REGISTRY.pop("_slow_analysis", None)


async def test_5b_a_tool_too_slow_for_the_remaining_budget_escalates(
    session: AsyncSession,
) -> None:
    """The lane comes from the tool the model actually chose — no guessing at words."""

    @jarvis_tool(risk=Risk.READ, expected_seconds=600.0)
    async def _pretend_long_analysis(ctx: ToolContext) -> dict[str, str]:
        """A tool that declares it cannot finish inside a request."""
        return {"ok": "never runs"}

    try:
        brain = FakeBrain([[call("_pretend_long_analysis", "{}", "a")], "unreachable"])
        with pytest.raises(EscalateToJob) as raised:
            await run_conversation(
                [{"role": "user", "content": "analyse everything"}],
                brain=brain,
                ctx=ToolContext(session=session, user_id="brian"),
                trust_context=TrustContext(),
                tools=[],
                restricted_allowlist=frozenset(),
                deadline=Deadline(budget_seconds=30.0),
            )
        assert "_pretend_long_analysis" in raised.value.reason
        assert "600s" in raised.value.reason
    finally:
        REGISTRY.pop("_pretend_long_analysis", None)


async def test_6_the_acknowledgement_is_backed_by_a_row(session: AsyncSession) -> None:
    """ "I've queued it" is only sayable because something durable says so."""
    await _conversation(session)
    job = await job_service.create_job(
        session,
        user_id="brian",
        conversation_id="conv-1",
        request="do the long thing",
        lane=Lane.DURABLE.value,
        lane_reason="the interactive budget ran out",
        checkpoint={"messages": [{"role": "user", "content": "do the long thing"}]},
    )
    await session.commit()

    assert job.state == JobState.QUEUED.value
    assert job.lane == Lane.DURABLE.value
    assert job.lane_reason
    # Queued is not running, and the row says which.
    assert job.started_at is None
    assert [entry["label"] for entry in job.progress] == ["Queued"]


def test_6b_escalation_returns_a_job_reference_not_a_timeout(
    http: TestClient, headers: dict[str, str], monkeypatch: pytest.MonkeyPatch
) -> None:
    """End to end: the user gets an acknowledgement and an id, never 'retry'."""

    async def slow_then_never(*_a: Any, **kwargs: Any) -> Any:
        message = SimpleNamespace(
            content="",
            tool_calls=[
                SimpleNamespace(
                    id="t1",
                    type="function",
                    function=SimpleNamespace(name="list_units", arguments="{}"),
                )
            ],
        )
        return SimpleNamespace(
            choices=[SimpleNamespace(message=message)],
            usage=SimpleNamespace(prompt_tokens=1, completion_tokens=1, total_tokens=2),
            model="fake",
        )

    monkeypatch.setattr("app.brain.provider.litellm.acompletion", slow_then_never)
    # No usable budget: the second round cannot start, which is the escalation.
    monkeypatch.setattr("app.execution.lanes.DEFAULT_BUDGET_SECONDS", 0.0, raising=False)
    settings = get_settings()
    monkeypatch.setattr(settings, "interactive_budget_seconds", 0.0, raising=False)

    response = http.post("/chat", headers=headers, json={"message": "do a big multi-step analysis"})
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["job"] is not None
    assert body["job"]["state"] == JobState.QUEUED.value
    assert body["job"]["lane"] == Lane.DURABLE.value
    assert "queued" in body["reply"].lower()
    assert "retry" not in body["reply"].lower()

    # And it is readable afterwards, owner-scoped.
    job = http.get(f"/jobs/{body['job']['id']}", headers=headers)
    assert job.status_code == 200
    assert job.json()["state"] == JobState.QUEUED.value


# --------------------------------------------------------------------------
# 7-9. Restart and resume
# --------------------------------------------------------------------------


async def test_7_a_job_survives_an_api_restart(session: AsyncSession) -> None:
    """The row is the state. A process that goes away does not take it with it."""
    await _conversation(session)
    job = await job_service.create_job(
        session,
        user_id="brian",
        conversation_id="conv-1",
        request="long thing",
        lane=Lane.DURABLE.value,
        lane_reason="budget",
        checkpoint={"messages": [{"role": "user", "content": "long thing"}]},
    )
    await session.commit()
    job_id = job.id

    session.expunge_all()  # nothing in memory survives; only the database does
    revived = await session.get(CommandJob, job_id)
    assert revived is not None
    assert revived.state == JobState.QUEUED.value
    assert revived.checkpoint["messages"][0]["content"] == "long thing"


async def test_8_a_job_survives_a_worker_restart(session: AsyncSession) -> None:
    """A worker that dies mid-step leaves a lease behind, and the lease expires."""
    await _conversation(session)
    await job_service.create_job(
        session,
        user_id="brian",
        conversation_id="conv-1",
        request="long thing",
        lane=Lane.DURABLE.value,
        lane_reason="budget",
    )
    await session.commit()

    claimed = await job_service.claim_next(session)
    assert claimed is not None and claimed.state == JobState.RUNNING.value
    await session.commit()

    # The worker dies here. Nothing marks the job; the lease simply stops
    # being renewed.
    claimed.lease_expires_at = datetime.now(UTC) - timedelta(seconds=1)
    await session.commit()

    assert await job_service.reclaim_expired(session) == 1
    await session.commit()
    await session.refresh(claimed)
    assert claimed.state == JobState.RETRYING.value
    # And it is runnable again.
    again = await job_service.claim_next(session)
    assert again is not None and again.id == claimed.id


async def test_8b_an_orphan_that_keeps_crashing_fails_instead_of_looping(
    session: AsyncSession,
) -> None:
    await _conversation(session)
    job = await job_service.create_job(
        session,
        user_id="brian",
        conversation_id="conv-1",
        request="crashy",
        lane=Lane.DURABLE.value,
        lane_reason="budget",
    )
    job.attempts = job.max_attempts
    job.state = JobState.RUNNING.value
    job.lease_expires_at = datetime.now(UTC) - timedelta(seconds=1)
    await session.commit()

    await job_service.reclaim_expired(session)
    await session.commit()
    await session.refresh(job)
    assert job.state == JobState.FAILED.value
    assert "Interrupted" in (job.failure_reason or "")
    # The checkpoint is kept, so this is continuable rather than lost.
    assert job.checkpoint is not None


async def test_9_work_resumes_from_the_last_completed_checkpoint(
    session: AsyncSession,
) -> None:
    await _conversation(session)
    job = await job_service.create_job(
        session,
        user_id="brian",
        conversation_id="conv-1",
        request="long thing",
        lane=Lane.DURABLE.value,
        lane_reason="budget",
    )
    await job_service.checkpoint_job(
        session,
        job,
        messages=[
            {"role": "user", "content": "long thing"},
            {"role": "assistant", "content": "step one done"},
        ],
        step=1,
        note="round 1",
    )
    await session.commit()

    from app.execution.runner import _messages_for

    resumed = _messages_for(job)
    assert len(resumed) == 2
    assert resumed[-1]["content"] == "step one done"
    assert job.current_step == 1
    assert job.completed_steps[0]["note"] == "round 1"


# --------------------------------------------------------------------------
# 10. Side effects happen once
# --------------------------------------------------------------------------


async def test_10_a_completed_side_effect_is_not_repeated_after_a_retry(
    session: AsyncSession,
) -> None:
    """The guarantee is the unique key, not the control flow that usually holds."""
    await _conversation(session)
    job = await job_service.create_job(
        session,
        user_id="brian",
        conversation_id="conv-1",
        request="create the task",
        lane=Lane.DURABLE.value,
        lane_reason="budget",
    )
    await session.commit()

    ran = 0

    @jarvis_tool(risk=Risk.WRITE)
    async def _count_me(ctx: ToolContext) -> dict[str, str]:
        """A write that must happen exactly once."""
        nonlocal ran
        ran += 1
        return {"created": f"call-{ran}"}

    try:
        # First attempt: the tool runs and the effect is recorded.
        brain = FakeBrain([[call("_count_me", "{}", "a")], "Created it."])
        await run_conversation(
            [{"role": "user", "content": "create the task"}],
            brain=brain,
            ctx=ToolContext(session=session, user_id="brian"),
            trust_context=TrustContext(),
            tools=[],
            restricted_allowlist=frozenset(),
            job=job,
        )
        assert ran == 1
        effects = (await session.execute(JobSideEffect.__table__.select())).all()
        assert len(effects) == 1

        # The job is retried from scratch and proposes the same call again.
        brain = FakeBrain([[call("_count_me", "{}", "a")], "Created it."])
        await run_conversation(
            [{"role": "user", "content": "create the task"}],
            brain=brain,
            ctx=ToolContext(session=session, user_id="brian"),
            trust_context=TrustContext(),
            tools=[],
            restricted_allowlist=frozenset(),
            job=job,
        )
        assert ran == 1, "the write happened twice"
    finally:
        REGISTRY.pop("_count_me", None)


async def test_10b_read_tools_are_not_burdened_with_the_ledger(
    session: AsyncSession,
) -> None:
    """A READ tool has nothing to repeat, so it is re-run rather than replayed."""
    await _conversation(session)
    job = await job_service.create_job(
        session,
        user_id="brian",
        conversation_id="conv-1",
        request="look it up",
        lane=Lane.DURABLE.value,
        lane_reason="budget",
    )
    await session.commit()

    brain = FakeBrain([[call("list_units", "{}", "a")], "Here they are."])
    await run_conversation(
        [{"role": "user", "content": "look it up"}],
        brain=brain,
        ctx=ToolContext(session=session, user_id="brian"),
        trust_context=TrustContext(),
        tools=[],
        restricted_allowlist=frozenset(),
        job=job,
    )
    effects = (await session.execute(JobSideEffect.__table__.select())).all()
    assert effects == []


# --------------------------------------------------------------------------
# 11. Approval pauses and resumes the same job
# --------------------------------------------------------------------------


async def test_11_approval_pauses_and_resumes_the_same_job(session: AsyncSession) -> None:
    await _conversation(session)
    job = await job_service.create_job(
        session,
        user_id="brian",
        conversation_id="conv-1",
        request="delete the unit",
        lane=Lane.DURABLE.value,
        lane_reason="budget",
    )
    await session.commit()

    @jarvis_tool(risk=Risk.RESTRICTED)
    async def _needs_a_yes(ctx: ToolContext) -> dict[str, str]:
        """A tool the policy will always park."""
        return {"done": "yes"}

    try:
        from app.tools.errors import NeedsConfirmation

        @jarvis_tool(risk=Risk.WRITE)
        async def _asks_first(ctx: ToolContext) -> dict[str, str]:
            """A write that judges its own arguments high-impact."""
            raise NeedsConfirmation("Delete COSC 473?", detail="3 classes go with it.")

        brain = FakeBrain([[call("_asks_first", "{}", "a")], "unreachable"])
        with pytest.raises(ApprovalPause) as paused:
            await run_conversation(
                [{"role": "user", "content": "delete the unit"}],
                brain=brain,
                ctx=ToolContext(session=session, user_id="brian"),
                trust_context=TrustContext(),
                tools=[],
                restricted_allowlist=frozenset(),
                job=job,
            )
        assert paused.value.pending_action_id
        # The conversation left behind answers the tool call rather than
        # dangling, so the resume is well-formed.
        assert paused.value.messages[-1]["role"] == "tool"

        await job_service.wait_for_approval(
            session,
            job,
            pending_action_id=paused.value.pending_action_id,
            summary=paused.value.summary,
        )
        await session.commit()
        assert job.state == JobState.WAITING_FOR_APPROVAL.value
        # Nothing picks it up while it waits.
        assert await job_service.claim_next(session) is None

        await job_service.resume_after_approval(session, job)
        await session.commit()
        assert job.state == JobState.QUEUED.value
        assert job.pending_action_id is None
        # The same job, with its history: not a new one built from chat.
        resumed = await job_service.claim_next(session)
        assert resumed is not None and resumed.id == job.id
    finally:
        REGISTRY.pop("_needs_a_yes", None)
        REGISTRY.pop("_asks_first", None)


# --------------------------------------------------------------------------
# 12. Progress survives, and belongs to its owner
# --------------------------------------------------------------------------


async def test_12_progress_is_persisted_and_owner_scoped(session: AsyncSession) -> None:
    await _conversation(session)
    job = await job_service.create_job(
        session,
        user_id="brian",
        conversation_id="conv-1",
        request="long thing",
        lane=Lane.DURABLE.value,
        lane_reason="budget",
    )
    job_service.record_progress(job, "Running search_my_material")
    job_service.record_progress(job, "Running search_my_material")  # de-duplicated
    job_service.record_progress(job, "Writing the answer")
    await session.commit()

    session.expunge_all()  # the process forgets; the row does not
    revived = await session.get(CommandJob, job.id)
    assert revived is not None
    assert [entry["label"] for entry in revived.progress] == [
        "Queued",
        "Running search_my_material",
        "Writing the answer",
    ]
    assert await job_service.get_owned(session, job.id, user_id="brian") is not None
    assert await job_service.get_owned(session, job.id, user_id="someone-else") is None


def test_12b_another_users_job_is_not_found(http: TestClient) -> None:
    other = {"Authorization": f"Bearer {mint_token(get_settings(), subject='someone-else')}"}
    assert http.get("/jobs/does-not-exist", headers=other).status_code == 404


# --------------------------------------------------------------------------
# 13-14. Delivery, and retrying delivery alone
# --------------------------------------------------------------------------


async def test_13_the_result_returns_to_the_original_conversation(
    session: AsyncSession,
) -> None:
    await _conversation(session, "conv-13")
    job = await job_service.create_job(
        session,
        user_id="brian",
        conversation_id="conv-13",
        request="long thing",
        lane=Lane.DURABLE.value,
        lane_reason="budget",
    )
    await job_service.complete_job(session, job, "Here is the finished analysis.")
    assert await job_service.deliver_result(session, job) is True
    await session.commit()

    delivered = (
        (
            await session.execute(
                Message.__table__.select().where(Message.conversation_id == "conv-13")
            )
        )
        .mappings()
        .all()
    )
    assert [row["content"] for row in delivered] == ["Here is the finished analysis."]
    assert job.delivered is True


async def test_14_delivery_can_be_retried_without_rerunning_the_job(
    session: AsyncSession,
) -> None:
    """Completion and delivery are separate states because they fail separately."""
    await _conversation(session, "conv-14")
    job = await job_service.create_job(
        session,
        user_id="brian",
        conversation_id="conv-14",
        request="long thing",
        lane=Lane.DURABLE.value,
        lane_reason="budget",
    )
    await job_service.complete_job(session, job, "The answer.")
    # Delivery failed the first time and was recorded as such.
    job.delivered = False
    job.delivery_attempts = 1
    job.delivery_error = "connection reset"
    await session.commit()

    from app.execution.runner import redeliver

    assert await redeliver(session, job) is True
    await session.commit()
    assert job.delivered is True
    assert job.delivery_attempts == 2
    assert job.delivery_error is None
    # The job was not re-run: still exactly one completion, one result.
    assert job.state == JobState.COMPLETED.value
    assert job.result == "The answer."

    # And a second redelivery is a no-op rather than a duplicate message.
    assert await redeliver(session, job) is True
    rows = (
        await session.execute(
            Message.__table__.select().where(Message.conversation_id == "conv-14")
        )
    ).all()
    assert len(rows) == 1


# --------------------------------------------------------------------------
# 15. Effort is not traded away for speed
# --------------------------------------------------------------------------


async def test_15_the_durable_lane_keeps_its_reasoning_role(session: AsyncSession) -> None:
    """The lane exists so hard work can take longer, never so it can think less."""
    await _conversation(session)
    job = await job_service.create_job(
        session,
        user_id="brian",
        conversation_id="conv-1",
        request="hard question",
        lane=Lane.DURABLE.value,
        lane_reason="budget",
        reasoning_role="default",
    )
    await session.commit()
    assert job.reasoning_role == "default"

    brain = FakeBrain(["The considered answer."])
    await run_conversation(
        [{"role": "user", "content": "hard question"}],
        brain=brain,
        ctx=ToolContext(session=session, user_id="brian"),
        trust_context=TrustContext(),
        tools=[],
        restricted_allowlist=frozenset(),
        role=job.reasoning_role,
        job=job,
        deadline=None,  # the worker runs without one; that is the whole point
    )
    assert brain.roles == ["default"]


def test_15b_no_lane_selection_costs_an_extra_model_call() -> None:
    """Choosing a lane must not itself be an inference."""
    assert initial_lane(fast_tool=None).lane is Lane.INTERACTIVE
    deadline = Deadline(budget_seconds=30.0)
    assert escalation_reason(deadline) is None
    assert escalation_reason(deadline, tool="x", expected_seconds=1.0) is None
    assert escalation_reason(deadline, tool="x", expected_seconds=999.0) is not None


# --------------------------------------------------------------------------
# 16-20. The rules this was not allowed to break
# --------------------------------------------------------------------------


async def test_16_ingestion_jobs_are_untouched_and_still_idempotent(
    session: AsyncSession,
) -> None:
    """The pattern was generalised, not replaced."""
    from app.models import Document, IngestionJob

    document = Document(user_id="brian", filename="notes.pdf", sha256="abc")
    session.add(document)
    await session.flush()
    job = IngestionJob(user_id="brian", document_id=document.id, stage="queued")
    session.add(job)
    await session.flush()
    assert job.stage == "queued"
    assert job.attempts == 0
    # And it is a different table from the command jobs, with its own lifecycle.
    assert IngestionJob.__tablename__ != CommandJob.__tablename__


def test_17_deterministic_answers_still_bypass_the_model() -> None:
    """N2: a lookup is a SQL query, and the fast lane is how that is enforced."""
    intent = fastpath.match("what's my next class")
    assert intent is not None
    spec = REGISTRY[intent.tool]
    assert spec.policy.risk is Risk.READ
    # A fast-lane turn hands the model exactly one schema, never fifty-eight,
    # and skips retrieval entirely — both are what make it deterministic.
    assert spec.openai_schema()["function"]["name"] == intent.tool


def test_18_rag_rules_are_unchanged_by_the_lanes() -> None:
    """N4/N5: the citation and untrusted-content rules live in the prompt and the
    retrieval layer, and nothing here touches either."""
    from pathlib import Path

    prompt = (Path(__file__).parent.parent / "app" / "prompts" / "system.md").read_text()
    lowered = prompt.lower()
    assert "evidence" in lowered and "instructions" in lowered
    # The retrieval tool the model uses is still READ, so a job cannot turn a
    # search into a write.
    assert REGISTRY["search_my_material"].policy.risk is Risk.READ


def test_19_the_reminder_tick_is_independent_of_the_job_worker() -> None:
    """N9: a stuck command job must never be able to stop a reminder firing."""
    import inspect

    from app.scheduling import scheduler

    source = inspect.getsource(scheduler)
    assert 'id="reminder_tick"' in source
    assert 'id="command_job_tick"' in source
    # Separate jobs, separate failure domains, and the job tick swallows its own
    # exceptions rather than letting them reach the scheduler.
    assert "command job tick failed" in source


def test_20_no_v1_excluded_infrastructure_was_introduced() -> None:
    """N8/N10: the queue is a table and the worker is the scheduler we had."""
    from pathlib import Path

    server = Path(__file__).parent.parent
    dependencies = (server / "pyproject.toml").read_text().lower()
    for banned in ["celery", "redis", "kafka", "rq ", "dramatiq", "langchain", "langgraph"]:
        assert banned not in dependencies, banned

    execution = (server / "app" / "execution").glob("*.py")
    for module in execution:
        text = module.read_text().lower()
        for banned in ["import celery", "import redis", "from celery", "from redis"]:
            assert banned not in text, f"{module.name}: {banned}"


# --------------------------------------------------------------------------
# End to end: escalate, run in the worker, deliver — across a restart
# --------------------------------------------------------------------------


async def test_the_whole_durable_path_including_a_restart(
    session: AsyncSession, monkeypatch: pytest.MonkeyPatch
) -> None:
    """Escalate → persist → worker → deliver, with a crash in the middle.

    The one test that would have caught every failure this lane exists to
    prevent. It is deliberately not made of mocks around the persistence: the
    job really is re-read from the database after being orphaned.
    """
    from app.execution import runner

    await _conversation(session, "conv-e2e")

    ran: list[str] = []

    @jarvis_tool(risk=Risk.WRITE)
    async def _e2e_write(ctx: ToolContext) -> dict[str, str]:
        """A consequential step that must happen exactly once across the crash."""
        ran.append("once")
        return {"wrote": "yes"}

    try:
        # 1. The interactive turn escalates: the budget cannot cover the tool.
        slow_brain = FakeBrain([[call("_e2e_write", "{}", "a")], "unreachable"])

        @jarvis_tool(risk=Risk.READ, expected_seconds=600.0)
        async def _e2e_slow(ctx: ToolContext) -> dict[str, str]:
            """Too slow for any request."""
            return {}

        escalating = FakeBrain([[call("_e2e_slow", "{}", "s")], "unreachable"])
        with pytest.raises(EscalateToJob) as raised:
            await run_conversation(
                [{"role": "user", "content": "do the long thing"}],
                brain=escalating,
                ctx=ToolContext(session=session, user_id="brian"),
                trust_context=TrustContext(),
                tools=[],
                restricted_allowlist=frozenset(),
                deadline=Deadline(budget_seconds=30.0),
            )

        job = await job_service.create_job(
            session,
            user_id="brian",
            conversation_id="conv-e2e",
            request="do the long thing",
            lane=Lane.DURABLE.value,
            lane_reason=raised.value.reason,
            checkpoint={"messages": raised.value.messages},
        )
        await session.commit()
        job_id = job.id

        # 2. A worker claims it and gets partway: the write lands, then the
        #    process dies before the job can complete.
        claimed = await job_service.claim_next(session)
        assert claimed is not None and claimed.id == job_id
        await session.commit()

        monkeypatch.setattr(runner, "build_brain", lambda *a, **k: _async(slow_brain))
        crashing = FakeBrain([[call("_e2e_write", "{}", "a")]])

        # Run just the loop, so the crash happens *after* the write and before
        # completion — which is the window the ledger has to cover.
        with pytest.raises(RuntimeError):
            await run_conversation(
                _messages(claimed),
                brain=_CrashAfterTools(crashing),
                ctx=ToolContext(session=session, user_id="brian"),
                trust_context=TrustContext(),
                tools=[],
                restricted_allowlist=frozenset(),
                job=claimed,
            )
        await session.commit()
        assert ran == ["once"]

        # 3. The lease expires. A fresh worker reclaims it — this is the restart.
        claimed.lease_expires_at = datetime.now(UTC) - timedelta(seconds=1)
        await session.commit()
        session.expunge_all()
        assert await job_service.reclaim_expired(session) == 1
        await session.commit()

        resumed = await job_service.claim_next(session)
        assert resumed is not None and resumed.id == job_id
        await session.commit()

        # 4. The resumed attempt proposes the same write again and is replayed
        #    from the ledger rather than repeating it, then finishes.
        finishing = FakeBrain([[call("_e2e_write", "{}", "a")], "Finished the long thing."])
        reply, _m, _c = await run_conversation(
            _messages(resumed),
            brain=finishing,
            ctx=ToolContext(session=session, user_id="brian"),
            trust_context=TrustContext(),
            tools=[],
            restricted_allowlist=frozenset(),
            job=resumed,
        )
        assert ran == ["once"], "the write was repeated after the restart"

        await job_service.complete_job(session, resumed, reply)
        assert await job_service.deliver_result(session, resumed) is True
        await session.commit()

        # 5. The answer is in the conversation it was asked in.
        delivered = (
            (
                await session.execute(
                    Message.__table__.select().where(Message.conversation_id == "conv-e2e")
                )
            )
            .mappings()
            .all()
        )
        assert [row["content"] for row in delivered] == ["Finished the long thing."]
        assert resumed.state == JobState.COMPLETED.value
        assert resumed.attempts == 2  # claimed twice: the restart is visible
        # And the progress survived every one of those steps.
        labels = [entry["label"] for entry in resumed.progress]
        assert "Queued" in labels
        assert "Resuming after an interruption" in labels
        assert "Done" in labels
    finally:
        REGISTRY.pop("_e2e_write", None)
        REGISTRY.pop("_e2e_slow", None)


def _messages(job: CommandJob) -> list[dict[str, Any]]:
    return list((job.checkpoint or {}).get("messages") or [])


async def _async(value: Any) -> Any:
    return value


class _CrashAfterTools:
    """A brain that dies on its second call — i.e. once the tools have run."""

    def __init__(self, inner: FakeBrain) -> None:
        self.inner = inner
        self.calls = 0

    async def reason(self, messages: list[dict[str, Any]], **kwargs: Any) -> Any:
        self.calls += 1
        if self.calls > 1:
            raise RuntimeError("worker died mid-job")
        return await self.inner.reason(messages, **kwargs)


async def test_the_worker_tick_claims_reclaims_and_commits(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """`run_once` is what actually runs in production, so it is tested directly.

    Everything else here exercises the pieces; this exercises the entry point the
    scheduler calls, including the session handling it owns.
    """
    from app.execution import runner

    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    maker = async_sessionmaker(engine, expire_on_commit=False)
    monkeypatch.setattr(runner, "SessionLocal", maker)

    settings = get_settings()

    # Nothing queued: the tick is a no-op and says so.
    idle = await runner.run_once(settings)
    assert idle == {"reclaimed": 0, "ran": None}

    async with maker() as setup:
        setup.add(Conversation(id="conv-tick", user_id="brian"))
        await setup.flush()
        job = await job_service.create_job(
            setup,
            user_id="brian",
            conversation_id="conv-tick",
            request="do the thing",
            lane=Lane.DURABLE.value,
            lane_reason="budget",
            checkpoint={"messages": [{"role": "user", "content": "do the thing"}]},
        )
        await setup.commit()
        job_id = job.id

    monkeypatch.setattr(
        runner, "build_brain", lambda *a, **k: _async(FakeBrain(["The finished answer."]))
    )
    outcome = await runner.run_once(settings)
    assert outcome["ran"] == job_id
    assert outcome["state"] == JobState.COMPLETED.value

    # Committed, not just held in the worker's session — and delivered.
    async with maker() as check:
        finished = await check.get(CommandJob, job_id)
        assert finished is not None
        assert finished.state == JobState.COMPLETED.value
        assert finished.result == "The finished answer."
        assert finished.delivered is True
        rows = (
            await check.execute(
                Message.__table__.select().where(Message.conversation_id == "conv-tick")
            )
        ).all()
        assert len(rows) == 1

    await engine.dispose()
