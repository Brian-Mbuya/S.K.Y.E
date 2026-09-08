"""The executor: the single chokepoint between the LLM and any tool.

Order is load-bearing: validate arguments, THEN ask the policy engine, THEN
dispatch (or park a pending action), and always write exactly one audit row for
any decision that was actually made. Malformed calls are rejected before the
policy engine or any side effect is reached.
"""

import time
import uuid
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from typing import Any, Literal

from pydantic import ValidationError
from sqlalchemy import select

from app.models import Device, PendingAction, ToolExecution
from app.permissions.policy import Decision, TrustContext, evaluate
from app.tools.errors import NeedsConfirmation
from app.tools.registry import REGISTRY, ToolContext, ToolSpec

_PENDING_TTL_MINUTES = 15

ToolStatus = Literal[
    "ok",
    "error",
    "denied",
    "confirmation_required",
    "rejected",
    "unknown_tool",
]


@dataclass(frozen=True)
class ToolResult:
    ok: bool
    status: ToolStatus
    content: Any
    decision: str | None
    pending_action_id: str | None = None


def _summarize(spec: ToolSpec, args: dict[str, Any]) -> str:
    arg_str = ", ".join(f"{k}={v!r}" for k, v in args.items())
    return f"Run {spec.name}({arg_str})"


async def _dispatch(spec: ToolSpec, args: dict[str, Any], ctx: ToolContext) -> Any:
    if spec.wants_context:
        return await spec.func(**args, ctx=ctx)
    return await spec.func(**args)


def _tool_reported_error(content: Any) -> bool:
    """Recognize the error payload convention used by registered tools.

    Tool functions return domain data, while the executor owns the canonical
    success/failure envelope. This keeps callers from mistaking a handled
    domain failure such as ``{"error": "Task not found."}`` for success.
    """
    return isinstance(content, dict) and bool(content.get("error"))


async def _run_tool(
    spec: ToolSpec, args: dict[str, Any], ctx: ToolContext
) -> tuple[ToolStatus, Any]:
    try:
        content = await _dispatch(spec, args, ctx)
    except NeedsConfirmation:
        raise  # the caller parks this as a pending action
    except Exception as exc:  # a failing tool is a result, not a crash
        return "error", f"Tool error: {exc}"
    if _tool_reported_error(content):
        return "error", content
    return "ok", content


async def _park(
    ctx: ToolContext, name: str, args: dict[str, Any], summary: str
) -> tuple[ToolStatus, Any, str]:
    """Hold an action until the user approves it."""
    pending = PendingAction(
        user_id=ctx.user_id,
        tool=name,
        args=args,
        summary=summary,
        expires_at=datetime.now(UTC) + timedelta(minutes=_PENDING_TTL_MINUTES),
    )
    ctx.session.add(pending)
    await ctx.session.flush()
    await _push_pending(ctx, pending)
    return "confirmation_required", summary, pending.id


def _audit_row(
    ctx: ToolContext,
    spec: ToolSpec,
    args: dict[str, Any],
    *,
    decision: str,
    trust_context: TrustContext,
    status: str,
    latency_ms: int,
    correlation_id: str,
) -> ToolExecution:
    return ToolExecution(
        user_id=ctx.user_id,
        tool=spec.name,
        args=args,
        tier=spec.policy.risk.value,
        decision=decision,
        trust_context="untrusted" if trust_context.untrusted else "trusted",
        status=status,
        latency_ms=latency_ms,
        correlation_id=correlation_id,
    )


async def _push_pending(ctx: ToolContext, pending: PendingAction) -> None:
    if ctx.fcm is None:
        return
    devices = (
        (
            await ctx.session.execute(
                select(Device).where(Device.user_id == ctx.user_id, Device.active.is_(True))
            )
        )
        .scalars()
        .all()
    )
    for device in devices:
        await ctx.fcm.send(
            device.fcm_token,
            title="Approve action?",
            body=pending.summary,
            data={"type": "pending_action", "action_id": pending.id},
        )


async def execute_tool(
    name: str,
    raw_args: dict[str, Any],
    *,
    trust_context: TrustContext,
    ctx: ToolContext,
    restricted_allowlist: frozenset[str] = frozenset(),
) -> ToolResult:
    correlation_id = uuid.uuid4().hex
    spec = REGISTRY.get(name)
    if spec is None:
        return ToolResult(False, "unknown_tool", f"Unknown tool: {name}", decision=None)

    # 1. Validate arguments. A malformed call never reaches the policy engine or
    #    any side effect, and writes no audit row.
    try:
        validated = spec.args_model(**raw_args)
    except ValidationError as exc:
        return ToolResult(False, "rejected", f"Invalid arguments: {exc.errors()}", decision=None)
    args = validated.model_dump()

    # 2. Policy decides. The model has no input here.
    decision = evaluate(spec.policy, args, trust_context, restricted_allowlist=restricted_allowlist)

    start = time.perf_counter()
    status: ToolStatus
    content: Any
    pending_id: str | None = None

    if decision is Decision.DENY:
        status, content = "denied", "Denied by policy."
    elif decision is Decision.CONFIRM:
        status, content, pending_id = await _park(ctx, name, args, _summarize(spec, args))
    else:  # ALLOW — the tool may still judge these arguments high-impact.
        try:
            status, content = await _run_tool(spec, args, ctx)
        except NeedsConfirmation as ask:
            summary = ask.summary if not ask.detail else f"{ask.summary} {ask.detail}"
            status, content, pending_id = await _park(ctx, name, args, summary)

    latency_ms = int((time.perf_counter() - start) * 1000)
    ctx.session.add(
        _audit_row(
            ctx,
            spec,
            args,
            decision=decision.value,
            trust_context=trust_context,
            status=status,
            latency_ms=latency_ms,
            correlation_id=correlation_id,
        )
    )
    await ctx.session.flush()
    return ToolResult(status == "ok", status, content, decision.value, pending_id)


async def execute_approved(
    name: str,
    stored_args: dict[str, Any],
    *,
    trust_context: TrustContext,
    ctx: ToolContext,
    restricted_allowlist: frozenset[str] = frozenset(),
) -> ToolResult:
    """Execute a previously-parked action after the user approves it.

    The policy is re-evaluated (the trust context may have changed since the
    action was created). If it now says DENY, the action is not run.
    """
    correlation_id = uuid.uuid4().hex
    spec = REGISTRY.get(name)
    if spec is None:
        return ToolResult(False, "unknown_tool", f"Unknown tool: {name}", decision=None)
    try:
        args = spec.args_model(**stored_args).model_dump()
    except ValidationError as exc:
        return ToolResult(False, "rejected", f"Invalid arguments: {exc.errors()}", decision=None)

    decision = evaluate(spec.policy, args, trust_context, restricted_allowlist=restricted_allowlist)

    start = time.perf_counter()
    status: ToolStatus
    if decision is Decision.DENY:
        status, content = "denied", "Denied by policy at approval time."
    else:  # the user approved; execute regardless of CONFIRM
        try:
            status, content = await _run_tool(spec, args, ctx)
        except NeedsConfirmation:
            # This *is* the confirmation. Asking again would be a loop.
            status, content = await _force_run(spec, args, ctx)

    latency_ms = int((time.perf_counter() - start) * 1000)
    ctx.session.add(
        _audit_row(
            ctx,
            spec,
            args,
            decision="ALLOW" if status == "ok" else decision.value,
            trust_context=trust_context,
            status=status,
            latency_ms=latency_ms,
            correlation_id=correlation_id,
        )
    )
    await ctx.session.flush()
    return ToolResult(status == "ok", status, content, decision.value)


async def _force_run(
    spec: ToolSpec, args: dict[str, Any], ctx: ToolContext
) -> tuple[ToolStatus, Any]:
    """Run a tool that has already been confirmed by the user.

    ``confirmed=True`` tells the tool the question has been asked and answered,
    so it performs the high-impact action instead of requesting confirmation
    again.
    """
    if "confirmed" in spec.args_model.model_fields:
        args = {**args, "confirmed": True}
    try:
        content = await _dispatch(spec, args, ctx)
    except NeedsConfirmation as exc:
        return "error", f"Tool error: {exc}"
    except Exception as exc:
        return "error", f"Tool error: {exc}"
    if _tool_reported_error(content):
        return "error", content
    return "ok", content
