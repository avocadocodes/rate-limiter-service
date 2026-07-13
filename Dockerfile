# --------------------------------------------------------------------------
# Stage 1: build
# --------------------------------------------------------------------------
FROM maven:3.9-eclipse-temurin-17 AS build

WORKDIR /workspace

# Copy dependency manifests first for layer caching
COPY pom.xml .
RUN mvn -q dependency:go-offline -B

COPY src ./src
RUN mvn -q -DskipTests package -B

# --------------------------------------------------------------------------
# Stage 2: runtime
# --------------------------------------------------------------------------
FROM eclipse-temurin:17-jre AS runtime

# Non-root user
RUN addgroup --system appgroup && adduser --system --ingroup appgroup appuser

WORKDIR /app

COPY --from=build /workspace/target/rate-limiter-service-*.jar app.jar

RUN chown appuser:appgroup app.jar
USER appuser

EXPOSE ${PORT:-8080}

ENTRYPOINT ["java", "-jar", "app.jar"]
