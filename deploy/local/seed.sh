#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
source "$SCRIPT_DIR/lib.sh"

ENV_FILE="${DADDYCOACH_ENV_FILE:-$SCRIPT_DIR/.env}"
require_readable_env "$ENV_FILE"
load_env_file "$ENV_FILE"

if [[ "${DADDYCOACH_SEED_ENABLED:-false}" != "true" ]]; then
  echo "Set DADDYCOACH_SEED_ENABLED=true in $ENV_FILE and restart before seeding." >&2
  exit 1
fi

BASE_URL="http://127.0.0.1:${DADDYCOACH_HTTP_PORT:-8080}"
curl -fsS -X POST "$BASE_URL/api/v1/local/seed" \
  -H "Idempotency-Key: local-seed-$(date +%s)" \
  -H "Content-Type: application/json"
echo
echo "Seed complete. Pairing code and device token are in the JSON above."
