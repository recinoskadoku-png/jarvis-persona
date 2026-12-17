FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1

RUN pip install --no-cache-dir uv gitpython

RUN git clone --depth 1 https://github.com/open-jarvis/OpenJarvis.git /opt/OpenJarvis
WORKDIR /opt/OpenJarvis

RUN uv pip install --system ".[server,inference-google]"

EXPOSE 8000

CMD ["sh", "-c", "jarvis serve --host 0.0.0.0 --port ${PORT:-8000} --engine cloud --model ${OPENJARVIS_MODEL:-gemini-2.5-flash} --agent orchestrator"]
