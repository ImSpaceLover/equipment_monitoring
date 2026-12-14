# syntax=docker/dockerfile:1
# Multi-stage build of diagnostics-service. Build context: repository root.
FROM maven:3.9-eclipse-temurin-21 AS build
# Optional build-time proxy (see deploy/docker-compose.proxy.yml) and extra CA certificates (deploy/certs/*.crt)
ARG HTTPS_PROXY=""
COPY deploy/certs/ /tmp/certs/
RUN for c in /tmp/certs/*.crt; do [ -f "$c" ] && keytool -importcert -noprompt -cacerts -storepass changeit -alias "$(basename $c)" -file "$c" >/dev/null; done; true
WORKDIR /src
COPY pom.xml ./
COPY common/pom.xml common/
COPY collector-service/pom.xml collector-service/
COPY test-service/pom.xml test-service/
COPY processing-service/pom.xml processing-service/
COPY diagnostics-service/pom.xml diagnostics-service/
COPY report-service/pom.xml report-service/
COPY auth-service/pom.xml auth-service/
COPY api-gateway/pom.xml api-gateway/
COPY common/src common/src
COPY diagnostics-service/src diagnostics-service/src
RUN --mount=type=cache,target=/root/.m2 \
    if [ -n "$HTTPS_PROXY" ]; then \
      PH=$(echo "$HTTPS_PROXY" | sed -E 's#^[a-z]+://##; s#/.*##; s#:.*##'); \
      PP=$(echo "$HTTPS_PROXY" | sed -E 's#^[a-z]+://##; s#/.*##' | awk -F: '{print ($2==""?"3128":$2)}'); \
      export MAVEN_OPTS="-Dhttps.proxyHost=$PH -Dhttps.proxyPort=$PP"; \
    fi; \
    mvn -B -q -pl diagnostics-service -am package -DskipTests \
    && cp diagnostics-service/target/diagnostics-service-*.jar /app.jar

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app.jar /app/app.jar
EXPOSE 8084
ENV JAVA_OPTS="-XX:MaxRAMPercentage=60"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
