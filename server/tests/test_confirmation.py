"""The SENSITIVE-action confirmation loop (M4c)."""

from datetime import UTC, datetime, timedelta

from fastapi.testclient import TestClient
from sqlalchemy.ext.asyncio import AsyncSession

from app.actions import approve_pending, reject_pending
from app.auth.jwt import mint_token
from app.config import get_settings
from app.models import Note, PendingAction
from app.permissions.policy import Risk, TrustContext
from app.tools.executor import execute_approved, execute_tool
from app.tools.registry import ToolContext, jarvis_tool


@jarvis_tool(risk=Risk.SENSITIVE)
async def sensitive_failure(ctx: ToolContext) -> dict[str, str]:
    """Throwaway failing SENSITIVE tool used by approval tests."""
    return {"error": "Deliberate failure."}


async def _make_pending(session: AsyncSession) -> tuple[str, str]:
    note = Note(user_id="brian", title="Trash", body="delete me", embedding=None)
    session.add(note)
    await session.flush()
    ctx = ToolContext(session=session, user_id="brian")
    result = await execute_tool(
        "delete_note", {"note_id": note.id}, trust_context=TrustContext(), ctx=ctx
    )
    assert result.pending_action_id is not None
    return note.id, result.pending_action_id


async def test_sensitive_tool_parks_and_does_not_execute(db_session: AsyncSession) -> None:
    note_id, action_id = await _make_pending(db_session)
    pending = await db_session.get(PendingAction, action_id)
    assert pending is not None
    assert pending.tool == "delete_note"
    assert pending.status == "pending"
    assert pending.expires_at is not None  # 15-minute TTL set at creation
    assert await db_session.get(Note, note_id) is not None  # NOT deleted yet


async def test_approve_executes_once(db_session: AsyncSession) -> None:
    note_id, action_id = await _make_pending(db_session)

    first = await approve_pending(db_session, action_id, user_id="brian", settings=get_settings())
    assert first.status == "approved"
    assert await db_session.get(Note, note_id) is None  # deleted

    second = await approve_pending(db_session, action_id, user_id="brian", settings=get_settings())
    assert second.status == "already_processed"  # idempotent — no second execution


async def test_approve_by_a_different_user_is_rejected(db_session: AsyncSession) -> None:
    note_id, action_id = await _make_pending(db_session)
    result = await approve_pending(
        db_session, action_id, user_id="mallory", settings=get_settings()
    )
    assert result.status == "not_found"
    assert await db_session.get(Note, note_id) is not None  # untouched


async def test_expired_action_cannot_be_approved(db_session: AsyncSession) -> None:
    note_id, action_id = await _make_pending(db_session)
    pending = await db_session.get(PendingAction, action_id)
    assert pending is not None
    pending.expires_at = datetime.now(UTC) - timedelta(minutes=1)
    await db_session.flush()

    result = await approve_pending(db_session, action_id, user_id="brian", settings=get_settings())
    assert result.status == "expired"
    assert await db_session.get(Note, note_id) is not None  # not executed


async def test_approval_carries_through_an_untrusted_turn(db_session: AsyncSession) -> None:
    """Approving a parked action executes it, even in a tainted conversation.

    The user was shown this exact action and said yes; that explicit approval
    is the mitigation for injection, so refusing afterwards would only mean the
    user could never act in a conversation containing an attachment.
    """
    note = Note(user_id="brian", title="X", body="Y", embedding=None)
    db_session.add(note)
    await db_session.flush()
    ctx = ToolContext(session=db_session, user_id="brian")

    result = await execute_approved(
        "delete_note",
        {"note_id": note.id},
        trust_context=TrustContext(untrusted=True),
        ctx=ctx,
    )
    assert result.status == "ok"
    assert await db_session.get(Note, note.id) is None


async def test_restricted_is_still_denied_at_approval(db_session: AsyncSession) -> None:
    """RESTRICTED is re-checked at approval and stays denied under taint —
    it is the tier with no safe failure mode."""
    from app.permissions.policy import Risk
    from app.tools.registry import REGISTRY

    spec = REGISTRY["delete_note"]
    original = spec.policy
    object.__setattr__(spec, "policy", type(original)(name=original.name, risk=Risk.RESTRICTED))
    note = Note(user_id="brian", title="X", body="Y", embedding=None)
    db_session.add(note)
    await db_session.flush()
    try:
        result = await execute_approved(
            "delete_note",
            {"note_id": note.id},
            trust_context=TrustContext(untrusted=True),
            ctx=ToolContext(session=db_session, user_id="brian"),
            restricted_allowlist=frozenset({"delete_note"}),
        )
        assert result.status == "denied"
        assert await db_session.get(Note, note.id) is not None
    finally:
        object.__setattr__(spec, "policy", original)


async def test_reject_does_not_execute(db_session: AsyncSession) -> None:
    note_id, action_id = await _make_pending(db_session)
    result = await reject_pending(db_session, action_id, user_id="brian")
    assert result.status == "rejected"
    assert await db_session.get(Note, note_id) is not None  # untouched
    pending = await db_session.get(PendingAction, action_id)
    assert pending is not None and pending.status == "rejected"


async def test_failed_approval_is_never_marked_approved(db_session: AsyncSession) -> None:
    ctx = ToolContext(session=db_session, user_id="brian")
    parked = await execute_tool("sensitive_failure", {}, trust_context=TrustContext(), ctx=ctx)
    assert parked.pending_action_id is not None

    result = await approve_pending(
        db_session, parked.pending_action_id, user_id="brian", settings=get_settings()
    )

    assert result.status == "failed"
    assert result.content == {"error": "Deliberate failure."}
    pending = await db_session.get(PendingAction, parked.pending_action_id)
    assert pending is not None and pending.status == "failed"


def test_approve_requires_auth(client: TestClient) -> None:
    assert client.post("/actions/whatever/approve").status_code == 401


def test_approve_unknown_action_is_404(client: TestClient) -> None:
    headers = {"Authorization": f"Bearer {mint_token(get_settings())}"}
    assert client.post("/actions/nope/approve", headers=headers).status_code == 404
