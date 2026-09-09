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


@dataclass
class ToolSpec:
    policy: ToolPolicy
    description: str
    func: ToolFunc
    args_model: type[BaseModel]
    wants_context: bool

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
    *, risk: Risk, confirm: bool = False, trusted_only: bool = False
) -> Callable[[ToolFunc], ToolFunc]:
    def decorator(func: ToolFunc) -> ToolFunc:
        name = func.__name__
        args_model, wants_context = _build_args_model(func)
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
        )
        return func

    return decorator


def openai_tool_specs() -> list[dict[str, Any]]:
    """Tool definitions in OpenAI/LiteLLM function-calling format."""
    return [spec.openai_schema() for spec in REGISTRY.values()]
