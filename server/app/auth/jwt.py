"""Supabase JWT verification as a FastAPI dependency.

Default path is asymmetric verification (RS256/ES256) against the project's
JWKS endpoint: the backend holds only public keys and can never mint tokens.
A legacy HS256 shared-secret path stays available for projects still on the
old scheme — selected automatically from the token's ``alg`` header, and only
usable when ``SUPABASE_JWT_SECRET`` is configured.
"""

from functools import lru_cache
from typing import Any

import jwt
from fastapi import Depends, HTTPException, status
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from jwt import PyJWKClient
from jwt.exceptions import InvalidTokenError

from app.config import Settings, get_settings

_bearer = HTTPBearer(auto_error=False)

_ASYMMETRIC_ALGS = ["RS256", "ES256"]


@lru_cache
def _jwk_client(jwks_url: str) -> PyJWKClient:
    # PyJWKClient caches fetched signing keys internally.
    return PyJWKClient(jwks_url, cache_keys=True)


def _verify(token: str, settings: Settings) -> dict[str, Any]:
    # Parsing the header fails fast on malformed tokens, before any network I/O.
    header = jwt.get_unverified_header(token)
    alg = header.get("alg", "")

    if alg.startswith("HS"):
        if not settings.supabase_jwt_secret:
            raise InvalidTokenError("HS256 token but no SUPABASE_JWT_SECRET configured")
        return jwt.decode(
            token,
            settings.supabase_jwt_secret,
            algorithms=["HS256"],
            audience=settings.supabase_jwt_aud,
            issuer=settings.jwt_issuer,
        )

    signing_key = _jwk_client(settings.jwks_url).get_signing_key_from_jwt(token)
    return jwt.decode(
        token,
        signing_key.key,
        algorithms=_ASYMMETRIC_ALGS,
        audience=settings.supabase_jwt_aud,
        issuer=settings.jwt_issuer,
    )


async def get_current_user_id(
    credentials: HTTPAuthorizationCredentials | None = Depends(_bearer),
    settings: Settings = Depends(get_settings),
) -> str:
    """Return the authenticated user's id (``sub``) or raise 401."""
    if credentials is None:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Missing bearer token",
            headers={"WWW-Authenticate": "Bearer"},
        )

    try:
        payload = _verify(credentials.credentials, settings)
    except InvalidTokenError as exc:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Invalid or expired token",
            headers={"WWW-Authenticate": "Bearer"},
        ) from exc

    sub = payload.get("sub")
    if not sub or not isinstance(sub, str):
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Token missing subject",
            headers={"WWW-Authenticate": "Bearer"},
        )
    return sub
