"""Application configuration, read from environment variables.

Every setting is sourced from the environment (or a local ``.env`` during
development). Secrets never live in code — see CLAUDE.md non-negotiable #4.
"""

from functools import lru_cache

from pydantic import field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore")

    # App
    app_version: str = "0.1.0"

    # Auth — self-issued single-user JWT (HS256 via PyJWT).
    jarvis_jwt_secret: str
    jarvis_user_id: str = "brian"
    jarvis_jwt_issuer: str = "jarvis"
    jarvis_jwt_audience: str = "jarvis"
    jarvis_jwt_expiry_days: int = 365

    # Database (async driver, e.g. postgresql+asyncpg://...)
    database_url: str

    # Brain (LLM). LiteLLM also reads GEMINI_API_KEY from the environment; kept
    # here so it is explicit and injectable in tests.
    gemini_api_key: str | None = None

    # What the message reader may spend (2026-09-23: $2.75 of Gemini credit, "use it
    # sparingly"). Calls are capped per day for any model; dollars only for a
    # hosted one. The per-token rates price a model LiteLLM cannot.
    llm_daily_calls: int = 60
    # The P4 (2026-10-09) costs nothing a call: its cap only stops a runaway loop.
    llm_daily_calls_local: int = 600
    llm_daily_usd: float = 0.25
    llm_total_usd: float = 2.40
    llm_usd_per_mtok_in: float = 0.25
    llm_usd_per_mtok_out: float = 1.50

    # Comma-separated tool names unlocked from the RESTRICTED tier. Empty = none.
    jarvis_restricted_tools: str = ""

    # Memory / embeddings
    # After each turn, extract durable facts with one extra flash-lite call.
    jarvis_memory_extraction: bool = True
    # "gemini" (hosted, the default now that retrieval is real), "ollama"
    # (self-hosted embeddinggemma), or "hash" (a development stub that must
    # never serve retrieval — /readyz reports it as not ready).
    embedding_provider: str = "gemini"
    ollama_base_url: str = "http://localhost:11434"
    # No default: a model string in code is exactly what the models table and
    # the literal guard exist to prevent. Set EMBEDDING_MODEL in the environment.
    embedding_model: str = ""

    # The P4 guardian's status file (scripts/p4/p4-guardian.ps1), mounted read-only: the
    # reflection backlog checks it before each day (Brief v2, milestone 1).
    p4_status_path: str = "/p4/status.json"
    reflect_interval_hours: int = 6

    # Scheduling / notifications (M4a)
    scheduler_enabled: bool = True
    scheduler_interval_seconds: int = 30
    missed_fire_window_minutes: int = 30
    # FCM service-account credentials: JSON string, or a path to the JSON file.
    fcm_credentials_json: str | None = None
    fcm_credentials_file: str | None = None
    fcm_project_id: str | None = None

    # Proactivity (Phase 7E). Off by default: an assistant that starts
    # interrupting because it was deployed is not a feature. The gates make it
    # quiet; this makes it silent.
    proactive_enabled: bool = False
    proactive_interval_seconds: int = 600
    # Of the nudges the gates approve, this fraction is withheld at random and
    # logged as what Jarvis would have said (7E.1). It is the control group: with
    # it, "did the block happen?" can be compared with and without a nudge in
    # front of it. 0 removes the control; 1 is the policy in shadow mode.
    proactive_holdout_rate: float = 0.15

    # Mobility shadow (P3 Stage 1). Every period, resolve the departure
    # predictions whose horizon has passed and ask "will he leave in the next
    # fifteen minutes?" once more. Shadow-only: writes rows, notifies nobody,
    # and does nothing at all until the phone reports a place.
    mobility_interval_seconds: int = 900

    # The morning brief (ambient pivot, phase 5): the one model job nobody
    # waits on. The tick asks every period whether today's has been written
    # yet and it is past five; a cron at 05:00 would miss every morning the
    # Dell was off.
    brief_interval_seconds: int = 900

    # Full Context Mode (ADR 0012, accepted 2026-09-20). One user, one owner,
    # his own devices: every source is permitted unless he turned it off, and
    # the boundary stops refusing "raw" keys — a coordinate, a network name, a
    # notification body — because there is nobody to protect him from except
    # himself, and the strict rule made his own assistant useless to him. Off,
    # the 7D boundary applies exactly as before: deny by default, derived
    # values only. The tests run with it off so the strict path stays proven.
    full_context_mode: bool = True

    # Context retention (7D). Events carry the expiry their consent fixed at
    # write time; this is how often the expired ones are actually deleted. Also
    # runs once at startup, so a host that is rarely up for six hours straight
    # still keeps the promise.
    retention_interval_seconds: int = 6 * 3600

    # Execution lanes (ADR 0009). `interactive_budget_seconds` is the request
    # orchestrator's deadline — how long an HTTP turn may take before the client
    # gives up. Set below the phone's 120s read timeout so work escalates to a
    # durable job *before* the phone stops listening, but close enough to it
    # that answers the user would have waited for are not turned into
    # acknowledgements. Nothing to do with the academic planner's clock (N6).
    interactive_budget_seconds: float = 100.0
    # The worker that drains `command_jobs`. A separate scheduler job from the
    # reminder tick for the same reason the proactive tick is: a stuck job must
    # never be able to stop a reminder firing (N9).
    job_worker_enabled: bool = True
    job_worker_interval_seconds: int = 5

    # Owner-only diagnostics: the execution self-test, and the tool that proves
    # the durable lane end to end from the phone. Off by default because it is
    # a development aid, not a capability — with this false the tool is not in
    # the list the model sees and refuses if it is called anyway.
    diagnostics_enabled: bool = False
    # How long each self-test stage sleeps. Short enough that the whole run
    # finishes while someone is watching, long enough that the app can be
    # closed and reopened in the middle of it.
    diagnostics_stage_seconds: float = 8.0

    # Signed Android releases synchronized onto the Dell host.
    android_update_dir: str = "/updates"

    # Object storage for uploaded originals (S3-compatible; MinIO in Compose).
    storage_endpoint: str = "http://storage:9000"
    storage_bucket: str = "jarvis-documents"
    storage_access_key: str = "jarvis"
    storage_secret_key: str = "jarvis-storage-dev"
    storage_region: str = "us-east-1"
    # Cap on a single upload. Generous for a scanned past paper.
    storage_max_upload_bytes: int = 40 * 1024 * 1024

    # Document ingestion / OCR (M6a)
    # A page with at least this many characters of embedded text is trusted as
    # a "native" digital page — no OCR call is made for it.
    ingest_min_native_chars: int = 20
    # Cost guard: the most pages a single ingest run may escalate to the paid
    # Gemini multimodal OCR role. Pages past the ceiling are recorded as
    # "skipped" so the run stays bounded and re-runnable.
    ingest_gemini_page_ceiling: int = 40
    # DPI at which text-less pages are rasterised before OCR. Higher = sharper
    # but larger images; 200 is a good handwriting/scan tradeoff.
    ingest_ocr_dpi: int = 200
    # Tesseract handles printed scans for free; the paid multimodal role is
    # reserved for what it cannot read (handwriting, diagrams).
    ingest_tesseract_enabled: bool = True
    # Below this many characters, Tesseract's attempt is treated as a failure
    # and the page escalates to the multimodal role.
    ingest_tesseract_min_chars: int = 40
    # A page read with less confidence than this is flagged for human review.
    ingest_review_confidence: float = 0.75

    @field_validator("jarvis_jwt_secret")
    @classmethod
    def secret_is_set(cls, value: str) -> str:
        # Refused here, at boot, rather than by PyJWT on the first request.
        # Compose hands an unset JARVIS_JWT_SECRET to the container as "", and
        # a server that starts, reports /healthz ok, and then cannot sign or
        # verify a single token is worse than one that never came up.
        if not value.strip():
            raise ValueError("JARVIS_JWT_SECRET is not set")
        return value


@lru_cache
def get_settings() -> Settings:
    # Fields without defaults are populated from the environment.
    return Settings()
