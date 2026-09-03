"""Mint the single-user Jarvis JWT for a device, and print it to stdout.

The phone stores the printed token (never the secret) and sends it as
``Authorization: Bearer <token>``. Requires JARVIS_JWT_SECRET (and optionally
JARVIS_USER_ID) in the environment or server/.env.

Usage (from server/):
    uv run python -m scripts.mint_token
    uv run python -m scripts.mint_token --subject brian
"""

import argparse

from app.auth.jwt import mint_token
from app.config import get_settings


def main() -> None:
    parser = argparse.ArgumentParser(description="Mint a Jarvis JWT.")
    parser.add_argument(
        "--subject",
        default=None,
        help="Override the user id (defaults to JARVIS_USER_ID).",
    )
    args = parser.parse_args()
    print(mint_token(get_settings(), subject=args.subject))


if __name__ == "__main__":
    main()
