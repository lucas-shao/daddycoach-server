#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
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
: "${POSTGRES_PASSWORD:?POSTGRES_PASSWORD is required}"
: "${DADDYCOACH_FAMILY_PASSPHRASE:?DADDYCOACH_FAMILY_PASSPHRASE is required}"
: "${DADDYCOACH_MEDIA_HMAC_SECRET:?DADDYCOACH_MEDIA_HMAC_SECRET is required}"
: "${H5_DIST_DIR:?H5_DIST_DIR is required}"

if [[ ! -d "$H5_DIST_DIR" || ! -f "$H5_DIST_DIR/index.html" ]]; then
  echo "H5 dist is missing index.html: $H5_DIST_DIR" >&2
  exit 1
fi

if [[ -n "${TARGET_GIT_SHA:-}" ]]; then
  APP_GIT_SHA="$TARGET_GIT_SHA"
elif git -C "$REPO_ROOT" rev-parse HEAD >/dev/null 2>&1; then
  APP_GIT_SHA="$(git -C "$REPO_ROOT" rev-parse HEAD)"
else
  echo "TARGET_GIT_SHA is required when the production host has no git checkout." >&2
  exit 1
fi
export APP_GIT_SHA
export COMPOSE_PROJECT_NAME=daddycoach-prod
IMAGE_NAME="${DADDYCOACH_SERVER_IMAGE:-daddycoach-server:prod}"
IMAGE_ARCHIVE="${IMAGE_ARCHIVE:-/opt/daddycoach/releases/daddycoach-server-prod.tar.gz}"

# The 1 GB host never compiles. Load or reuse a prebuilt image only.
if [[ -f "$IMAGE_ARCHIVE" ]]; then
  echo "Loading prebuilt image archive $IMAGE_ARCHIVE"
  case "$IMAGE_ARCHIVE" in
    *.tar.gz|*.tgz) gzip -dc "$IMAGE_ARCHIVE" | docker load ;;
    *.tar) docker load -i "$IMAGE_ARCHIVE" ;;
    *)
      echo "Unsupported image archive: $IMAGE_ARCHIVE" >&2
      exit 1
      ;;
  esac
elif [[ -n "${DADDYCOACH_IMAGE_PULL:-}" ]]; then
  echo "Pulling prebuilt image $IMAGE_NAME"
  docker pull "$IMAGE_NAME"
fi

docker image inspect "$IMAGE_NAME" >/dev/null

echo "Starting production stack from prebuilt image $IMAGE_NAME commit $APP_GIT_SHA"
compose up -d --no-build --wait --wait-timeout 180

HEALTH_JSON="$(compose exec -T daddycoach-server wget -qO- http://127.0.0.1:8080/api/v1/health)"
printf '%s\n' "$HEALTH_JSON"
printf '%s' "$HEALTH_JSON" | grep -q '"status":"UP"'

if [[ -n "${DADDYCOACH_HEALTH_URL:-}" ]]; then
  curl -fsS "$DADDYCOACH_HEALTH_URL" >/dev/null
fi

LOADED_IMAGE_ID="$(docker image inspect "$IMAGE_NAME" --format '{{.Id}}')"
RUNNING_IMAGE_ID="$(docker inspect daddycoach-prod-server --format '{{.Image}}')"
RUNNING_SHA="$(docker inspect daddycoach-prod-server --format '{{index .Config.Labels "org.opencontainers.image.revision"}}')"
LOADED_SHA="$(docker image inspect "$IMAGE_NAME" --format '{{index .Config.Labels "org.opencontainers.image.revision"}}')"

if [[ -z "$LOADED_IMAGE_ID" || -z "$RUNNING_IMAGE_ID" ]]; then
  echo "Unable to read loaded or running image ID." >&2
  exit 1
fi
if [[ "$RUNNING_IMAGE_ID" != "$LOADED_IMAGE_ID" ]]; then
  echo "Running container image ID $RUNNING_IMAGE_ID does not match loaded image $LOADED_IMAGE_ID." >&2
  exit 1
fi
if [[ "$RUNNING_SHA" != "$APP_GIT_SHA" || "$LOADED_SHA" != "$APP_GIT_SHA" ]]; then
  echo "Running commit SHA label '$RUNNING_SHA' / loaded label '$LOADED_SHA' does not match target $APP_GIT_SHA." >&2
  exit 1
fi

H5_MARKER="$H5_DIST_DIR/${H5_VERSION_FILE:-version.json}"
if [[ -f "$H5_MARKER" ]]; then
  H5_MARKER_VALUE="$(tr -d '\n' < "$H5_MARKER")"
  echo "H5 marker: $H5_MARKER_VALUE"
  if [[ -n "${DADDYCOACH_H5_EXPECTED_VERSION:-}" && "$H5_MARKER_VALUE" != *"${DADDYCOACH_H5_EXPECTED_VERSION}"* ]]; then
    echo "H5 static bundle marker does not contain expected version ${DADDYCOACH_H5_EXPECTED_VERSION}." >&2
    exit 1
  fi
elif [[ -n "${DADDYCOACH_H5_EXPECTED_VERSION:-}" ]]; then
  echo "Expected H5 version ${DADDYCOACH_H5_EXPECTED_VERSION} but marker $H5_MARKER is missing." >&2
  exit 1
fi

echo "DaddyCoach production is up at https://${DADDYCOACH_DOMAIN:-daddycoach.me}"
echo "Verified image $RUNNING_IMAGE_ID commit $RUNNING_SHA"
