#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
source "$SCRIPT_DIR/lib.sh"

ENV_FILE="${DADDYCOACH_ENV_FILE:-$SCRIPT_DIR/.env.prod}"

require_non_root
require_readable_env "$ENV_FILE"
enforce_env_permissions "$ENV_FILE"
load_env_file "$ENV_FILE"
require_docker_access

: "${POSTGRES_DB:?POSTGRES_DB is required}"
: "${POSTGRES_USER:?POSTGRES_USER is required}"
: "${BACKUP_DIR:?BACKUP_DIR is required}"

RETENTION_DAYS="${BACKUP_RETENTION_DAYS:-14}"
umask 077
mkdir -p "$BACKUP_DIR"
chmod 700 "$BACKUP_DIR"

STAMP="$(shanghai_now)"
DUMP_PATH="$BACKUP_DIR/daddycoach-${STAMP}.dump"
TMP_DUMP="${DUMP_PATH}.tmp"

cleanup_tmp_dump() {
  rm -f "$TMP_DUMP"
}
trap cleanup_tmp_dump EXIT

docker exec daddycoach-prod-postgres \
  pg_dump -Fc -U "$POSTGRES_USER" -d "$POSTGRES_DB" > "$TMP_DUMP"
chmod 600 "$TMP_DUMP"

if [[ ! -s "$TMP_DUMP" ]]; then
  echo "Backup dump is empty: $DUMP_PATH" >&2
  rm -f "$TMP_DUMP"
  exit 1
fi

docker exec -i daddycoach-prod-postgres pg_restore -l > /dev/null < "$TMP_DUMP"

mv -f "$TMP_DUMP" "$DUMP_PATH"
chmod 600 "$DUMP_PATH"
trap - EXIT

echo "Wrote $DUMP_PATH ($(wc -c < "$DUMP_PATH") bytes)"

# Prune only after a successful non-empty dump.
find "$BACKUP_DIR" -type f -name 'daddycoach-*.dump' -mtime "+$RETENTION_DAYS" -print -delete
