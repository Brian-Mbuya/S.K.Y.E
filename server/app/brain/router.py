"""Model routing: rules only. No business logic, no LLM calls, ~30 lines.

See JARVIS_PLAN_V2 §Brain. The local model path stays off until M8; it exists
here only as a seam.
"""

from dataclasses import dataclass

DEFAULT_MODEL = "gemini/gemini-2.5-flash-lite"
ESCALATION_MODEL = "gemini/gemini-2.5-pro"
LOCAL_MODEL = "ollama/qwen3:4b"


@dataclass
class RoutingContext:
    needs_escalation: bool = False
    cloud_unreachable: bool = False


def pick_model(context: RoutingContext, *, local_fallback_enabled: bool = False) -> str:
    """Pick a LiteLLM model string for this turn."""
    if context.cloud_unreachable and local_fallback_enabled:
        return LOCAL_MODEL
    if context.needs_escalation:
        return ESCALATION_MODEL
    return DEFAULT_MODEL
