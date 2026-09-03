# syntax=docker/dockerfile:1

# ---- build ----
# JDK 21: Lombok 1.18.38's annotation processor produces nothing on JDK 25, and
# pom.xml targets Java 17, so 21 is the highest LTS the toolchain tolerates.
# (The repo has no Maven wrapper, so use the maven image.)
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app

# Cache dependencies: resolve against the POM before copying sources.
COPY pom.xml ./
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -q dependency:go-offline || true

COPY src ./src
# -Dmaven.test.skip=true: don't compile or run tests in the image build (CI does that).
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -Dmaven.test.skip=true clean package \
    && cp target/*.jar /app/app.jar

# ---- runtime ----
FROM eclipse-temurin:21-jre AS runtime
WORKDIR /app

# Non-root.
RUN groupadd --system booksy && useradd --system --gid booksy --home /app booksy
USER booksy

COPY --from=build --chown=booksy:booksy /app/app.jar ./app.jar

EXPOSE 8080
ENV TZ=UTC
ENV JAVA_OPTS="-Duser.timezone=UTC"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
