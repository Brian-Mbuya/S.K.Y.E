"""BrainProvider — a thin async seam over ``litellm.acompletion``.

One concrete implementation, by design: provider swapping, fallback, retries,
and cost tracking are LiteLLM's job. Business code calls ``reason`` and never
touches LiteLLM directly.
"""

from __future__ import annotations

import logging
from time import perf_counter
from typing import Any

import litellm
from pydantic import BaseModel, Field

logger = logging.getLogger(__name__)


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
    """Async reasoning seam. ``reason`` is the only entry point."""

    def __init__(self, *, default_model: str, api_key: str | None = None) -> None:
        self._default_model = default_model
        self._api_key = api_key

    async def reason(
        self,
        messages: list[dict[str, Any]],
        tools: list[dict[str, Any]] | None = None,
        model_hint: str | None = None,
    ) -> BrainResponse:
        model = model_hint or self._default_model

        start = perf_counter()
        response = await litellm.acompletion(
            model=model,
            messages=messages,
            tools=tools,
            api_key=self._api_key,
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
            "brain model=%s latency_ms=%.0f prompt_tokens=%d completion_tokens=%d cost_usd=%.6f",
            model,
            latency_ms,
            usage.prompt_tokens,
            usage.completion_tokens,
            cost_usd,
        )

        return BrainResponse(
            text=text,
            tool_calls=tool_calls,
            usage=usage,
            model=getattr(response, "model", model) or model,
        )
