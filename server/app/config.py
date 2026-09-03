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

    # Supabase / auth
    supabase_url: str
    supabase_jwt_aud: str = "authenticated"
    # Legacy HS256 shared secret. Leave unset when using asymmetric (JWKS)
    # verification, which is the default and recommended path.
    supabase_jwt_secret: str | None = None

    # Database (async driver, e.g. postgresql+asyncpg://...)
    database_url: str

    @property
    def jwt_issuer(self) -> str:
        return f"{self.supabase_url.rstrip('/')}/auth/v1"

    @property
    def jwks_url(self) -> str:
        return f"{self.supabase_url.rstrip('/')}/auth/v1/.well-known/jwks.json"


@lru_cache
def get_settings() -> Settings:
    # Fields without defaults are populated from the environment.
    return Settings()
