# syntax=docker/dockerfile:1

# ---- Build: backend + frontend into one jar ----
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app

# Maven dependencies first, so source changes don't re-download them
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline -Dskip.frontend=true

# Frontend dependencies (frontend-maven-plugin installs Node into frontend/node)
COPY frontend/package.json frontend/package-lock.json frontend/
COPY src/ src/
COPY frontend/ frontend/
RUN ./mvnw -B -q package -DskipTests \
    && cp target/repopilot-*.jar /app/app.jar

# ---- Runtime ----
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN groupadd --system app && useradd --system --gid app --home /app app
COPY --from=build /app/app.jar app.jar
USER app
EXPOSE 8080
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
