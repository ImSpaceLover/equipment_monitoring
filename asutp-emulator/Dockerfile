# syntax=docker/dockerfile:1
# Build context: asutp-emulator/. Optional additional build context "certs" (deploy/certs) with
# extra CA certificates (*.crt) trusted by pip during the build, and optional HTTPS_PROXY build arg.
# Without --build-context certs=... the empty "certs" stage below is used.
FROM scratch AS certs

FROM python:3.12-slim

ARG HTTPS_PROXY=""
ARG HTTP_PROXY=""
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1

WORKDIR /app
COPY --from=certs . /tmp/certs/
COPY requirements.txt .
RUN set -e; \
    BUNDLE=/tmp/ca-bundle.pem; \
    cat "$(python -c 'from pip._vendor import certifi; print(certifi.where())')" > "$BUNDLE"; \
    for c in /tmp/certs/*.crt; do \
      if [ -f "$c" ]; then cat "$c" >> "$BUNDLE"; echo >> "$BUNDLE"; fi; \
    done; \
    PIP_CERT="$BUNDLE" REQUESTS_CA_BUNDLE="$BUNDLE" SSL_CERT_FILE="$BUNDLE" \
      HTTPS_PROXY="$HTTPS_PROXY" HTTP_PROXY="$HTTP_PROXY" \
      pip install --no-cache-dir --disable-pip-version-check -r requirements.txt; \
    rm -rf /tmp/certs "$BUNDLE"

COPY emulator/ emulator/
COPY scenarios/ scenarios/

ENV OPCUA_ENDPOINT=opc.tcp://0.0.0.0:4840/ API_PORT=8090
EXPOSE 4840 8090
HEALTHCHECK --interval=10s --timeout=5s --start-period=20s --retries=20 \
  CMD python -c "import urllib.request,sys; sys.exit(0 if urllib.request.urlopen('http://localhost:8090/health', timeout=3).status == 200 else 1)"
CMD ["python", "-m", "emulator"]
