# Production server image. Render builds this file from the repository root.
FROM python:3.12-slim

COPY --from=ghcr.io/astral-sh/uv:latest /uv /usr/local/bin/uv

WORKDIR /app

COPY server/pyproject.toml ./
COPY server/uv.lock* ./
RUN uv sync --no-dev

COPY server/ ./

EXPOSE 10000
CMD ["sh", "-c", "uv run alembic upgrade head && uv run uvicorn app.main:app --host 0.0.0.0 --port ${PORT:-10000}"]
