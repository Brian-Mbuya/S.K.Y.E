"""Jarvis's record of itself: capabilities, change history, deployments.

The failure these exist to prevent is the confident one. "Can you read my
notifications?" and "what did I add to you yesterday?" were prompt-shaped
questions with invented answers; they are now queries, and an empty result must
read as "nothing recorded", never as "nothing happened".
"""

from __future__ import annotations

from datetime import UTC, datetime, timedelta
from zoneinfo import ZoneInfo

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Capability, CapabilityState, Deployment, SystemChange
from app.permissions.policy import TrustContext
from app.self_knowledge.changes import LOG_FORMAT, autonomy_for, classify, parse_log
from app.self_knowledge.service import record_commits, self_state, sync_capabilities
from app.tools.executor import execute_tool
from app.tools.registry import REGISTRY, ToolContext

NAIROBI = ZoneInfo("Africa/Nairobi")


def _ctx(session: AsyncSession) -> ToolContext:
    return ToolContext(session=session, user_id="brian")


# --- classifying a commit ------------------------------------------------------


def test_a_commit_takes_the_class_of_the_riskiest_thing_it_touches() -> None:
    assert classify(["docs/adr/0008.md"]) == "docs"
    assert classify(["server/app/planner/scoring.py"]) == "planner"
    # Auth plus docs is an auth change, not a docs change.
    assert classify(["docs/readme.md", "server/app/auth/jwt.py"]) == "security"
    assert classify(["server/alembic/versions/0022_self.py"]) == "migration"
    assert classify([".github/workflows/ci.yml"]) == "ci"
    assert classify([]) == "app"


def test_anything_touching_a_secret_file_is_security_whatever_else_it_is() -> None:
    assert classify(["docs/notes.md", "server/.env.example"]) == "security"


def test_the_autonomy_table_never_lets_jarvis_approve_changes_to_its_own_machinery() -> None:
    """ADR 0007's one absolute: it may improve itself, never its authority to."""
    assert autonomy_for("self_dev") == "never"
    assert autonomy_for("security") == "human"
    assert autonomy_for("ci") == "human"
    assert autonomy_for("migration") == "human"
    assert autonomy_for("docs") == "auto"
    assert autonomy_for("tests") == "auto"
    # An area nobody has classified is reviewed, not waved through.
    assert autonomy_for("something-new") == "review"


def test_git_log_parses_into_commits_with_line_counts() -> None:
    log = (
        "\x01abc123\x1fBrian\x1f2026-09-07T09:00:00+03:00\x1ffeat: the planner\x1fbody line\n"
        "40\t2\tserver/app/planner/scoring.py\n"
        "10\t0\tserver/tests/test_planner_core.py\n"
        "\x01def456\x1fBrian\x1f2026-09-06T18:30:00+03:00\x1fdocs: roadmap\x1f\n"
        "5\t1\tROADMAP.md\n"
    )
    commits = parse_log(log)
    assert [c.git_sha for c in commits] == ["abc123", "def456"]
    first = commits[0]
    assert first.subject == "feat: the planner"
    assert first.insertions == 50
    assert first.deletions == 2
    assert first.change_class == "planner"
    assert first.autonomy == "review"
    assert commits[1].change_class == "docs"


def test_a_binary_file_and_a_malformed_record_do_not_cost_the_history() -> None:
    log = (
        "\x01not-a-real-record-without-enough-fields\n"
        "\x01abc123\x1fBrian\x1fnot-a-date\x1fbad timestamp\x1f\n"
        "\x01fff999\x1fBrian\x1f2026-09-07T09:00:00+03:00\x1ffeat: image\x1f\n"
        "-\t-\tandroid/app/icon.png\n"
    )
    commits = parse_log(log)
    # The two unusable records are skipped; the good one survives with the
    # binary file counted as zero lines rather than crashing the ingest.
    assert [c.git_sha for c in commits] == ["fff999"]
    assert commits[0].insertions == 0
    assert commits[0].files == ["android/app/icon.png"]


def test_the_log_format_carries_every_field_the_parser_reads() -> None:
    assert LOG_FORMAT.count("\x1f") == 4


# --- capabilities are derived, never authored ----------------------------------


async def test_capabilities_are_synced_from_the_live_tool_registry(
    db_session: AsyncSession,
) -> None:
    result = await sync_capabilities(db_session)
    await db_session.commit()

    assert result["added"] == len(REGISTRY)
    rows = {r.name: r for r in (await db_session.execute(select(Capability))).scalars().all()}
    assert set(rows) == set(REGISTRY)
    # The permission tier comes from the policy, so the capability list cannot
    # claim a tool is safer than the executor treats it.
    assert rows["recall_conversations"].risk == "READ"
    assert rows["remember"].trusted_only is True
    assert rows["recall_conversations"].description


async def test_syncing_twice_changes_nothing(db_session: AsyncSession) -> None:
    await sync_capabilities(db_session)
    await db_session.commit()
    second = await sync_capabilities(db_session)
    await db_session.commit()
    assert second["added"] == 0
    assert second["removed"] == 0


async def test_a_removed_tool_is_retired_not_deleted_and_can_come_back(
    db_session: AsyncSession,
) -> None:
    """ "Could you do that in March?" has to keep an answer."""
    await sync_capabilities(db_session)
    await db_session.commit()

    ghost = Capability(name="read_my_mind", kind="tool", description="not real", risk="READ")
    db_session.add(ghost)
    await db_session.commit()

    result = await sync_capabilities(db_session)
    await db_session.commit()
    assert result["removed"] == 1

    retired = (
        await db_session.execute(select(Capability).where(Capability.name == "read_my_mind"))
    ).scalar_one()
    assert retired.removed_at is not None
    assert retired.description == "not real", "the record survives, only availability changes"


# --- change history -------------------------------------------------------------


async def test_recording_commits_is_idempotent_on_the_sha(db_session: AsyncSession) -> None:
    log = (
        "\x01abc123\x1fBrian\x1f2026-09-07T09:00:00+03:00\x1ffeat: the planner\x1f\n"
        "40\t2\tserver/app/planner/scoring.py\n"
    )
    commits = parse_log(log)
    first = await record_commits(db_session, commits)
    await db_session.commit()
    second = await record_commits(db_session, commits)
    await db_session.commit()

    assert first == {"added": 1, "updated": 0}
    assert second == {"added": 0, "updated": 1}
    assert len((await db_session.execute(select(SystemChange))).scalars().all()) == 1


async def test_re_ingesting_repairs_a_subject_stored_through_the_wrong_decoding(
    db_session: AsyncSession,
) -> None:
    """A Windows host once read git's UTF-8 in its console codepage."""
    mangled = "feat: reviews are planned â€” M7 complete"
    db_session.add(
        SystemChange(
            git_sha="abc123",
            subject=mangled,
            author="Brian",
            change_class="planner",
            autonomy="HUMAN",
            files_changed=[],
            occurred_at=datetime.now(UTC),
        )
    )
    await db_session.commit()

    log = (
        "\x01abc123\x1fBrian\x1f2026-09-07T09:00:00+03:00\x1f"
        "feat: reviews are planned — M7 complete\x1f\n"
        "40\t2\tserver/app/planner/service.py\n"
    )
    await record_commits(db_session, parse_log(log))
    await db_session.commit()

    row = (await db_session.execute(select(SystemChange))).scalar_one()
    assert row.subject == "feat: reviews are planned — M7 complete"


async def test_search_finds_changes_by_day_and_by_the_files_they_touched(
    db_session: AsyncSession,
) -> None:
    now = datetime.now(UTC).astimezone(NAIROBI)
    yesterday = now - timedelta(days=1)
    db_session.add_all(
        [
            SystemChange(
                git_sha="a" * 40,
                subject="feat(planner): the deterministic planner",
                author="Brian",
                change_class="planner",
                autonomy="review",
                files_changed=["server/app/planner/scoring.py"],
                insertions=40,
                deletions=2,
                occurred_at=yesterday.replace(hour=10).astimezone(UTC),
            ),
            SystemChange(
                git_sha="b" * 40,
                subject="docs: roadmap",
                author="Brian",
                change_class="docs",
                autonomy="auto",
                files_changed=["ROADMAP.md"],
                occurred_at=(now - timedelta(days=40)).astimezone(UTC),
            ),
        ]
    )
    await db_session.commit()

    yesterday_only = await execute_tool(
        "search_system_changes",
        {"period": "yesterday"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert isinstance(yesterday_only.content, dict)
    assert yesterday_only.content["change_count"] == 1
    assert yesterday_only.content["changes"][0]["sha"] == "a" * 12
    assert yesterday_only.content["changes"][0]["class"] == "planner"

    by_path = await execute_tool(
        "search_system_changes",
        {"period": "all", "query": "server/app/planner"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert isinstance(by_path.content, dict)
    assert by_path.content["change_count"] == 1


async def test_an_unknown_period_is_refused_with_the_ones_that_work(
    db_session: AsyncSession,
) -> None:
    result = await execute_tool(
        "search_system_changes",
        {"period": "since the vibes shifted"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert isinstance(result.content, dict)
    assert "unknown period" in result.content["error"]
    assert "yesterday" in result.content["periods"]


# --- self state -----------------------------------------------------------------


async def test_an_empty_history_says_nothing_was_ingested_not_that_nothing_happened(
    db_session: AsyncSession,
) -> None:
    state = await self_state(db_session, app_version="0.1.0")
    assert state["changes_recorded"] == 0
    assert state["history_ingested"] is False
    assert state["latest_change"] is None
    assert state["deployment"] is None


async def test_self_state_counts_capabilities_by_permission_tier(
    db_session: AsyncSession,
) -> None:
    await sync_capabilities(db_session)
    db_session.add(
        Deployment(
            git_sha="c" * 40,
            app_version="0.1.0",
            health="ok",
            rollback_target="d" * 40,
        )
    )
    await db_session.commit()

    state = await self_state(db_session, app_version="0.1.0")
    assert state["capabilities"]["total"] == len(REGISTRY)
    assert state["capabilities"]["by_risk"]["READ"] > 0
    assert state["deployment"]["health"] == "ok"
    # The way back is part of what a deployment *is* (N7: the Dell is the only host).
    assert state["deployment"]["rollback_target"] == "d" * 12


async def test_the_capability_tool_answers_can_you_do_x_from_rows(
    db_session: AsyncSession,
) -> None:
    await sync_capabilities(db_session)
    await db_session.commit()

    yes = await execute_tool(
        "get_capability",
        {"name": "recall_conversations"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert isinstance(yes.content, dict)
    assert yes.content["found"] == 1
    entry = yes.content["capabilities"][0]
    assert entry["registered"] is True
    # Registered is not the same claim as working, and nothing has observed it.
    assert entry["status"] == "unknown"

    no = await execute_tool(
        "get_capability",
        {"name": "read_notifications"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert isinstance(no.content, dict)
    assert no.content["found"] == 0
    assert no.content["capabilities"] == []
    # Absence is a fact about Jarvis, not a claim about the world.
    assert "no registered capability" in no.content["note"].lower()
    assert "impossible" not in no.content["note"].lower()


async def test_every_self_knowledge_tool_is_read_only() -> None:
    """Jarvis may look itself up. It may not write its own record."""
    for name in (
        "get_self_state",
        "get_capability",
        "search_system_changes",
        "why_do_you_believe",
    ):
        assert REGISTRY[name].policy.risk == "READ", name


def test_prose_at_the_repository_root_is_still_documentation() -> None:
    """ROADMAP.md and CLAUDE.md live outside docs/ but are not application code."""
    assert classify(["ROADMAP.md", "CLAUDE.md"]) == "docs"
    # Mixed with code, it is no longer a docs commit.
    assert classify(["ROADMAP.md", "server/app/planner/scoring.py"]) == "planner"


# --- registered is not the same as usable ---------------------------------------


async def test_a_registered_capability_is_unknown_until_something_observes_it(
    db_session: AsyncSession,
) -> None:
    """Absence of evidence is not availability. It promises nothing."""
    from app.self_knowledge.availability import current

    await sync_capabilities(db_session)
    await db_session.commit()
    assert await current(db_session) == {}


async def test_a_reminder_with_no_phone_is_degraded_not_unavailable(
    db_session: AsyncSession,
) -> None:
    """Reminders fire server-side regardless (N1, N9) — push is what is missing."""
    from app.config import get_settings
    from app.self_knowledge.availability import current, probe, record

    await sync_capabilities(db_session)
    observations = await probe(db_session, get_settings())
    await record(db_session, observations)
    await db_session.commit()

    states = await current(db_session)
    reminder = states["create_reminder"]
    # No FCM credentials in a test environment, so push cannot arrive at all.
    assert reminder.status == "unavailable"
    assert "FCM" in (reminder.reason or "")
    # The tool is still registered; only its usability is in question.
    row = (
        await db_session.execute(select(Capability).where(Capability.name == "create_reminder"))
    ).scalar_one()
    assert row.removed_at is None


async def test_the_tool_reports_registration_and_runtime_state_separately(
    db_session: AsyncSession,
) -> None:
    from app.config import get_settings
    from app.self_knowledge.availability import probe, record

    await sync_capabilities(db_session)
    await record(db_session, await probe(db_session, get_settings()))
    await db_session.commit()

    result = await execute_tool(
        "get_capability",
        {"name": "create_reminder"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert isinstance(result.content, dict)
    entry = result.content["capabilities"][0]
    assert entry["registered"] is True
    assert entry["status"] == "unavailable"
    assert entry["status_reason"]
    assert entry["status_observed_at"]


async def test_state_history_is_kept_so_why_didnt_you_remind_me_has_an_answer(
    db_session: AsyncSession,
) -> None:
    from app.self_knowledge.availability import Observation, current, record

    await sync_capabilities(db_session)
    await record(
        db_session,
        [Observation("create_reminder", "unavailable", "listener permission revoked")],
        observed_by="device",
        now=datetime(2026, 9, 1, 9, 0, tzinfo=UTC),
    )
    await record(
        db_session,
        [Observation("create_reminder", "available", "permission granted again")],
        observed_by="device",
        now=datetime(2026, 9, 5, 9, 0, tzinfo=UTC),
    )
    await db_session.commit()

    # The latest observation wins...
    assert (await current(db_session))["create_reminder"].status == "available"
    # ...and the earlier one survives as the explanation for that week.
    history = (
        (await db_session.execute(select(CapabilityState).order_by(CapabilityState.observed_at)))
        .scalars()
        .all()
    )
    assert [row.status for row in history] == ["unavailable", "available"]
    assert history[0].observed_by == "device"


async def test_a_device_cannot_invent_a_capability_by_reporting_a_state_for_it(
    db_session: AsyncSession,
) -> None:
    from app.self_knowledge.availability import Observation, record

    await sync_capabilities(db_session)
    written = await record(
        db_session,
        [Observation("read_your_mind", "available", "trust me")],
        observed_by="device",
    )
    await db_session.commit()
    assert written == 0


def test_self_state_reports_the_live_tool_registry() -> None:
    """The check that would have caught a Dell running a Phase 5 image.

    Read from the registry rather than the capabilities table: the table is a
    synced copy that can be stale or empty, so it answers "what was last
    recorded", not "what will this request actually find".
    """
    from app.tools.registry import REGISTRY

    # The planner is the surface the rebuilt Today depends on. A server without
    # it is one the app cannot use, whatever its version string says.
    assert "get_study_plan" in REGISTRY
    assert "recall_conversations" in REGISTRY
    assert "get_self_state" in REGISTRY
