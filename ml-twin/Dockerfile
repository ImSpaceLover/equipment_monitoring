# ml-twin: FastAPI + Kafka consumer + training (python -m mltwin.train).
# Full python image (LightGBM needs libgomp, no apt-get needed).
# Build context: ml-twin/; optional additional context "certs" (deploy/certs, *.crt trusted during the build).
FROM python:3.12

ARG HTTPS_PROXY=""
ARG HTTP_PROXY=""
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PIP_NO_CACHE_DIR=1 PIP_DISABLE_PIP_VERSION_CHECK=1 \
    MPLBACKEND=Agg MPLCONFIGDIR=/tmp/matplotlib

WORKDIR /app
COPY --from=certs . /tmp/certs/
COPY requirements.txt requirements-dev.txt ./
RUN set -e; \
    cp "$(python -c 'import pip._vendor.certifi as c; print(c.where())')" /tmp/ca-bundle.pem; \
    for f in /tmp/certs/*.crt; do [ -f "$f" ] && cat "$f" >> /tmp/ca-bundle.pem || true; done; \
    PIP_CERT=/tmp/ca-bundle.pem HTTPS_PROXY="$HTTPS_PROXY" HTTP_PROXY="$HTTP_PROXY" \
        pip install -r requirements-dev.txt; \
    rm -rf /tmp/certs /tmp/ca-bundle.pem

COPY mltwin ./mltwin
COPY tests ./tests
RUN mkdir -p /models /app/data /app/docs

ENV MODELS_DIR=/models DOCS_DIR=/app/docs DATA_DIR=/app/data PORT=8085
EXPOSE 8085
CMD ["python", "-m", "mltwin"]
