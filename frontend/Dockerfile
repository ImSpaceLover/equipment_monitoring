# syntax=docker/dockerfile:1.7
# Default (empty) certs context; overridden by --build-context certs=... / compose additional_contexts
FROM scratch AS certs

FROM node:22-alpine AS build
ARG HTTPS_PROXY=""
WORKDIR /app
# Optional extra CA certificates (compose: additional_contexts: certs: ./certs)
COPY --from=certs . /tmp/certs/
RUN set -e; : > /tmp/extra-ca.crt; \
    for f in $(find /tmp/certs -name '*.crt' 2>/dev/null); do cat "$f" >> /tmp/extra-ca.crt; echo >> /tmp/extra-ca.crt; done; \
    if [ -n "$HTTPS_PROXY" ]; then npm config set proxy "$HTTPS_PROXY" && npm config set https-proxy "$HTTPS_PROXY"; fi
ENV NODE_EXTRA_CA_CERTS=/tmp/extra-ca.crt
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
RUN npm run build

FROM nginx:alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 80
HEALTHCHECK --interval=10s --timeout=5s --retries=10 CMD wget -q -O /dev/null http://127.0.0.1/ || exit 1
