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

from app.brain.model_config import ModelSpec, resolve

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


def _split_instructor_mode(
    params: dict[str, Any],
) -> tuple[dict[str, Any], instructor.Mode | None]:
    """Separate how Instructor should ask from what LiteLLM is called with.

    Instructor defaults to tool-calling, which the hosted models do well and a
    small local one does not: asked for a tool call, Qwen3 1.7B returned 1,835
    tokens of reasoning about whether it should call the tool, and no call. The
    same model answers a JSON-schema request first time.

    So the mode travels in the model row's ``params`` beside ``api_base``,
    because it is a fact about the *endpoint*, not about the code — the same
    rule that keeps model strings out of Python. It is popped rather than
    passed on: LiteLLM would reject it as an unknown argument.
    """
    remaining = dict(params)
    name = remaining.pop("instructor_mode", None)
    if name is None:
        return remaining, None
    # Accept either the enum's value ("json_mode") or its member name ("JSON"),
    # because the two differ and configuration written from the docs uses
    # whichever the author saw first.
    try:
        return remaining, instructor.Mode(name)
    except ValueError:
        pass
    try:
        return remaining, instructor.Mode[str(name).upper()]
    except KeyError:
        # A typo in configuration must not take structured output down with it;
        # Instructor's default still works for every hosted model.
        logger.warning("unknown instructor_mode %r; using the default", name)
        return remaining, None


class BrainProvider:
    """Async reasoning seam. ``reason`` resolves the model by role."""

    def __init__(self, *, models: Mapping[str, ModelSpec], api_key: str | None = None) -> None:
        self._models = dict(models)
        self._api_key = api_key

    def _resolve(self, role: str) -> ModelSpec:
        return resolve(self._models, role)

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
        params, instructor_mode = _split_instructor_mode(spec.params)

        # Structured output: Instructor returns a validated Pydantic instance.
        if response_model is not None:
            client: Any = (
                instructor.from_litellm(litellm.acompletion, mode=instructor_mode)
                if instructor_mode is not None
                else instructor.from_litellm(litellm.acompletion)
            )
            return await client.chat.completions.create(
                model=spec.model_string,
                messages=messages,
                response_model=response_model,
                api_key=self._api_key,
                **params,
            )

        return await self._plain(messages, tools=tools, role=role, spec=spec, params=params)

    async def reason_structured(
        self,
        messages: list[dict[str, Any]],
        *,
        response_model: type[T],
        role: str = "default",
    ) -> tuple[T, Usage, float]:
        """Structured output, with what it cost: the parsed model, the tokens,
        and the dollars (0.0 when the provider will not say — the caller that
        has a budget estimates from the tokens).
        """
        spec = self._resolve(role)
        params, instructor_mode = _split_instructor_mode(spec.params)
        client: Any = (
            instructor.from_litellm(litellm.acompletion, mode=instructor_mode)
            if instructor_mode is not None
            else instructor.from_litellm(litellm.acompletion)
        )
        start = perf_counter()
        parsed, completion = await client.chat.completions.create_with_completion(
            model=spec.model_string,
            messages=messages,
            response_model=response_model,
            api_key=self._api_key,
            **params,
        )
        usage_raw = getattr(completion, "usage", None)
        usage = Usage(
            prompt_tokens=getattr(usage_raw, "prompt_tokens", 0) or 0,
            completion_tokens=getattr(usage_raw, "completion_tokens", 0) or 0,
            total_tokens=getattr(usage_raw, "total_tokens", 0) or 0,
        )
        try:
            cost_usd = float(litellm.completion_cost(completion_response=completion))
        except Exception:  # cost is best-effort
            cost_usd = 0.0
        logger.info(
            "brain role=%s model=%s latency_ms=%.0f in=%d out=%d cost_usd=%.6f (structured)",
            role,
            spec.model_string,
            (perf_counter() - start) * 1000.0,
            usage.prompt_tokens,
            usage.completion_tokens,
            cost_usd,
        )
        return parsed, usage, cost_usd

    async def reason_schema(
        self,
        messages: list[dict[str, Any]],
        *,
        response_model: type[T],
        role: str = "default",
        max_tokens: int = 256,
    ) -> T:
        """Structured output held to the model's JSON schema by the server itself (2026-10-27).

        Through Instructor the local 4B wrote its reasoning into the first string field and never
        reached the rest; Ollama's own ``format`` (the schema) keeps every token inside the shape,
        and a short ``max_tokens`` keeps a reply from wandering. Other providers get the same
        schema as ``response_format``. The reply is still validated by [response_model].
        """
        spec = self._resolve(role)
        params, _mode = _split_instructor_mode(spec.params)
        schema = response_model.model_json_schema()
        # Every field required: with optional fields Ollama let the 4B write any of them first, and
        # it wrote its reasoning into the title (2026-10-27).
        schema["required"] = list(schema.get("properties", {}))
        shape: dict[str, Any] = (
            {"format": schema}
            if spec.model_string.startswith("ollama")
            else {
                "response_format": {
                    "type": "json_schema",
                    "json_schema": {"name": response_model.__name__, "schema": schema},
                }
            }
        )
        start = perf_counter()
        completion = await litellm.acompletion(
            model=spec.model_string,
            messages=messages,
            api_key=self._api_key,
            max_tokens=max_tokens,
            **shape,
            **params,
        )
        text = completion.choices[0].message.content or "{}"
        logger.info(
            "brain role=%s model=%s latency_ms=%.0f (schema)",
            role,
            spec.model_string,
            (perf_counter() - start) * 1000.0,
        )
        return response_model.model_validate_json(text)

    async def _plain(
        self,
        messages: list[dict[str, Any]],
        *,
        tools: list[dict[str, Any]] | None,
        role: str,
        spec: ModelSpec,
        params: dict[str, Any],
    ) -> BrainResponse:
        start = perf_counter()
        response = await litellm.acompletion(
            model=spec.model_string,
            messages=messages,
            tools=tools,
            api_key=self._api_key,
            **params,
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
