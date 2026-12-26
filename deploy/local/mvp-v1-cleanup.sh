#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
source "$SCRIPT_DIR/lib.sh"

if [[ "${DADDYCOACH_MVP_CLEANUP_CONFIRM:-}" != "yes" ]]; then
  echo "Refusing to run. Set DADDYCOACH_MVP_CLEANUP_CONFIRM=yes after pausing writes." >&2
  exit 1
fi

ENV_FILE="${DADDYCOACH_ENV_FILE:-$SCRIPT_DIR/.env}"
require_readable_env "$ENV_FILE"
load_env_file "$ENV_FILE"

: "${POSTGRES_USER:?POSTGRES_USER is required}"
: "${POSTGRES_DB:?POSTGRES_DB is required}"

umask 077
dump="daddycoach-pre-mvp-$(TZ=Asia/Shanghai date +%Y%m%d-%H%M%S).dump"
docker exec daddycoach-postgres sh -ec 'pg_dump -Fc -U "$POSTGRES_USER" -d "$POSTGRES_DB"' > "$dump"
docker exec -i daddycoach-postgres pg_restore -l < "$dump" >/dev/null

docker exec -i daddycoach-postgres sh -ec 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' \
  < "$SCRIPT_DIR/mvp-v1-cleanup.sql"

echo "Cleanup SQL applied. Next: bash deploy/local/mvp-v1-recompute.sh && bash deploy/local/mvp-v1-verify.sh"
echo "Backup: $dump"
