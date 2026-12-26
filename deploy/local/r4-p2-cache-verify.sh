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
  < "$SCRIPT_DIR/r4-p2-cache-verify.sql"

counts="$(docker exec -i daddycoach-postgres sh -ec 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -t -A' <<'SQL'
SELECT
  (SELECT COUNT(*) FROM greeting_fallback_bank
    WHERE greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
       OR quote_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
       OR quote_author ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
       OR funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正')
  || ' ' ||
  (SELECT COUNT(*) FROM daily_greeting
    WHERE greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
       OR quote_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
       OR quote_author ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
       OR funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正')
  || ' ' ||
  (SELECT COUNT(*) FROM daily_report
    WHERE (summary IS NOT NULL AND summary ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正')
       OR attention_items::text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正');
SQL
)"
counts="$(echo "$counts" | tr -d '[:space:]')"
if [[ "$counts" != "000" ]]; then
  echo "Verification failed: leftover subject wording remains in cache or fallback rows (counts=${counts})." >&2
  exit 1
fi

echo "Verification passed: cache and fallback copy contain none of the leftover subject words."
