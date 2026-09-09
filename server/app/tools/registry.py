"""The tool registry. ``@jarvis_tool`` derives a JSON schema and an argument
validator from a function's type hints (via Pydantic) and records its policy
metadata (risk tier, confirm flag). The LLM only ever sees name + description +
schema — never the risk metadata, because it does not get a vote.
"""

import inspect
from collections.abc import Awaitable, Callable
from dataclasses import dataclass, field
from typing import Any, get_type_hints

from pydantic import BaseModel, create_model
from sqlalchemy.ext.asyncio import AsyncSession

from app.memory.embeddings import Embedder, HashEmbedder
from app.notifications.fcm import FCMSender
from app.permissions.policy import Risk, ToolPolicy

ToolFunc = Callable[..., Awaitable[Any]]


@dataclass
class ToolContext:
    """Infrastructure passed to a tool by the executor — never exposed to the LLM."""

    session: AsyncSession
    user_id: str
    embedder: Embedder = field(default_factory=HashEmbedder)
    # Optional: when set, a pending SENSITIVE action pushes a confirmation.
    fcm: FCMSender | None = None
    # The user turn this tool call is serving, when there is one. Used to record
    # where a remembered fact came from — provenance has to be captured at the
    # moment of writing, because it is the only moment the evidence is known.
    message_id: str | None = None


@dataclass(frozen=True)
class ExecutionProfile:
    """What running this tool costs, for the orchestrator's benefit only.

    The LLM never sees any of it — same rule as the risk tier. This exists so a
    lane can be chosen from the tools actually selected rather than from a guess
    about the words, and so a retry can tell "safe to run again" from "already
    happened" (ADR 0009).

    The defaults are deliberately unremarkable: most tools are one indexed query
    and finish in well under a second. A tool only declares otherwise when it
    genuinely is otherwise, so an unannotated tool cannot accidentally push work
    into the durable lane.
    """

    # Roughly how long this takes when it behaves. Used against the remaining
    # interactive budget, so it only has to be right to the nearest few seconds.
    expected_seconds: float = 1.0
    # Above this, running it inside a request is a mistake regardless of budget.
    max_sync_seconds: float = 30.0
    # False for anything that must not be moved off the request (nothing yet;
    # here so declining is expressible rather than assumed).
    background_eligible: bool = True
    # Safe to run a second time after a crash or a retry. READ tools have no
    # side effects to repeat, so they get this for free; anything that writes
    # has to say so explicitly, because guessing wrong duplicates the write.
    retry_safe: bool = False

    @property
    def checkpointable(self) -> bool:
        """Whether a job may checkpoint immediately after this call.

        A call whose effect is recorded — retry-safe, or written to the
        side-effect ledger — can be checkpointed past. The distinction matters
        on resume: checkpointing past an unrecorded write is how a resume
        silently skips it.
        """
        return self.background_eligible


@dataclass
class ToolSpec:
    policy: ToolPolicy
    description: str
    func: ToolFunc
    args_model: type[BaseModel]
    wants_context: bool
    execution: ExecutionProfile = field(default_factory=ExecutionProfile)

    @property
    def name(self) -> str:
        return self.policy.name

    def openai_schema(self) -> dict[str, Any]:
        return {
            "type": "function",
            "function": {
                "name": self.name,
                "description": self.description,
                "parameters": self.args_model.model_json_schema(),
            },
        }


REGISTRY: dict[str, ToolSpec] = {}


def _build_args_model(func: ToolFunc) -> tuple[type[BaseModel], bool]:
    hints = get_type_hints(func)
    sig = inspect.signature(func)
    fields: dict[str, Any] = {}
    wants_context = False
    for pname, param in sig.parameters.items():
        if pname in ("self", "cls"):
            continue
        annotation = hints.get(pname, Any)
        if annotation is ToolContext:
            wants_context = True
            continue
        default = param.default if param.default is not inspect.Parameter.empty else ...
        fields[pname] = (annotation, default)
    model: type[BaseModel] = create_model(f"{func.__name__}_Args", **fields)
    return model, wants_context


def jarvis_tool(
    *,
    risk: Risk,
    confirm: bool = False,
    trusted_only: bool = False,
    expected_seconds: float | None = None,
    max_sync_seconds: float | None = None,
    background_eligible: bool = True,
    retry_safe: bool | None = None,
) -> Callable[[ToolFunc], ToolFunc]:
    """Register a tool, with its policy and what it costs to run.

    ``retry_safe`` defaults from the risk tier rather than from optimism: a READ
    tool has nothing to repeat, and anything that writes is assumed unsafe to
    re-run until its author says otherwise. Getting that default backwards would
    duplicate a write on every resume, which is the failure this metadata exists
    to prevent.
    """

    def decorator(func: ToolFunc) -> ToolFunc:
        name = func.__name__
        args_model, wants_context = _build_args_model(func)
        defaults = ExecutionProfile()
        REGISTRY[name] = ToolSpec(
            policy=ToolPolicy(
                name=name,
                risk=risk,
                confirm_required=confirm,
                trusted_only=trusted_only,
            ),
            description=(inspect.getdoc(func) or "").strip(),
            func=func,
            args_model=args_model,
            wants_context=wants_context,
            execution=ExecutionProfile(
                expected_seconds=(
                    defaults.expected_seconds if expected_seconds is None else expected_seconds
                ),
                max_sync_seconds=(
                    defaults.max_sync_seconds if max_sync_seconds is None else max_sync_seconds
                ),
                background_eligible=background_eligible,
                retry_safe=(risk is Risk.READ) if retry_safe is None else retry_safe,
            ),
        )
        return func

    return decorator


def openai_tool_specs() -> list[dict[str, Any]]:
    """Tool definitions in OpenAI/LiteLLM function-calling format."""
    return [spec.openai_schema() for spec in REGISTRY.values()]
