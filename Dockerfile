# Certificate Editor: one image with the API and the web app.
#   docker build -t certificate-editor .

FROM node:20.19-alpine AS web
WORKDIR /src/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build

FROM gradle:8.4-jdk17 AS api
WORKDIR /src/backend
COPY backend/settings.gradle backend/build.gradle ./
RUN gradle --no-daemon -q dependencies > /dev/null
COPY backend/src src
COPY --from=web /src/frontend/dist /src/frontend/dist
ARG APP_VERSION=1.0.0
RUN APP_VERSION=$APP_VERSION gradle --no-daemon -q bootJar -x test

FROM eclipse-temurin:17-jre
# Fonts for PDF rendering; curl for the health check.
RUN apt-get update && apt-get install -y --no-install-recommends fonts-dejavu-core curl && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 --home /app app && mkdir -p /app/data && chown -R app /app
WORKDIR /app
COPY --from=api /src/backend/build/libs/certificate-editor.jar app.jar
USER app
ENV PORT=8090 STORAGE_LOCAL_DIR=/app/data/files JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -Duser.timezone=UTC"
EXPOSE 8090
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s CMD curl -fs http://localhost:8090/actuator/health/readiness || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
