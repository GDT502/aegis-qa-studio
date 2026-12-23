#!/usr/bin/env bash
set -euo pipefail

if [ -z "${JAVA_HOME:-}" ] && [ -d "/opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home" ]; then
  export JAVA_HOME="/opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home"
  export PATH="$JAVA_HOME/bin:$PATH"
fi

PORT="${ANALYST_PORT:-8080}"
echo "Starting Serenity Test Analyst Studio on http://localhost:${PORT} ..."
exec mvn -q compile exec:java -Dcheckstyle.skip=true -Danalyst.port="${PORT}"
