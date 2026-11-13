# syntax=docker/dockerfile:1

# ---- build ----
# JDK 21: Lombok's annotation processor produces nothing on JDK 25, and pom.xml
# targets Java 17, so 21 is the highest LTS the toolchain tolerates. The build runs
# on the CI runner (or a dev machine), never on the VPS.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app

# Maven wrapper — pinned Maven version, no maven install needed. Dependency layer is
# cached separately from source so a code-only change doesn't re-download the world.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -ntp -q dependency:go-offline || true

COPY src ./src
# -Dmaven.test.skip=true: tests run in the CI `verify` step, not here.
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -ntp -Dmaven.test.skip=true clean package \
    && cp target/*.jar /app/app.jar

# ---- runtime ----
FROM eclipse-temurin:21-jre AS runtime
WORKDIR /app

# curl for the container HEALTHCHECK; ~1 MB, no recommends.
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

# Non-root.
RUN groupadd --system booksy && useradd --system --gid booksy --home /app booksy \
    && mkdir -p /app/uploads && chown booksy:booksy /app/uploads
# Uploaded photos (platform/storage). A named volume mounted here starts with this ownership.
VOLUME /app/uploads
USER booksy

COPY --from=build --chown=booksy:booksy /app/app.jar ./app.jar

EXPOSE 8080
ENV TZ=UTC
# Container-aware heap sizing + a small-box GC. Overridable at run time.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=60 -XX:+UseSerialGC -XX:MaxMetaspaceSize=192m -Xss512k -XX:+ExitOnOutOfMemoryError -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/tmp -Duser.timezone=UTC"

HEALTHCHECK --interval=30s --timeout=4s --start-period=90s --retries=3 \
  CMD curl -fsS http://localhost:8080/actuator/health | grep -q '"status":"UP"' || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
