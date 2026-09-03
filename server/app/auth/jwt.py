"""Self-issued single-user JWT: minting and FastAPI verification dependency.

There is exactly one user. Tokens are signed with ``JARVIS_JWT_SECRET`` (HS256,
via PyJWT) and carry the configured ``JARVIS_USER_ID`` as ``sub``. The dependency
shape (``get_current_user_id``) is unchanged from the earlier Supabase version,
so the auth mechanism stays swappable without touching call sites.
"""

from datetime import UTC, datetime, timedelta
from typing import Any

import jwt
from fastapi import Depends, HTTPException, status
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from jwt.exceptions import InvalidTokenError

from app.config import Settings, get_settings

_bearer = HTTPBearer(auto_error=False)

# HS256 only: symmetric and self-issued. Hardcoded to remove any algorithm-
# confusion surface.
_ALGORITHM = "HS256"


def mint_token(settings: Settings, *, subject: str | None = None) -> str:
    """Create a signed token for the single user (or an explicit ``subject``)."""
    now = datetime.now(UTC)
    payload: dict[str, Any] = {
        "sub": subject or settings.jarvis_user_id,
        "iss": settings.jarvis_jwt_issuer,
        "aud": settings.jarvis_jwt_audience,
        "iat": now,
        "nbf": now,
        "exp": now + timedelta(days=settings.jarvis_jwt_expiry_days),
    }
    return jwt.encode(payload, settings.jarvis_jwt_secret, algorithm=_ALGORITHM)


def _verify(token: str, settings: Settings) -> dict[str, Any]:
    return jwt.decode(
        token,
        settings.jarvis_jwt_secret,
        algorithms=[_ALGORITHM],
        audience=settings.jarvis_jwt_audience,
        issuer=settings.jarvis_jwt_issuer,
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
