# Multi-stage Render image for OpenJarvis + Google Gemini.
# The upstream build steps are retained (frontend, Python package, Rust extension).
# Secrets are injected by Render at runtime and are never baked into this image.

FROM alpine/git:2.47.2 AS source
ARG OPENJARVIS_REF=main
RUN git clone https://github.com/open-jarvis/OpenJarvis.git /opt/openjarvis \
    && cd /opt/openjarvis \
    && git checkout "${OPENJARVIS_REF}"

FROM node:22.23.0-slim AS frontend
WORKDIR /frontend
COPY --from=source /opt/openjarvis/frontend/package.json /opt/openjarvis/frontend/package-lock.json /opt/openjarvis/frontend/.npmrc ./
RUN npm install --global "$(node -p 'require("./package.json").packageManager')" \
    && npm ci --ignore-scripts
COPY --from=source /opt/openjarvis/frontend/ ./
RUN npm run build

FROM python:3.12.16-slim-bookworm AS builder
RUN apt-get update && \
    apt-get install -y --no-install-recommends build-essential ca-certificates curl && \
    rm -rf /var/lib/apt/lists/*

ENV PATH="/root/.cargo/bin:${PATH}"
RUN curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | \
        sh -s -- -y --profile minimal --default-toolchain none && \
    rustup toolchain install 1.89 --profile minimal && \
    rustup default 1.89

WORKDIR /app
COPY --from=source /opt/openjarvis/pyproject.toml /opt/openjarvis/uv.lock /opt/openjarvis/README.md ./
RUN pip install --no-cache-dir uv && \
    uv export --frozen --no-dev --extra server --extra inference-google --no-emit-project > requirements.txt && \
    uv pip install --system --no-deps -r requirements.txt && \
    uv pip install --system --no-deps "maturin>=1.12.6,<2"

COPY --from=source /opt/openjarvis/src/ src/
COPY --from=source /opt/openjarvis/rust/ rust/
COPY --from=source /opt/openjarvis/scripts/install scripts/install
COPY --from=source /opt/openjarvis/deploy/windows deploy/windows
COPY --from=source /opt/openjarvis/configs/openjarvis/examples configs/openjarvis/examples
COPY --from=frontend /src/openjarvis/server/static src/openjarvis/server/static/

RUN uv pip install --system --no-deps . && \
    maturin build --release \
        --manifest-path rust/crates/openjarvis-python/Cargo.toml \
        --interpreter python3 \
        --out /tmp/openjarvis-rust-wheel && \
    uv pip install --system --no-deps /tmp/openjarvis-rust-wheel/*.whl && \
    python3 -c "import openjarvis_rust; print('openjarvis_rust ok')" && \
    python3 -m pip uninstall -y maturin && \
    rm -rf /tmp/openjarvis-rust-wheel rust

FROM python:3.12.16-slim-bookworm
COPY --from=builder /usr/local /usr/local
COPY --from=builder /app /app
WORKDIR /app

RUN groupadd --system --gid 10001 openjarvis && \
    useradd --system --uid 10001 --gid openjarvis \
        --create-home --home-dir /home/openjarvis openjarvis
ENV HOME=/home/openjarvis \
    OPENJARVIS_HOME=/home/openjarvis/.openjarvis
USER openjarvis

EXPOSE 10000
ENTRYPOINT ["jarvis"]
CMD ["serve", "--host", "0.0.0.0", "--port", "10000", "--engine", "cloud", "--model", "gemini-2.5-flash", "--agent", "orchestrator"]
