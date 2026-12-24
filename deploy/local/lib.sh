# Shared helpers for deploy/local scripts. Safe .env parsing without source/eval.

require_readable_env() {
  local env_file="$1"
  if [[ ! -e "$env_file" ]]; then
    echo "Missing env file: $env_file" >&2
    return 1
  fi
  if [[ ! -f "$env_file" || ! -r "$env_file" ]]; then
    echo "Env file is not readable: $env_file" >&2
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
  docker compose "$@"
}
