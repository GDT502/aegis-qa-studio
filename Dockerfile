# Aegis QA Studio + Multi-Engine Headless Browser Runner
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
    -Dmdep.outputFile=/opt/aegis-classpath.txt -DincludeScope=test \
    && mkdir -p /opt/aegis-classes \
    && cp -r target/classes/. /opt/aegis-classes/ \
    && useradd -m -u 10001 aegis \
    && chown -R aegis:aegis /workspace /opt/aegis-classes /opt/aegis-classpath.txt

USER aegis

EXPOSE 8080

ENV ANALYST_HOST=0.0.0.0
ENV ANALYST_PORT=8080
ENV HEADLESS=true

# Default: launch Aegis QA Studio (exec forwards SIGTERM directly to Java)
CMD ["sh", "-c", "exec java -Dheadless.mode=${HEADLESS:-true} -cp /opt/aegis-classes:$(cat /opt/aegis-classpath.txt) automation.analyst.TestAnalystApp"]
