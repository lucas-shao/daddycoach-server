#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
source "$SCRIPT_DIR/lib.sh"

if [[ "${DADDYCOACH_R4_P2_CLEANUP_CONFIRM:-}" != "yes" ]]; then
  echo "Refusing to run. Set DADDYCOACH_R4_P2_CLEANUP_CONFIRM=yes after pausing writes." >&2
  exit 1
fi

ENV_FILE="${DADDYCOACH_ENV_FILE:-$SCRIPT_DIR/.env}"
require_readable_env "$ENV_FILE"
load_env_file "$ENV_FILE"

: "${POSTGRES_USER:?POSTGRES_USER is required}"
: "${POSTGRES_DB:?POSTGRES_DB is required}"

umask 077
dump="daddycoach-pre-r4-p2-$(TZ=Asia/Shanghai date +%Y%m%d-%H%M%S).dump"
docker exec daddycoach-postgres sh -ec 'pg_dump -Fc -U "$POSTGRES_USER" -d "$POSTGRES_DB"' > "$dump"
docker exec -i daddycoach-postgres pg_restore -l < "$dump" >/dev/null

docker exec -i daddycoach-postgres sh -ec 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' \
  < "$SCRIPT_DIR/r4-p2-cache-cleanup.sql"

echo "Cached subject-wording cleanup applied. Next: bash deploy/local/r4-p2-cache-verify.sh"
echo "Backup: $dump"
