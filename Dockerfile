# ── Stage 1: Build ───────────────────────────────────────────────────────────
FROM maven:3.9.7-eclipse-temurin-17 AS builder

WORKDIR /app
COPY pom.xml .
# Pre-fetch dependencies for layer caching
RUN mvn dependency:go-offline -q
COPY src ./src
# Build without running tests (tests need a running app context)
RUN mvn package -DskipTests -q

# ── Stage 2: Install Playwright browsers ─────────────────────────────────────
FROM mcr.microsoft.com/playwright/java:v1.44.0-jammy AS playwright-base

# ── Stage 3: Runtime ──────────────────────────────────────────────────────────
FROM eclipse-temurin:17-jre-jammy

# Copy Playwright browser binaries from the playwright base image
COPY --from=playwright-base /ms-playwright /ms-playwright
ENV PLAYWRIGHT_BROWSERS_PATH=/ms-playwright

# Install Playwright native dependencies
RUN apt-get update && apt-get install -y --no-install-recommends \
    libnss3 libatk1.0-0 libatk-bridge2.0-0 libcups2 libdrm2 \
    libxkbcommon0 libxcomposite1 libxdamage1 libxfixes3 libxrandr2 \
    libgbm1 libasound2 libpango-1.0-0 libcairo2 \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY --from=builder /app/target/smart-ride-watcher-1.0.0.jar app.jar

# Non-root user for security
RUN useradd -r -u 1001 -g root rideuser
USER rideuser

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
    CMD curl -f http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["java", \
  "-Djava.security.egd=file:/dev/./urandom", \
  "-Dspring.profiles.active=docker", \
  "-jar", "app.jar"]
