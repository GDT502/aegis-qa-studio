#!/usr/bin/env bash
set -euo pipefail

cd "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if [ -z "${JAVA_HOME:-}" ] && [ -d "/opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home" ]; then
  export JAVA_HOME="/opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home"
  export PATH="$JAVA_HOME/bin:$PATH"
fi

MVN_CMD="mvn"
if ! command -v mvn >/dev/null 2>&1 && [ -x "./mvnw" ]; then
  MVN_CMD="./mvnw"
fi

PORT="${ANALYST_PORT:-8080}"
echo "Starting Aegis QA Studio on http://localhost:${PORT} ..."
exec "${MVN_CMD}" -q compile exec:java -Dcheckstyle.skip=true -Danalyst.port="${PORT}"
