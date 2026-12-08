# JARVIS 3.0: OpenJarvis API with Google Gemini on Render.
# The OpenJarvis source is fetched during image build; API keys are runtime
# secrets configured in Render, never baked into this image.
FROM python:3.12-slim-bookworm

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    UV_LINK_MODE=copy

RUN apt-get update && apt-get install -y --no-install-recommends \
      ca-certificates git build-essential \
    && rm -rf /var/lib/apt/lists/*

RUN pip install --no-cache-dir uv

# For repeatable production releases, replace "main" with a reviewed upstream
# OpenJarvis commit SHA after the first successful smoke test.
RUN git clone --depth 1 --branch main \
      https://github.com/open-jarvis/OpenJarvis.git /opt/openjarvis

WORKDIR /opt/openjarvis

# Install the API server and the Google Gemini inference provider.
RUN uv sync --frozen --no-dev --extra server --extra inference-google

ENV PATH="/opt/openjarvis/.venv/bin:${PATH}" \
    HOME="/home/openjarvis" \
    OPENJARVIS_HOME="/home/openjarvis/.openjarvis"

RUN useradd --create-home --home-dir /home/openjarvis --uid 10001 openjarvis \
    && chown -R openjarvis:openjarvis /opt/openjarvis /home/openjarvis

USER openjarvis
EXPOSE 10000

ENTRYPOINT ["jarvis"]
CMD ["serve", "--host", "0.0.0.0", "--port", "10000", "--engine", "cloud", "--model", "gemini-2.5-flash", "--agent", "orchestrator"]
