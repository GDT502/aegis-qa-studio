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

PORT="${EDITOR_PORT:-8081}"
STUDIO_URL="${AEGIS_STUDIO_URL:-http://localhost:8080}"
echo "Starting Aegis Test Code Editor Add-On on http://localhost:${PORT} (Studio: ${STUDIO_URL}) ..."
exec "${MVN_CMD}" -q compile exec:java \
  -Dcheckstyle.skip=true \
  -Dexec.mainClass="automation.analyst.TestEditorAddOnApp" \
  -Deditor.port="${PORT}" \
  -Daegis.studio.url="${STUDIO_URL}"
