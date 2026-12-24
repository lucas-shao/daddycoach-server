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

echo "All deploy/local script regression tests passed."
