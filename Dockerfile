# Serenity Test Analyst Studio + Headless Firefox BDD Runner
FROM maven:3.9.9-eclipse-temurin-17 AS base

RUN apt-get update \
    && apt-get install -y --no-install-recommends firefox-esr curl ca-certificates \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /workspace

# Pre-fetch Maven dependencies for fast container rebuilds
COPY pom.xml .
RUN mvn --batch-mode dependency:go-offline || true

COPY config ./config
COPY src ./src
COPY start-analyst-app.sh .

RUN mvn --batch-mode test-compile dependency:build-classpath \
    -Dmdep.outputFile=target/test-classpath.txt -DincludeScope=test

EXPOSE 8080

ENV ANALYST_PORT=8080
ENV HEADLESS=true

# Default: launch Serenity Test Analyst Studio
CMD ["sh", "-c", "java -cp target/classes:$(cat target/test-classpath.txt) automation.analyst.TestAnalystApp"]
