FROM python:3.13-slim AS base

WORKDIR /app

# Install uv
COPY --from=ghcr.io/astral-sh/uv:latest /uv /usr/local/bin/uv

# Copy the workspace root and the Worker package
COPY pyproject.toml uv.lock ./
COPY workflows/python/ workflows/python/

# make test: lint the Worker and run its tests, with the workspace's dev
# dependencies. The tests download Temporal's test server and dev server.
FROM base AS test
RUN uv sync --frozen --all-packages
RUN uv run --frozen ruff check workflows/python \
    && uv run --frozen --package banking-demo-workflows pytest workflows/python/tests

FROM base

# Install the Worker's dependencies now, so the container starts without
# downloading them. UV_NO_DEV keeps `uv run` from adding the test tools.
ENV UV_FROZEN=1 \
    UV_NO_DEV=1 \
    PYTHONUNBUFFERED=1
RUN uv sync --package banking-demo-workflows

# BANKING_BACKEND_URL is set in docker-compose.yml
CMD ["uv", "run", "--package", "banking-demo-workflows", "worker"]
