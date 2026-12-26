#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
source "$SCRIPT_DIR/lib.sh"

ENV_FILE="${DADDYCOACH_ENV_FILE:-$SCRIPT_DIR/.env}"
require_readable_env "$ENV_FILE"
load_env_file "$ENV_FILE"

: "${POSTGRES_USER:?POSTGRES_USER is required}"
: "${POSTGRES_DB:?POSTGRES_DB is required}"

docker exec -i daddycoach-postgres sh -ec 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' \
  < "$SCRIPT_DIR/v13-english-reading-verify.sql"

echo "Read-only V13 verification queries completed. Do not recompute 2026-12-25."
echo "After Flyway V13, recompute only Shanghai today and later planned dates, for example:"
echo "  POST /api/v1/local/recompute-check-in?date=2026-12-26"
echo "  POST /api/v1/local/recompute-check-in?date=2026-12-27"
