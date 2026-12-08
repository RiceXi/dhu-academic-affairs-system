# syntax=docker/dockerfile:1.7

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace

ARG MODULE

COPY pom.xml mvnw mvnw.cmd ./
COPY .mvn .mvn
COPY libs libs
COPY services services
COPY tools tools

RUN mvn -B -ntp -pl "${MODULE}" -am package -DskipTests
RUN cp "${MODULE}"/target/*-SNAPSHOT.jar /workspace/application.jar

FROM eclipse-temurin:21-jre-jammy

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system app \
    && useradd --system --gid app --home-dir /app app

WORKDIR /app
COPY --from=build --chown=app:app /workspace/application.jar /app/application.jar

USER app
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/application.jar"]
