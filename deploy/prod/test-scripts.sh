#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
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

for script in deploy.sh init-env.sh init-host.sh backup-db.sh migrate-from-local.sh package-release.sh test-scripts.sh test-healthcheck.sh healthcheck.sh lib.sh; do
  [[ -f "$SCRIPT_DIR/$script" ]] || fail "missing $script"
  bash -n "$SCRIPT_DIR/$script" || fail "syntax error in $script"
done
pass "production scripts exist and are syntax-clean"

# 1. Special-character .env parsing
ENV_SPECIAL="$WORKDIR/special.env"
cat > "$ENV_SPECIAL" <<'EOF'
POSTGRES_PASSWORD=$2b$10$abc
FAMILY_HASH=$argon2id$v=19$m=65536
QUOTED_DOUBLE="hello world"
QUOTED_SINGLE='keep $HOME and spaces'
PLAIN_SPACES=hello world
JAVA_OPTS="-Xms128m -Xmx384m -XX:MaxMetaspaceSize=160m"
EOF
load_env_file "$ENV_SPECIAL"
[[ "${POSTGRES_PASSWORD}" == '$2b$10$abc' ]] || fail "bcrypt-like value was expanded or truncated: ${POSTGRES_PASSWORD}"
[[ "${FAMILY_HASH}" == '$argon2id$v=19$m=65536' ]] || fail "argon2 value was expanded or truncated: ${FAMILY_HASH}"
[[ "${QUOTED_DOUBLE}" == 'hello world' ]] || fail "double-quoted value mismatch: ${QUOTED_DOUBLE}"
[[ "${QUOTED_SINGLE}" == 'keep $HOME and spaces' ]] || fail "single-quoted value mismatch: ${QUOTED_SINGLE}"
[[ "${PLAIN_SPACES}" == 'hello world' ]] || fail "unquoted spaces mismatch: ${PLAIN_SPACES}"
[[ "${JAVA_OPTS}" == '-Xms128m -Xmx384m -XX:MaxMetaspaceSize=160m' ]] || fail "quoted JAVA_OPTS mismatch: ${JAVA_OPTS}"
pass "special-character .env parsing"

# 2. Non-root and first-run permissions
MISSING_ENV="$WORKDIR/does-not-exist.env"
set +e
DADDYCOACH_ENV_FILE="$MISSING_ENV" bash "$SCRIPT_DIR/deploy.sh" >"$WORKDIR/missing.out" 2>"$WORKDIR/missing.err"
missing_rc=$?
set -e
[[ "$missing_rc" -ne 0 ]] || fail "missing .env.prod should exit non-zero"
grep -q "Missing env file" "$WORKDIR/missing.err" || fail "missing .env.prod error message absent"

UNREADABLE="$WORKDIR/unreadable.env"
printf 'POSTGRES_DB=daddycoach\n' > "$UNREADABLE"
chmod 000 "$UNREADABLE"
set +e
DADDYCOACH_ENV_FILE="$UNREADABLE" bash "$SCRIPT_DIR/deploy.sh" >"$WORKDIR/unreadable.out" 2>"$WORKDIR/unreadable.err"
unreadable_rc=$?
set -e
chmod 644 "$UNREADABLE"
[[ "$unreadable_rc" -ne 0 ]] || fail "unreadable .env.prod should exit non-zero"
grep -q "not readable" "$WORKDIR/unreadable.err" || fail "unreadable .env.prod error message absent"

if command -v sudo >/dev/null 2>&1 && sudo -n true >/dev/null 2>&1; then
  ROOT_ENV="$WORKDIR/root-owned.env"
  printf 'POSTGRES_DB=daddycoach\n' > "$ROOT_ENV"
  sudo chown root:root "$ROOT_ENV"
  sudo chmod 600 "$ROOT_ENV"
  set +e
  DADDYCOACH_ENV_FILE="$ROOT_ENV" bash "$SCRIPT_DIR/deploy.sh" >"$WORKDIR/root.out" 2>"$WORKDIR/root.err"
  root_rc=$?
  set -e
  sudo rm -f "$ROOT_ENV"
  [[ "$root_rc" -ne 0 ]] || fail "root-owned unreadable .env.prod should exit non-zero"
  grep -Eq "not readable|root-owned" "$WORKDIR/root.err" || fail "root-owned .env.prod detection message absent"
else
  echo "SKIP: sudo unavailable for root-owned .env.prod fixture"
fi

set +e
bash "$SCRIPT_DIR/init-host.sh" >"$WORKDIR/init-host-nonroot.out" 2>"$WORKDIR/init-host-nonroot.err"
init_host_rc=$?
set -e
if [[ "$(id -u)" -ne 0 ]]; then
  [[ "$init_host_rc" -ne 0 ]] || fail "init-host.sh should refuse non-root execution"
  grep -q "root or via sudo" "$WORKDIR/init-host-nonroot.err" || fail "init-host non-root message absent"
fi
grep -q 'vm.swappiness=10' "$SCRIPT_DIR/init-host.sh" || fail "init-host.sh missing swappiness=10"
grep -q '/swapfile' "$SCRIPT_DIR/init-host.sh" || fail "init-host.sh missing /swapfile"
grep -q 'usermod -aG docker' "$SCRIPT_DIR/init-host.sh" || fail "init-host.sh missing docker group membership"
pass "non-root and first-run permission checks"

# Shared fake runtime fixtures
H5_DIR="$WORKDIR/h5-dist"
mkdir -p "$H5_DIR"
printf '<html>daddycoach</html>\n' > "$H5_DIR/index.html"
printf '{"version":"test-h5"}\n' > "$H5_DIR/version.json"

write_fake_env() {
  local dest="$1"
  cat > "$dest" <<EOF
POSTGRES_DB=daddycoach
POSTGRES_USER=daddycoach
POSTGRES_PASSWORD=\$2b\$10\$prod
DADDYCOACH_FAMILY_PASSPHRASE=family-pass
DADDYCOACH_MEDIA_HMAC_SECRET=media-secret
H5_DIST_DIR=$H5_DIR
TARGET_GIT_SHA=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
DADDYCOACH_SERVER_IMAGE=daddycoach-server:prod
IMAGE_ARCHIVE=$WORKDIR/missing-image.tar.gz
H5_VERSION_FILE=version.json
DADDYCOACH_H5_EXPECTED_VERSION=test-h5
EOF
  chmod 600 "$dest"
}

FAKE_BIN="$WORKDIR/bin"
mkdir -p "$FAKE_BIN"
HEALTH_MARKER="$WORKDIR/health-called"
LOAD_MARKER="$WORKDIR/load-called"
UP_MARKER="$WORKDIR/up-called"

write_fake_docker() {
  local mode="$1"
  cat > "$FAKE_BIN/docker" <<EOF
#!/usr/bin/env bash
set -euo pipefail
mode="$mode"
health_marker="$HEALTH_MARKER"
load_marker="$LOAD_MARKER"
up_marker="$UP_MARKER"
cmd="\${1:-}"
shift || true
if [[ "\$cmd" == "info" ]]; then
  exit 0
fi
if [[ "\$cmd" == "compose" ]]; then
  if [[ "\${1:-}" == "version" ]]; then
    echo "Docker Compose version v2"
    exit 0
  fi
  args="\$*"
  if [[ "\$args" == *" build"* || "\$args" == build* ]]; then
    echo "production deploy must not build on the 1 GB host" >&2
    exit 19
  fi
  if [[ "\$args" == *" up"* || "\$args" == up* ]]; then
    echo up > "\$up_marker"
    if [[ "\$mode" == "startup-fail" ]]; then
      echo "simulated container startup failure" >&2
      exit 18
    fi
    exit 0
  fi
  if [[ "\$args" == *" exec"* || "\$args" == exec* ]]; then
    echo called > "\$health_marker"
    echo '{"code":"OK","data":{"status":"UP","db":"UP"}}'
    exit 0
  fi
  echo "unexpected compose args: \$args" >&2
  exit 2
fi
if [[ "\$cmd" == "load" ]]; then
  echo load > "\$load_marker"
  if [[ "\$mode" == "load-fail" ]]; then
    echo "simulated docker load failure" >&2
    exit 17
  fi
  cat >/dev/null
  exit 0
fi
if [[ "\$cmd" == "image" && "\${1:-}" == "inspect" ]]; then
  if [[ "\$mode" == "missing-image" ]]; then
    echo "simulated missing image" >&2
    exit 16
  fi
  if [[ "\$*" == *".Id"* ]]; then
    if [[ "\$mode" == "mismatch" ]]; then
      echo "sha256:loaded-image"
    else
      echo "sha256:matching-image"
    fi
    exit 0
  fi
  if [[ "\$*" == *"revision"* ]]; then
    echo "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    exit 0
  fi
  exit 0
fi
if [[ "\$cmd" == "inspect" ]]; then
  if [[ "\$*" == *".Image"* ]]; then
    if [[ "\$mode" == "mismatch" ]]; then
      echo "sha256:running-other-image"
    else
      echo "sha256:matching-image"
    fi
    exit 0
  fi
  if [[ "\$*" == *"revision"* ]]; then
    if [[ "\$mode" == "mismatch" ]]; then
      echo "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
    else
      echo "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    fi
    exit 0
  fi
  exit 0
fi
if [[ "\$cmd" == "pull" ]]; then
  exit 0
fi
echo "unexpected docker command: \$cmd \$*" >&2
exit 2
EOF
  chmod +x "$FAKE_BIN/docker"
}

# 3. Fault injection: missing env already covered. Image load failure and startup failure.
write_fake_env "$WORKDIR/ok.env"
printf 'fake-image-bytes\n' | gzip -c > "$WORKDIR/fake-image.tar.gz"
python3 - "$WORKDIR/ok.env" "$WORKDIR/fake-image.tar.gz" <<'PY'
from pathlib import Path
import sys
path = Path(sys.argv[1])
text = path.read_text()
text = text.replace("IMAGE_ARCHIVE=" + str(Path(sys.argv[1]).parent / "missing-image.tar.gz"), "IMAGE_ARCHIVE=" + sys.argv[2])
path.write_text(text)
PY

rm -f "$HEALTH_MARKER" "$LOAD_MARKER" "$UP_MARKER"
write_fake_docker "load-fail"
set +e
PATH="$FAKE_BIN:$PATH" DADDYCOACH_ENV_FILE="$WORKDIR/ok.env" bash "$SCRIPT_DIR/deploy.sh" >"$WORKDIR/load.out" 2>"$WORKDIR/load.err"
load_rc=$?
set -e
[[ "$load_rc" -ne 0 ]] || fail "docker load failure should exit non-zero"
[[ ! -e "$HEALTH_MARKER" ]] || fail "health check ran after docker load failure"
[[ ! -e "$UP_MARKER" ]] || fail "container startup ran after docker load failure"
grep -q "simulated docker load failure" "$WORKDIR/load.err" || fail "docker load failure output missing"

rm -f "$HEALTH_MARKER" "$LOAD_MARKER" "$UP_MARKER"
write_fake_docker "startup-fail"
set +e
PATH="$FAKE_BIN:$PATH" DADDYCOACH_ENV_FILE="$WORKDIR/ok.env" bash "$SCRIPT_DIR/deploy.sh" >"$WORKDIR/up.out" 2>"$WORKDIR/up.err"
up_rc=$?
set -e
[[ "$up_rc" -ne 0 ]] || fail "container startup failure should exit non-zero"
[[ ! -e "$HEALTH_MARKER" ]] || fail "health check ran after container startup failure"
grep -q "simulated container startup failure" "$WORKDIR/up.err" || fail "startup failure output missing"

# Missing archive and missing local image must fail before health check.
write_fake_env "$WORKDIR/missing-image.env"
rm -f "$HEALTH_MARKER"
write_fake_docker "missing-image"
set +e
PATH="$FAKE_BIN:$PATH" DADDYCOACH_ENV_FILE="$WORKDIR/missing-image.env" bash "$SCRIPT_DIR/deploy.sh" >"$WORKDIR/missing-image.out" 2>"$WORKDIR/missing-image.err"
missing_image_rc=$?
set -e
[[ "$missing_image_rc" -ne 0 ]] || fail "missing prebuilt image should exit non-zero"
[[ ! -e "$HEALTH_MARKER" ]] || fail "health check ran after missing image failure"
pass "fault injection exits non-zero and blocks health check"

# 4. Real deployed version verification
rm -f "$HEALTH_MARKER"
write_fake_docker "match"
PATH="$FAKE_BIN:$PATH" DADDYCOACH_ENV_FILE="$WORKDIR/ok.env" bash "$SCRIPT_DIR/deploy.sh" >"$WORKDIR/match.out" 2>"$WORKDIR/match.err"
grep -q "Verified image" "$WORKDIR/match.out" || fail "matching version verification did not succeed"
[[ -e "$HEALTH_MARKER" ]] || fail "matching deploy did not run health check"

rm -f "$HEALTH_MARKER"
write_fake_docker "mismatch"
set +e
PATH="$FAKE_BIN:$PATH" DADDYCOACH_ENV_FILE="$WORKDIR/ok.env" bash "$SCRIPT_DIR/deploy.sh" >"$WORKDIR/mismatch.out" 2>"$WORKDIR/mismatch.err"
mismatch_rc=$?
set -e
[[ "$mismatch_rc" -ne 0 ]] || fail "mismatched running image/SHA should exit non-zero"
[[ -e "$HEALTH_MARKER" ]] || fail "mismatch case should still reach health check before version verification"
grep -Eq "does not match" "$WORKDIR/mismatch.err" || fail "mismatch error message absent"
pass "deployed version verification accepts matches and rejects mismatches"

# Off-host build contract and 1 GB memory flags
grep -q "linux/amd64" "$SCRIPT_DIR/package-release.sh" || fail "package-release.sh missing amd64 target"
grep -q "linux/arm64" "$SCRIPT_DIR/package-release.sh" || fail "package-release.sh missing arm64 target"
grep -q "docker save" "$SCRIPT_DIR/package-release.sh" || fail "package-release.sh missing docker save"
if grep -Eq 'compose build|mvnw|npm run build' "$SCRIPT_DIR/deploy.sh"; then
  fail "deploy.sh must not compile on the 1 GB host"
fi
grep -q -- "--no-build" "$SCRIPT_DIR/deploy.sh" || fail "deploy.sh must start with --no-build"
grep -q "mem_limit: 256m" "$SCRIPT_DIR/docker-compose.yml" || fail "postgres mem_limit is not 256m"
grep -q "mem_limit: 576m" "$SCRIPT_DIR/docker-compose.yml" || fail "server mem_limit is not 576m"
grep -q "mem_limit: 128m" "$SCRIPT_DIR/docker-compose.yml" || fail "caddy mem_limit is not 128m"
grep -q "shared_buffers=128MB" "$SCRIPT_DIR/docker-compose.yml" || fail "postgres shared_buffers missing"
grep -q "maintenance_work_mem=32MB" "$SCRIPT_DIR/docker-compose.yml" || fail "postgres maintenance_work_mem missing"
grep -q "max_connections=30" "$SCRIPT_DIR/docker-compose.yml" || fail "postgres max_connections missing"
grep -q 'Permissions-Policy "camera=(self), microphone=(self), geolocation=()"' "$SCRIPT_DIR/Caddyfile" || fail "Caddyfile must allow same-origin camera and microphone"
grep -q -- "-Xmx384m" "$SCRIPT_DIR/docker-compose.yml" || fail "JVM heap cap missing"
grep -q "MaxMetaspaceSize=160m" "$SCRIPT_DIR/docker-compose.yml" || fail "JVM metaspace cap missing"
if grep -q "build:" "$SCRIPT_DIR/docker-compose.yml"; then
  fail "production compose must not define an on-host build"
fi
pass "1 GB memory limits and off-host build contract"

# Migration stays assets-only
grep -q "version = 3" "$SCRIPT_DIR/migrate-from-local.sh" || fail "migration must select version=3 dad voices"
grep -q -- "--dry-run" "$SCRIPT_DIR/migrate-from-local.sh" || fail "migration missing --dry-run"
set +e
bash "$SCRIPT_DIR/migrate-from-local.sh" --mode=full --import --bundle "$WORKDIR" >"$WORKDIR/mode.out" 2>"$WORKDIR/mode.err"
mode_rc=$?
set -e
[[ "$mode_rc" -ne 0 ]] || fail "migrate-from-local.sh should refuse --mode=full"
grep -q "assets-only" "$WORKDIR/mode.err" || fail "assets-only refusal message absent"
pass "asset migration refuses full test-data import"

if command -v docker >/dev/null 2>&1 && docker compose version >/dev/null 2>&1; then
  COMPOSE_ENV="$WORKDIR/compose.env"
  cp "$SCRIPT_DIR/.env.example" "$COMPOSE_ENV"
  docker compose --env-file "$COMPOSE_ENV" -f "$SCRIPT_DIR/docker-compose.yml" config >"$WORKDIR/compose.config"
  grep -q "daddycoach-prod-postgres" "$WORKDIR/compose.config" || fail "compose config missing postgres"
  grep -q "shared_buffers=128MB" "$WORKDIR/compose.config" || fail "compose config missing postgres tuning"
  pass "docker compose config renders the 1 GB production stack"
else
  echo "SKIP: docker compose is not available for config rendering"
fi

# Backup dumps must be owner-only even when the process umask is permissive.
BACKUP_ENV="$WORKDIR/backup.env"
BACKUP_DIR_TEST="$WORKDIR/backups"
write_fake_env "$BACKUP_ENV"
{
  printf 'BACKUP_DIR=%s\n' "$BACKUP_DIR_TEST"
  printf 'BACKUP_RETENTION_DAYS=14\n'
} >> "$BACKUP_ENV"
chmod 600 "$BACKUP_ENV"
mkdir -p "$BACKUP_DIR_TEST"
chmod 700 "$BACKUP_DIR_TEST"

cat > "$FAKE_BIN/docker" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
cmd="${1:-}"
shift || true
if [[ "$cmd" == "info" ]]; then
  exit 0
fi
if [[ "$cmd" == "compose" && "${1:-}" == "version" ]]; then
  echo "Docker Compose version v2"
  exit 0
fi
if [[ "$cmd" == "exec" ]]; then
  args="$*"
  if [[ "$args" == *"pg_dump"* ]]; then
    printf 'FAKE-PGDUMP-CUSTOM-FORMAT\n'
    exit 0
  fi
  if [[ "$args" == *"pg_restore"* ]]; then
    cat >/dev/null
    exit 0
  fi
  echo "unexpected docker exec args: $args" >&2
  exit 2
fi
echo "unexpected docker command: $cmd $*" >&2
exit 2
EOF
chmod +x "$FAKE_BIN/docker"

(
  umask 000
  PATH="$FAKE_BIN:$PATH" DADDYCOACH_ENV_FILE="$BACKUP_ENV" bash "$SCRIPT_DIR/backup-db.sh" >"$WORKDIR/backup.out" 2>"$WORKDIR/backup.err"
)
dump_file=""
for candidate in "$BACKUP_DIR_TEST"/daddycoach-*.dump; do
  [[ -f "$candidate" ]] || continue
  dump_file="$candidate"
  break
done
[[ -n "$dump_file" && -s "$dump_file" ]] || fail "backup-db.sh did not write a non-empty dump"
dump_mode="$(stat -c '%a' "$dump_file" 2>/dev/null || stat -f '%OLp' "$dump_file")"
[[ "$dump_mode" == "600" ]] || fail "backup dump mode is $dump_mode, expected 600"
dir_mode="$(stat -c '%a' "$BACKUP_DIR_TEST" 2>/dev/null || stat -f '%OLp' "$BACKUP_DIR_TEST")"
[[ "$dir_mode" == "700" ]] || fail "backup dir mode is $dir_mode, expected 700"
if find "$BACKUP_DIR_TEST" -maxdepth 1 -type f -name 'daddycoach-*.dump.tmp' | grep -q .; then
  fail "backup-db.sh left a temporary dump file behind"
fi
grep -q "umask 077" "$SCRIPT_DIR/backup-db.sh" || fail "backup-db.sh must set umask 077"
grep -q 'chmod 600 "\$TMP_DUMP"' "$SCRIPT_DIR/backup-db.sh" || fail "backup-db.sh must chmod 600 the temp dump"
grep -q 'chmod 600 "\$DUMP_PATH"' "$SCRIPT_DIR/backup-db.sh" || fail "backup-db.sh must chmod 600 the final dump"
pass "backup-db.sh writes .dump files with mode 600"

# Import must keep every version=3 clip, including multiple clips in the same scene.
if grep -Eq 'scene = \{scene\} AND version = 3' "$SCRIPT_DIR/migrate-from-local.sh"; then
  fail "migrate-from-local.sh still matches version=3 clips by scene"
fi
grep -q 'WHERE id = {id} AND family_id = {family}' "$SCRIPT_DIR/migrate-from-local.sh" \
  || fail "migrate-from-local.sh must match dad_voice_clip rows by (id, family_id)"

VOICE_BUNDLE="$WORKDIR/voice-bundle"
mkdir -p "$VOICE_BUNDLE"
python3 - "$VOICE_BUNDLE/manifest.json" <<'PY'
import json, sys
voices = []
files = []
for idx, scene in enumerate(["checkin"] * 3 + ["pb"] * 3, start=1):
    clip_id = f"01VOICECLIP{idx:015d}"
    media_id = f"01VOICEMEDIA{idx:014d}"
    item = {
        "id": clip_id,
        "mediaId": media_id,
        "scene": scene,
        "durationMs": 1200 + idx,
        "source": "recorded",
        "transcript": f"{scene}-{idx}",
        "isActive": True,
        "version": 3,
        "storageKey": f"src/{media_id}",
        "mediaType": "audio/mp4",
        "byteSize": 2048,
        "owner": "dad",
        "purpose": "DAD_VOICE_CLIP",
        "status": "ready",
        "sha256": "0" * 64,
    }
    voices.append(item)
    files.append(item)
photos = []
avatar = {
    "id": "01PHOTOAVATAR0000000000001",
    "mediaId": "01PHOTOMEDIAAVATAR00000001",
    "scene": "avatar",
    "expression": None,
    "displayOrder": 0,
    "isActive": True,
    "version": 1,
    "storageKey": "src/avatar",
    "mediaType": "image/png",
    "byteSize": 1024,
    "durationMs": None,
    "owner": "dad",
    "purpose": "DAD_PHOTO",
    "status": "ready",
    "sha256": "1" * 64,
}
photos.append(avatar)
files.append(avatar)
for idx in range(1, 8):
    photo = {
        "id": f"01PHOTOCELEB{idx:014d}",
        "mediaId": f"01PHOTOMEDIACELEB{idx:09d}",
        "scene": "pb_celebration",
        "expression": "smile",
        "displayOrder": idx,
        "isActive": True,
        "version": 1,
        "storageKey": f"src/celeb-{idx}",
        "mediaType": "image/png",
        "byteSize": 1024,
        "durationMs": None,
        "owner": "dad",
        "purpose": "DAD_PHOTO",
        "status": "ready",
        "sha256": "2" * 64,
    }
    photos.append(photo)
    files.append(photo)
manifest = {
    "sourceFamilyId": "01SOURCEFAMILY000000000001",
    "voices": voices,
    "photos": photos,
    "files": files,
}
with open(sys.argv[1], "w", encoding="utf-8") as fh:
    json.dump(manifest, fh)
PY

PROD_FAMILY="01PRODFAMILY00000000000001"
PROD_CHILD="01PRODCHILD000000000000001"
python3 - "$SCRIPT_DIR/migrate-from-local.sh" "$VOICE_BUNDLE" "$PROD_FAMILY" "$PROD_CHILD" > "$WORKDIR/import-voices.sql" <<'PY'
import pathlib, sys
script_path, bundle, family, child = sys.argv[1:5]
text = pathlib.Path(script_path).read_text(encoding="utf-8")
start_marker = 'python3 - "$BUNDLE_DIR" "$prod_family" "$prod_child" <<\'PY\' > /tmp/daddycoach-asset-import.sql\n'
start = text.find(start_marker)
if start < 0:
    raise SystemExit("import SQL generator not found in migrate-from-local.sh")
start += len(start_marker)
end = text.find("\nPY\n", start)
if end < 0:
    raise SystemExit("import SQL generator terminator not found")
code = text[start:end]
sys.argv = ["generate-import-sql", bundle, family, child]
exec(compile(code, script_path, "exec"), {"__name__": "__main__"})
PY
grep -q "01VOICECLIP000000000000001" "$WORKDIR/import-voices.sql" || fail "generated import SQL missing first voice clip id"
if grep -Eq "scene = 'checkin' AND version = 3" "$WORKDIR/import-voices.sql"; then
  fail "generated import SQL still matches version=3 clips by scene"
fi

psql_admin() {
  PGPASSWORD="$PGPASSWORD" psql -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$1" -v ON_ERROR_STOP=1 "${@:2}"
}

PGHOST="${PGHOST:-127.0.0.1}"
PGPORT="${PGPORT:-5432}"
PGUSER="${PGUSER:-${DADDYCOACH_DB_USER:-daddycoach}}"
PGPASSWORD="${PGPASSWORD:-${DADDYCOACH_DB_PASSWORD:-daddycoach}}"
SCRIPT_TEST_DB="daddycoach_prod_script_test"

if command -v psql >/dev/null 2>&1 && psql_admin postgres -Atc "SELECT 1" >/dev/null 2>&1; then
  psql_admin postgres -c "DROP DATABASE IF EXISTS ${SCRIPT_TEST_DB};" >/dev/null 2>&1
  psql_admin postgres -c "CREATE DATABASE ${SCRIPT_TEST_DB};" >/dev/null
  psql_admin "$SCRIPT_TEST_DB" >/dev/null <<SQL
CREATE TABLE family (
  id VARCHAR(26) PRIMARY KEY,
  name VARCHAR(64) NOT NULL,
  timezone VARCHAR(32) NOT NULL DEFAULT 'Asia/Shanghai',
  passphrase_hash VARCHAR(255) NOT NULL,
  dad_avatar_id VARCHAR(26),
  dad_photo_ids JSONB NOT NULL DEFAULT '[]',
  encouragement_clip_ids_by_scene JSONB NOT NULL DEFAULT '{}',
  settings_version INT NOT NULL DEFAULT 1,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE media_asset (
  id VARCHAR(26) PRIMARY KEY,
  family_id VARCHAR(26) NOT NULL REFERENCES family(id),
  child_id VARCHAR(26),
  storage_key VARCHAR(255) NOT NULL UNIQUE,
  media_type VARCHAR(64) NOT NULL,
  byte_size BIGINT NOT NULL,
  duration_ms INT,
  owner VARCHAR(8) NOT NULL,
  purpose VARCHAR(32) NOT NULL,
  status VARCHAR(12) NOT NULL DEFAULT 'pending',
  deleted_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE dad_photo_asset (
  id VARCHAR(26) PRIMARY KEY,
  family_id VARCHAR(26) NOT NULL REFERENCES family(id),
  media_id VARCHAR(26) NOT NULL REFERENCES media_asset(id),
  scene VARCHAR(16) NOT NULL,
  expression VARCHAR(32),
  display_order INT NOT NULL DEFAULT 0,
  is_active BOOLEAN NOT NULL DEFAULT true,
  version INT NOT NULL DEFAULT 1,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE dad_voice_clip (
  id VARCHAR(26) PRIMARY KEY,
  family_id VARCHAR(26) NOT NULL REFERENCES family(id),
  media_id VARCHAR(26) NOT NULL REFERENCES media_asset(id),
  scene VARCHAR(24) NOT NULL,
  duration_ms INT NOT NULL,
  source VARCHAR(16) NOT NULL DEFAULT 'recorded',
  transcript TEXT,
  is_active BOOLEAN NOT NULL DEFAULT true,
  version INT NOT NULL DEFAULT 1,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE family ADD CONSTRAINT fk_family_avatar FOREIGN KEY (dad_avatar_id) REFERENCES dad_photo_asset(id);
INSERT INTO family (id, name, passphrase_hash) VALUES ('${PROD_FAMILY}', 'Prod', 'hash');
INSERT INTO media_asset (id, family_id, storage_key, media_type, byte_size, owner, purpose, status)
VALUES
  ('01PLACEHOLDERMEDIA00000001', '${PROD_FAMILY}', '${PROD_FAMILY}/placeholder-checkin', 'audio/mp4', 100, 'dad', 'DAD_VOICE_CLIP', 'ready'),
  ('01PLACEHOLDERMEDIA00000002', '${PROD_FAMILY}', '${PROD_FAMILY}/placeholder-pb', 'audio/mp4', 100, 'dad', 'DAD_VOICE_CLIP', 'ready');
INSERT INTO dad_voice_clip (id, family_id, media_id, scene, duration_ms, source, transcript, is_active, version)
VALUES
  ('01PLACEHOLDERCLIP000000001', '${PROD_FAMILY}', '01PLACEHOLDERMEDIA00000001', 'checkin', 800, 'recorded', 'placeholder-checkin', true, 1),
  ('01PLACEHOLDERCLIP000000002', '${PROD_FAMILY}', '01PLACEHOLDERMEDIA00000002', 'pb', 800, 'recorded', 'placeholder-pb', true, 1);
SQL

  psql_admin "$SCRIPT_TEST_DB" < "$WORKDIR/import-voices.sql" >/dev/null
  voice_count="$(psql_admin "$SCRIPT_TEST_DB" -Atc "SELECT COUNT(*) FROM dad_voice_clip WHERE family_id = '${PROD_FAMILY}' AND is_active = true AND version = 3")"
  checkin_count="$(psql_admin "$SCRIPT_TEST_DB" -Atc "SELECT COUNT(*) FROM dad_voice_clip WHERE family_id = '${PROD_FAMILY}' AND scene = 'checkin' AND version = 3")"
  pb_count="$(psql_admin "$SCRIPT_TEST_DB" -Atc "SELECT COUNT(*) FROM dad_voice_clip WHERE family_id = '${PROD_FAMILY}' AND scene = 'pb' AND version = 3")"
  distinct_ids="$(psql_admin "$SCRIPT_TEST_DB" -Atc "SELECT COUNT(DISTINCT id) FROM dad_voice_clip WHERE family_id = '${PROD_FAMILY}' AND version = 3")"
  placeholder_count="$(psql_admin "$SCRIPT_TEST_DB" -Atc "SELECT COUNT(*) FROM dad_voice_clip WHERE family_id = '${PROD_FAMILY}' AND version <> 3")"
  imported_ids="$(psql_admin "$SCRIPT_TEST_DB" -Atc "SELECT string_agg(id, ',' ORDER BY id) FROM dad_voice_clip WHERE family_id = '${PROD_FAMILY}' AND version = 3")"
  [[ "$voice_count" == "6" ]] || fail "first import kept ${voice_count} version=3 clips, expected 6"
  [[ "$checkin_count" == "3" ]] || fail "first import kept ${checkin_count} checkin version=3 clips, expected 3"
  [[ "$pb_count" == "3" ]] || fail "first import kept ${pb_count} pb version=3 clips, expected 3"
  [[ "$distinct_ids" == "6" ]] || fail "first import kept ${distinct_ids} distinct version=3 clip ids, expected 6"
  [[ "$placeholder_count" == "2" ]] || fail "placeholder clips were not preserved"
  [[ "$imported_ids" == "01VOICECLIP000000000000001,01VOICECLIP000000000000002,01VOICECLIP000000000000003,01VOICECLIP000000000000004,01VOICECLIP000000000000005,01VOICECLIP000000000000006" ]] \
    || fail "imported clip ids mismatch: ${imported_ids}"

  psql_admin "$SCRIPT_TEST_DB" < "$WORKDIR/import-voices.sql" >/dev/null
  voice_count="$(psql_admin "$SCRIPT_TEST_DB" -Atc "SELECT COUNT(*) FROM dad_voice_clip WHERE family_id = '${PROD_FAMILY}' AND is_active = true AND version = 3")"
  checkin_count="$(psql_admin "$SCRIPT_TEST_DB" -Atc "SELECT COUNT(*) FROM dad_voice_clip WHERE family_id = '${PROD_FAMILY}' AND scene = 'checkin' AND version = 3")"
  pb_count="$(psql_admin "$SCRIPT_TEST_DB" -Atc "SELECT COUNT(*) FROM dad_voice_clip WHERE family_id = '${PROD_FAMILY}' AND scene = 'pb' AND version = 3")"
  total_voice_rows="$(psql_admin "$SCRIPT_TEST_DB" -Atc "SELECT COUNT(*) FROM dad_voice_clip WHERE family_id = '${PROD_FAMILY}'")"
  imported_ids="$(psql_admin "$SCRIPT_TEST_DB" -Atc "SELECT string_agg(id, ',' ORDER BY id) FROM dad_voice_clip WHERE family_id = '${PROD_FAMILY}' AND version = 3")"
  [[ "$voice_count" == "6" ]] || fail "re-import kept ${voice_count} version=3 clips, expected 6"
  [[ "$checkin_count" == "3" && "$pb_count" == "3" ]] || fail "re-import scene counts checkin=${checkin_count} pb=${pb_count}"
  [[ "$total_voice_rows" == "8" ]] || fail "re-import changed total dad_voice_clip rows to ${total_voice_rows}, expected 8"
  [[ "$imported_ids" == "01VOICECLIP000000000000001,01VOICECLIP000000000000002,01VOICECLIP000000000000003,01VOICECLIP000000000000004,01VOICECLIP000000000000005,01VOICECLIP000000000000006" ]] \
    || fail "re-import clip ids mismatch: ${imported_ids}"
  psql_admin postgres -c "DROP DATABASE IF EXISTS ${SCRIPT_TEST_DB};" >/dev/null 2>&1
  pass "importing 3 checkin + 3 pb version=3 clips preserves 6 distinct rows and is idempotent"
else
  if [[ "${GITHUB_ACTIONS:-}" == "true" ]]; then
    fail "PostgreSQL is required to verify multi-clip version=3 import"
  fi
  echo "SKIP: PostgreSQL is not available for multi-clip version=3 import verification"
fi

bash "$SCRIPT_DIR/test-healthcheck.sh"
pass "daily production healthcheck script regression"

echo "All deploy/prod script regression tests passed."
