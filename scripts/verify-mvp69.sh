#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JAVA_HOME="${JAVA_HOME:-$HOME/.sdkman/candidates/java/21.0.12-tem}"
if [[ -x "$JAVA_HOME/bin/java" ]]; then
  JAVA_VERSION="$("$JAVA_HOME/bin/java" -version 2>&1 | head -1)"
  if [[ "$JAVA_VERSION" != *'"21.'* ]]; then
    JAVA_HOME="$HOME/.sdkman/candidates/java/21.0.12-tem"
  fi
fi
export DOCKER_HOST="${DOCKER_HOST:-unix://$HOME/.docker/run/docker.sock}"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE="${TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE:-/var/run/docker.sock}"

if [[ ! -x "$JAVA_HOME/bin/java" ]]; then
  echo "Defina JAVA_HOME com um JDK 21 antes de rodar." >&2
  exit 2
fi
if ! docker info >/dev/null 2>&1; then
  echo "O Docker precisa estar rodando para os testes de integração." >&2
  exit 2
fi

echo "== Backend (JUnit/Testcontainers)"
(
  cd "$ROOT/apps/urbana-connect-api"
  JAVA_HOME="$JAVA_HOME" ./gradlew --no-daemon clean test -x jacocoTestReport
)

echo "== Hermes domain plugin"
(
  cd "$ROOT/integrations/hermes-agent/plugins/urbana-domain"
  python3 -m unittest -q test_tools
)

echo "== Frontend (Vitest + build)"
(
  cd "$ROOT/apps/poc-chat"
  npx vitest run --maxWorkers=2
  npm run build
)

if [[ "${1:-}" == "--e2e" ]]; then
  echo "== Navegador (Playwright; requer o stack local no ar)"
  (
    cd "$ROOT/apps/poc-chat"
    npx playwright test --workers=1
  )
fi

echo "Verificação concluída."
