#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
source "$SCRIPT_DIR/lib.sh"

ENV_FILE="${DADDYCOACH_ENV_FILE:-$SCRIPT_DIR/.env}"
require_readable_env "$ENV_FILE"
load_env_file "$ENV_FILE"

if [[ "${DADDYCOACH_MAINTENANCE_ENABLED:-false}" != "true" ]]; then
  echo "Set DADDYCOACH_MAINTENANCE_ENABLED=true and restart the server before recomputing." >&2
  exit 1
fi

DATE="${1:-2026-12-25}"
BASE_URL="http://127.0.0.1:${DADDYCOACH_HTTP_PORT:-8080}"
curl -fsS -X POST "$BASE_URL/api/v1/local/recompute-check-in?date=${DATE}" \
  -H "Idempotency-Key: mvp-recompute-${DATE}-$(date +%s)" \
  -H "Content-Type: application/json"
echo
echo "Recompute requested for ${DATE}. Verify with GET /api/v1/check-ins/${DATE}; do not edit daily_check_in.status in SQL."
