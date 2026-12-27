# Shared helpers for deploy/prod scripts. Safe .env parsing without source/eval.

require_readable_env() {
  local env_file="$1"
  if [[ ! -e "$env_file" ]]; then
    echo "Missing env file: $env_file" >&2
    return 1
  fi
  if [[ ! -f "$env_file" ]]; then
    echo "Env file is not a regular file: $env_file" >&2
    return 1
  fi
  if [[ ! -r "$env_file" ]]; then
    local owner mode
    owner="$(stat -c '%U:%G' "$env_file" 2>/dev/null || stat -f '%Su:%Sg' "$env_file")"
    mode="$(stat -c '%a' "$env_file" 2>/dev/null || stat -f '%OLp' "$env_file")"
    echo "Env file is not readable by $(id -un): $env_file (owner=$owner mode=$mode)" >&2
    if [[ "$owner" == root:* || "$owner" == root ]]; then
      echo "Detected root-owned env file that the non-root deploy user cannot read." >&2
    fi
    return 1
  fi
}

require_non_root() {
  if [[ "$(id -u)" -eq 0 ]]; then
    echo "Run production scripts as the non-root deploy user, not root." >&2
    return 1
  fi
}

enforce_env_permissions() {
  local env_file="$1"
  local owner mode
  owner="$(stat -c '%U' "$env_file" 2>/dev/null || stat -f '%Su' "$env_file")"
  mode="$(stat -c '%a' "$env_file" 2>/dev/null || stat -f '%OLp' "$env_file")"
  if [[ "$owner" != "$(id -un)" ]]; then
    echo "Env file must be owned by the deploy user $(id -un): $env_file (owner=$owner)" >&2
    return 1
  fi
  if [[ "$mode" != "600" ]]; then
    echo "Enforcing chmod 600 on $env_file (was $mode)" >&2
    chmod 600 "$env_file"
  fi
}

require_docker_access() {
  if ! command -v docker >/dev/null 2>&1; then
    echo "Docker CLI is not installed or not on PATH." >&2
    return 1
  fi
  if ! docker info >/dev/null 2>&1; then
    echo "Cannot access the Docker daemon as $(id -un). Add the deploy user to the docker group and re-login." >&2
    return 1
  fi
  if ! docker compose version >/dev/null 2>&1; then
    echo "Docker Compose plugin is required." >&2
    return 1
  fi
}

# Parse KEY=VALUE line-by-line. Values are never shell-expanded.
load_env_file() {
  local env_file="$1"
  local line key value
  while IFS= read -r line || [[ -n "$line" ]]; do
    line="${line%$'\r'}"
    if [[ -z "${line//[[:space:]]/}" ]]; then
      continue
    fi
    if [[ "$line" =~ ^[[:space:]]*# ]]; then
      continue
    fi
    if [[ "$line" != *=* ]]; then
      echo "Invalid env line (expected KEY=VALUE): $line" >&2
      return 1
    fi
    key="${line%%=*}"
    value="${line#*=}"
    key="${key#"${key%%[![:space:]]*}"}"
    key="${key%"${key##*[![:space:]]}"}"
    if [[ ! "$key" =~ ^[A-Za-z_][A-Za-z0-9_]*$ ]]; then
      echo "Invalid env key: $key" >&2
      return 1
    fi
    if [[ "$value" =~ ^\".*\"$ ]]; then
      value="${value:1:${#value}-2}"
    elif [[ "$value" =~ ^\'.*\'$ ]]; then
      value="${value:1:${#value}-2}"
    fi
    printf -v "$key" '%s' "$value"
    export "$key"
  done < "$env_file"
}

compose() {
  docker compose --env-file "$ENV_FILE" -f "$SCRIPT_DIR/docker-compose.yml" "$@"
}

sha256_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}

shanghai_now() {
  TZ=Asia/Shanghai date +%Y%m%d-%H%M%S
}
