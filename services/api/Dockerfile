# Production image of the Spring Boot API. Multi-stage; the runtime image runs as a non-root user (uid 10001, which
# owns /srv/unavora/data on the instance). Multi-architecture: linux/arm64 (Graviton EC2) and linux/amd64.
# Tests are NOT run here: CI runs `mvn verify` (unit + Testcontainers integration tests) before any image is built.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B -DskipTests package && cp target/unavora-api-*.jar /src/app.jar

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --no-create-home app \
 && mkdir -p /app/data && chown 10001:10001 /app/data
WORKDIR /app
COPY --from=build /src/app.jar app.jar
USER 10001
EXPOSE 8080 8081
# Heap: MaxRAMPercentage of the container memory limit (compose: mem_limit). Overridable via JAVA_TOOL_OPTIONS.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/app.jar"]
