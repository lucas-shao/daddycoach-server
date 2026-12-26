#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
source "$SCRIPT_DIR/lib.sh"

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

pass() {
  echo "PASS: $*"
}

WORKDIR="$(mktemp -d)"
cleanup() {
  rm -rf "$WORKDIR"
}
trap cleanup EXIT

# 1. Special-character .env parsing
ENV_SPECIAL="$WORKDIR/special.env"
cat > "$ENV_SPECIAL" <<'EOF'
POSTGRES_PASSWORD=$2b$10$abc
FAMILY_HASH=$argon2id$v=19$m=65536
QUOTED_DOUBLE="hello world"
QUOTED_SINGLE='keep $HOME and spaces'
PLAIN_SPACES=hello world
EOF
load_env_file "$ENV_SPECIAL"
[[ "${POSTGRES_PASSWORD}" == '$2b$10$abc' ]] || fail "bcrypt-like value was expanded or truncated: ${POSTGRES_PASSWORD}"
[[ "${FAMILY_HASH}" == '$argon2id$v=19$m=65536' ]] || fail "argon2 value was expanded or truncated: ${FAMILY_HASH}"
[[ "${QUOTED_DOUBLE}" == 'hello world' ]] || fail "double-quoted value mismatch: ${QUOTED_DOUBLE}"
[[ "${QUOTED_SINGLE}" == 'keep $HOME and spaces' ]] || fail "single-quoted value mismatch: ${QUOTED_SINGLE}"
[[ "${PLAIN_SPACES}" == 'hello world' ]] || fail "unquoted spaces mismatch: ${PLAIN_SPACES}"
pass "special-character .env parsing"

# 2. Missing / unreadable .env exits non-zero immediately
MISSING_ENV="$WORKDIR/does-not-exist.env"
set +e
DADDYCOACH_ENV_FILE="$MISSING_ENV" bash "$SCRIPT_DIR/up.sh" >"$WORKDIR/missing.out" 2>"$WORKDIR/missing.err"
missing_rc=$?
set -e
[[ "$missing_rc" -ne 0 ]] || fail "missing .env should exit non-zero"
grep -q "Missing env file" "$WORKDIR/missing.err" || fail "missing .env error message absent"

UNREADABLE="$WORKDIR/unreadable.env"
printf 'POSTGRES_DB=daddycoach\n' > "$UNREADABLE"
chmod 000 "$UNREADABLE"
set +e
DADDYCOACH_ENV_FILE="$UNREADABLE" bash "$SCRIPT_DIR/up.sh" >"$WORKDIR/unreadable.out" 2>"$WORKDIR/unreadable.err"
unreadable_rc=$?
set -e
chmod 644 "$UNREADABLE"
[[ "$unreadable_rc" -ne 0 ]] || fail "unreadable .env should exit non-zero"
pass "missing/unreadable .env exits non-zero"

# 3. Simulated docker compose failure exits immediately and blocks health check
FAKE_BIN="$WORKDIR/bin"
mkdir -p "$FAKE_BIN"
cat > "$FAKE_BIN/docker" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
echo "simulated docker compose failure" >&2
exit 17
EOF
chmod +x "$FAKE_BIN/docker"

FAKE_ENV="$WORKDIR/compose.env"
cat > "$FAKE_ENV" <<'EOF'
POSTGRES_DB=daddycoach
POSTGRES_USER=daddycoach
POSTGRES_PASSWORD=daddycoach
DADDYCOACH_HTTP_PORT=18080
EOF

HEALTH_MARKER="$WORKDIR/health-called"
cat > "$FAKE_BIN/curl" <<EOF
#!/usr/bin/env bash
set -euo pipefail
echo called > "$HEALTH_MARKER"
exit 0
EOF
chmod +x "$FAKE_BIN/curl"

set +e
PATH="$FAKE_BIN:$PATH" DADDYCOACH_ENV_FILE="$FAKE_ENV" bash "$SCRIPT_DIR/up.sh" >"$WORKDIR/compose.out" 2>"$WORKDIR/compose.err"
compose_rc=$?
set -e
[[ "$compose_rc" -ne 0 ]] || fail "docker compose failure should exit non-zero"
[[ ! -e "$HEALTH_MARKER" ]] || fail "health check ran after docker compose failure"
grep -q "simulated docker compose failure" "$WORKDIR/compose.err" || fail "compose failure output missing"
pass "docker compose failure exits non-zero and blocks health check"

# 4. MVP cleanup scripts exist, stay read-safe, and refuse to run without confirmation
for script in mvp-v1-cleanup.sh mvp-v1-rollback.sh mvp-v1-verify.sh mvp-v1-recompute.sh; do
  [[ -f "$SCRIPT_DIR/$script" ]] || fail "missing $script"
  bash -n "$SCRIPT_DIR/$script" || fail "syntax error in $script"
done
for sql in mvp-v1-cleanup.sql mvp-v1-rollback.sql mvp-v1-verify.sql; do
  [[ -f "$SCRIPT_DIR/$sql" ]] || fail "missing $sql"
done
grep -q "CREATE TABLE IF NOT EXISTS mvp_v1_activity_before" "$SCRIPT_DIR/mvp-v1-cleanup.sql" || fail "cleanup SQL missing snapshot table"
grep -q "status='removed'" "$SCRIPT_DIR/mvp-v1-cleanup.sql" || fail "cleanup SQL missing plan removal"
if grep -Eiq '^[[:space:]]*DROP TABLE|^[[:space:]]*DELETE FROM (math_|english_|mistake_entry|daily_challenge|activity_record|personal_best|dad_note|media)' "$SCRIPT_DIR"/mvp-v1-*.sql; then
  fail "MVP SQL must not drop tables or delete historical rows"
fi
if grep -q "UPDATE daily_check_in SET status" "$SCRIPT_DIR"/mvp-v1-*.sql; then
  fail "MVP SQL must not hand-edit daily_check_in.status"
fi
set +e
bash "$SCRIPT_DIR/mvp-v1-cleanup.sh" >"$WORKDIR/mvp-cleanup.out" 2>"$WORKDIR/mvp-cleanup.err"
cleanup_rc=$?
bash "$SCRIPT_DIR/mvp-v1-rollback.sh" >"$WORKDIR/mvp-rollback.out" 2>"$WORKDIR/mvp-rollback.err"
rollback_rc=$?
set -e
[[ "$cleanup_rc" -ne 0 ]] || fail "cleanup script should refuse without confirmation"
[[ "$rollback_rc" -ne 0 ]] || fail "rollback script should refuse without confirmation"
grep -q "DADDYCOACH_MVP_CLEANUP_CONFIRM=yes" "$WORKDIR/mvp-cleanup.err" || fail "cleanup confirmation message absent"
pass "MVP cleanup scripts are present, syntax-clean, and confirmation-gated"

# 5. Cached subject-wording cleanup scripts stay confirmation-gated and verification stays read-only
for script in r4-p2-cache-cleanup.sh r4-p2-cache-verify.sh; do
  [[ -f "$SCRIPT_DIR/$script" ]] || fail "missing $script"
  bash -n "$SCRIPT_DIR/$script" || fail "syntax error in $script"
done
for sql in r4-p2-cache-cleanup.sql r4-p2-cache-verify.sql; do
  [[ -f "$SCRIPT_DIR/$sql" ]] || fail "missing $sql"
done
grep -q "funny_twist = '会把事情做完很棒" "$SCRIPT_DIR/r4-p2-cache-cleanup.sql" || fail "cleanup SQL missing seq 2 replacement"
grep -q "attention_items = '\[\]'::jsonb" "$SCRIPT_DIR/r4-p2-cache-cleanup.sql" || fail "cleanup SQL missing attention rewrite"
if grep -Eiq '^[[:space:]]*DROP TABLE|^[[:space:]]*DELETE FROM (math_|english_|mistake_entry|daily_challenge|activity_record|personal_best|dad_note|media|daily_greeting|daily_report|greeting_fallback_bank)' "$SCRIPT_DIR"/r4-p2-cache-*.sql; then
  fail "R4 P2 SQL must not drop tables or delete cache/protected rows"
fi
if grep -Eiq '^[[:space:]]*(UPDATE|DELETE|INSERT|DROP|ALTER|TRUNCATE|CREATE) ' "$SCRIPT_DIR/r4-p2-cache-verify.sql"; then
  fail "R4 P2 verification SQL must stay read-only"
fi
set +e
bash "$SCRIPT_DIR/r4-p2-cache-cleanup.sh" >"$WORKDIR/r4-cleanup.out" 2>"$WORKDIR/r4-cleanup.err"
r4_cleanup_rc=$?
set -e
[[ "$r4_cleanup_rc" -ne 0 ]] || fail "R4 P2 cleanup script should refuse without confirmation"
grep -q "DADDYCOACH_R4_P2_CLEANUP_CONFIRM=yes" "$WORKDIR/r4-cleanup.err" || fail "R4 P2 cleanup confirmation message absent"
pass "R4 P2 cache cleanup scripts are present, syntax-clean, confirmation-gated, and verification is read-only"

# 6. Greeting cleanup still treats 「英语」 as forbidden; report cleanup/verify allow ordinary 「英语」.
grep -q "greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'" "$SCRIPT_DIR/r4-p2-cache-cleanup.sql" \
  || fail "R4 P2 greeting cleanup must keep 英语 forbidden"
grep -q "summary ~ '数学|英文|单词|做题|跟读|错题|卷子|字写得端正'" "$SCRIPT_DIR/r4-p2-cache-cleanup.sql" \
  || fail "R4 P2 report cleanup must allow ordinary 英语 wording"
if grep -q "summary ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'" "$SCRIPT_DIR/r4-p2-cache-cleanup.sql"; then
  fail "R4 P2 report cleanup must not treat 英语 as leftover subject wording"
fi
grep -q "summary ~ '数学|英文|单词|做题|跟读|错题|卷子|字写得端正'" "$SCRIPT_DIR/r4-p2-cache-verify.sql" \
  || fail "R4 P2 report verify must allow ordinary 英语 wording"
if grep -q "summary ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'" "$SCRIPT_DIR/r4-p2-cache-verify.sql"; then
  fail "R4 P2 report verify must not treat 英语 as leftover subject wording"
fi
grep -q "greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'" "$SCRIPT_DIR/r4-p2-cache-verify.sql" \
  || fail "R4 P2 greeting verify must keep 英语 forbidden"
pass "R4 P2 report filters allow ordinary 英语 while greetings still forbid it"

# 7. V13 english/reading verification stays read-only and refuses historical recompute advice for 2026-12-25 only as a warning.
[[ -f "$SCRIPT_DIR/v13-english-reading-verify.sh" ]] || fail "missing v13-english-reading-verify.sh"
[[ -f "$SCRIPT_DIR/v13-english-reading-verify.sql" ]] || fail "missing v13-english-reading-verify.sql"
bash -n "$SCRIPT_DIR/v13-english-reading-verify.sh" || fail "syntax error in v13-english-reading-verify.sh"
if grep -Eiq '^[[:space:]]*(UPDATE|DELETE|INSERT|DROP|ALTER|TRUNCATE|CREATE) ' "$SCRIPT_DIR/v13-english-reading-verify.sql"; then
  fail "V13 verification SQL must stay read-only"
fi
grep -q "Asia/Shanghai" "$SCRIPT_DIR/v13-english-reading-verify.sql" || fail "V13 verify SQL must use Asia/Shanghai"
grep -q "english_daily" "$SCRIPT_DIR/v13-english-reading-verify.sql" || fail "V13 verify SQL missing english_daily"
grep -q "reading" "$SCRIPT_DIR/v13-english-reading-verify.sql" || fail "V13 verify SQL missing reading"
grep -q "2026-12-25" "$SCRIPT_DIR/v13-english-reading-verify.sh" || fail "V13 verify script must warn against recomputing 2026-12-25"
pass "V13 english/reading verification scripts are present, syntax-clean, and read-only"

echo "All deploy/local script regression tests passed."
