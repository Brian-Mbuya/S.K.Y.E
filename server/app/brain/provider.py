"""BrainProvider — a thin async seam over LiteLLM, with Instructor for structured
output. Models are resolved by role from the config table; no model string
appears in this file.
"""

from __future__ import annotations

import logging
from collections.abc import Mapping
from time import perf_counter
from typing import Any, TypeVar, overload

import instructor
import litellm
from pydantic import BaseModel, Field

from app.brain.model_config import ModelSpec

logger = logging.getLogger(__name__)

T = TypeVar("T", bound=BaseModel)


class ToolCall(BaseModel):
    id: str
    name: str
    arguments: str  # raw JSON string as emitted by the model


class Usage(BaseModel):
    prompt_tokens: int = 0
    completion_tokens: int = 0
    total_tokens: int = 0


class BrainResponse(BaseModel):
    text: str | None = None
    tool_calls: list[ToolCall] = Field(default_factory=list)
    usage: Usage = Field(default_factory=Usage)
    model: str


class BrainProvider:
    """Async reasoning seam. ``reason`` resolves the model by role."""

    def __init__(self, *, models: Mapping[str, ModelSpec], api_key: str | None = None) -> None:
        self._models = dict(models)
        self._api_key = api_key

    def _resolve(self, role: str) -> ModelSpec:
        return self._models.get(role) or self._models["default"]

    @overload
    async def reason(
        self,
        messages: list[dict[str, Any]],
        *,
        tools: list[dict[str, Any]] | None = None,
        role: str = "default",
    ) -> BrainResponse: ...

    @overload
    async def reason(
        self,
        messages: list[dict[str, Any]],
        *,
        response_model: type[T],
        tools: list[dict[str, Any]] | None = None,
        role: str = "default",
    ) -> T: ...

    async def reason(
        self,
        messages: list[dict[str, Any]],
        *,
        response_model: type[T] | None = None,
        tools: list[dict[str, Any]] | None = None,
        role: str = "default",
    ) -> Any:
        spec = self._resolve(role)

        # Structured output: Instructor returns a validated Pydantic instance.
        if response_model is not None:
            client: Any = instructor.from_litellm(litellm.acompletion)
            return await client.chat.completions.create(
                model=spec.model_string,
                messages=messages,
                response_model=response_model,
                api_key=self._api_key,
                **spec.params,
            )

        start = perf_counter()
        response = await litellm.acompletion(
            model=spec.model_string,
            messages=messages,
            tools=tools,
            api_key=self._api_key,
            **spec.params,
        )
        latency_ms = (perf_counter() - start) * 1000.0

        message = response.choices[0].message
        text: str | None = message.content

        tool_calls: list[ToolCall] = []
        for raw in getattr(message, "tool_calls", None) or []:
            tool_calls.append(
                ToolCall(id=raw.id, name=raw.function.name, arguments=raw.function.arguments)
            )

        usage_raw = getattr(response, "usage", None)
        usage = Usage(
            prompt_tokens=getattr(usage_raw, "prompt_tokens", 0) or 0,
            completion_tokens=getattr(usage_raw, "completion_tokens", 0) or 0,
            total_tokens=getattr(usage_raw, "total_tokens", 0) or 0,
        )

        try:
            cost_usd = float(litellm.completion_cost(completion_response=response))
        except Exception:  # cost is best-effort; never fail a turn over it
            cost_usd = 0.0

        logger.info(
            "brain role=%s model=%s latency_ms=%.0f in=%d out=%d cost_usd=%.6f",
            role,
            spec.model_string,
            latency_ms,
            usage.prompt_tokens,
            usage.completion_tokens,
            cost_usd,
        )

        return BrainResponse(
            text=text,
            tool_calls=tool_calls,
            usage=usage,
            model=getattr(response, "model", spec.model_string) or spec.model_string,
        )
