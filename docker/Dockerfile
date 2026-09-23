# Server image. Built by docker/docker-compose.yml (context = repo root).
#   docker build -f docker/Dockerfile -t jarvis-server .
# Both bases pinned by digest (2026-09-23): `uv:latest` moved upstream, and a
# moved base invalidates every cached layer after it — the Dell then re-downloads
# tesseract and every Python wheel through Docker's slow network path (hours;
# 23.5 MB of uv alone took 14 min). Bump these on purpose, on a fast link.
FROM python:3.12-slim@sha256:2f17fc044b579bab302c2e8054d3a686e2cb9a83de48e70534b94cd8ebbe06a9

# uv for fast, reproducible installs.
COPY --from=ghcr.io/astral-sh/uv@sha256:10787c682e4184e4f290de1171fd4703dc63de99221f10fe1c99002ce7fa9acc /uv /usr/local/bin/uv

# Tesseract is the free OCR tier for printed scans, so the paid multimodal
# role is only spent on what it cannot read.
RUN apt-get update \
    && apt-get install -y --no-install-recommends tesseract-ocr \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

# Use the interpreter already in the image; copy (not hardlink) across layers.
ENV UV_PYTHON_PREFERENCE=only-system \
    UV_LINK_MODE=copy

# Install dependencies first for better layer caching.
COPY server/pyproject.toml ./
COPY server/uv.lock* ./
RUN uv sync --no-dev

# Application code.
COPY server/ ./

EXPOSE 8000
# Apply pending migrations, then serve. PORT is overridable but defaults to 8000.
# --no-sync: the environment was built above with --no-dev and is complete.
# Plain `uv run` re-syncs at every start and, seeing no dev group installed,
# downloads ruff and mypy before the API answers — on a slow link, hours.
CMD ["sh", "-c", "uv run --no-sync alembic upgrade head && uv run --no-sync uvicorn app.main:app --host 0.0.0.0 --port ${PORT:-8000}"]
