"""Model routing: rules only. No business logic, no LLM calls, ~30 lines.

See JARVIS_PLAN_V2 §Brain. Model names track Google's current line-up — the
plan's gemini-2.5-* were retired for new projects, so the default is 3.5. The
default is overridable via JARVIS_DEFAULT_MODEL so a future deprecation is a
config change, not a code change. The local model path stays off until M8.
"""

from dataclasses import dataclass

DEFAULT_MODEL = "gemini/gemini-3.5-flash-lite"
# A stable step up for "think hard". A dedicated pro tier is revisited at phase 7,
# when escalation is actually built, against the then-current pro models.
ESCALATION_MODEL = "gemini/gemini-3.5-flash"
LOCAL_MODEL = "ollama/qwen3:4b"


@dataclass
class RoutingContext:
    needs_escalation: bool = False
    cloud_unreachable: bool = False


def pick_model(
    context: RoutingContext,
    *,
    default_model: str = DEFAULT_MODEL,
    local_fallback_enabled: bool = False,
) -> str:
    """Pick a LiteLLM model string for this turn."""
    if context.cloud_unreachable and local_fallback_enabled:
        return LOCAL_MODEL
    if context.needs_escalation:
        return ESCALATION_MODEL
    return default_model
