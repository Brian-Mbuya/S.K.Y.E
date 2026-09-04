"""Application configuration, read from environment variables.

Every setting is sourced from the environment (or a local ``.env`` during
development). Secrets never live in code — see CLAUDE.md non-negotiable #4.
"""

from functools import lru_cache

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

    # Comma-separated tool names unlocked from the RESTRICTED tier. Empty = none.
    jarvis_restricted_tools: str = ""

    # Memory / embeddings
    # After each turn, extract durable facts with one extra flash-lite call.
    jarvis_memory_extraction: bool = True
    # "hash" (deterministic stub, no deps) or "ollama" (real embeddinggemma).
    embedding_provider: str = "hash"
    ollama_base_url: str = "http://localhost:11434"
    embedding_model: str = "embeddinggemma"

    # Scheduling / notifications (M4a)
    scheduler_enabled: bool = True
    scheduler_interval_seconds: int = 30
    missed_fire_window_minutes: int = 30
    # FCM service-account credentials: JSON string, or a path to the JSON file.
    fcm_credentials_json: str | None = None
    fcm_credentials_file: str | None = None
    fcm_project_id: str | None = None

    # Signed Android releases synchronized onto the Dell host.
    android_update_dir: str = "/updates"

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


@lru_cache
def get_settings() -> Settings:
    # Fields without defaults are populated from the environment.
    return Settings()
