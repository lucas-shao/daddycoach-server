#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
source "$SCRIPT_DIR/lib.sh"

ENV_FILE="${DADDYCOACH_ENV_FILE:-$SCRIPT_DIR/.env}"
require_readable_env "$ENV_FILE"
load_env_file "$ENV_FILE"

mkdir -p "${CODEX_AUTH_PATH:-$SCRIPT_DIR/.codex-auth}"

cd "$SCRIPT_DIR"
compose up -d --build --wait

HEALTH_URL="http://127.0.0.1:${DADDYCOACH_HTTP_PORT:-8080}/api/v1/health"
attempt=0
until curl -fsS "$HEALTH_URL" >/dev/null; do
  attempt=$((attempt + 1))
  if [[ "$attempt" -ge 30 ]]; then
    echo "Health check failed: $HEALTH_URL" >&2
    exit 1
  fi
  sleep 2
done

echo "DaddyCoach is up at $HEALTH_URL"
