"""The executor: the single chokepoint between the LLM and any tool.

Order is load-bearing: validate arguments, THEN ask the policy engine, THEN
dispatch (or park a pending action), and always write exactly one audit row for
any decision that was actually made. Malformed calls are rejected before the
policy engine or any side effect is reached.
"""

import time
import uuid
from dataclasses import dataclass
from typing import Any

from pydantic import ValidationError

from app.models import PendingAction, ToolExecution
from app.permissions.policy import Decision, TrustContext, evaluate
from app.tools.registry import REGISTRY, ToolContext, ToolSpec


@dataclass
class ToolResult:
    ok: bool
    status: str  # ok | error | denied | confirmation_required | rejected | unknown_tool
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
    status: str
    content: Any
    pending_id: str | None = None

    if decision is Decision.DENY:
        status, content = "denied", "Denied by policy."
    elif decision is Decision.CONFIRM:
        pending = PendingAction(
            user_id=ctx.user_id, tool=name, args=args, summary=_summarize(spec, args)
        )
        ctx.session.add(pending)
        await ctx.session.flush()
        pending_id = pending.id
        status, content = "confirmation_required", "This action needs your confirmation."
    else:  # ALLOW
        try:
            content = await _dispatch(spec, args, ctx)
            status = "ok"
        except Exception as exc:  # a failing tool is a result, not a crash
            status, content = "error", f"Tool error: {exc}"

    latency_ms = int((time.perf_counter() - start) * 1000)

    # 3. Exactly one audit row per decision.
    ctx.session.add(
        ToolExecution(
            user_id=ctx.user_id,
            tool=name,
            args=args,
            tier=spec.policy.risk.value,
            decision=decision.value,
            trust_context="untrusted" if trust_context.untrusted else "trusted",
            status=status,
            latency_ms=latency_ms,
            correlation_id=correlation_id,
        )
    )
    await ctx.session.flush()

    return ToolResult(status == "ok", status, content, decision.value, pending_id)
