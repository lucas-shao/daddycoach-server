#!/usr/bin/env bash
set -euo pipefail

# Off-host release builder. Run on a Mac or CI machine, never on the 1 GB Lightsail host.
# Produces a gzipped docker save archive tagged with the current git SHA.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"

if [[ "${DADDYCOACH_ALLOW_ON_HOST_BUILD:-}" == "1" ]]; then
  echo "DADDYCOACH_ALLOW_ON_HOST_BUILD is ignored. Builds stay off the 1 GB production host." >&2
fi

TARGET_PLATFORM="${TARGET_PLATFORM:-linux/amd64}"
IMAGE_NAME="${DADDYCOACH_SERVER_IMAGE:-daddycoach-server:prod}"
OUT_DIR="${OUT_DIR:-$REPO_ROOT/deploy/prod/releases}"
RUNTIME_ONLY="${RUNTIME_ONLY:-0}"

case "$TARGET_PLATFORM" in
  linux/amd64|linux/arm64) ;;
  *)
    echo "TARGET_PLATFORM must be linux/amd64 or linux/arm64, got: $TARGET_PLATFORM" >&2
    exit 1
    ;;
esac

if ! command -v docker >/dev/null 2>&1; then
  echo "Docker is required on the build machine." >&2
  exit 1
fi
if ! docker info >/dev/null 2>&1; then
  echo "Cannot access the Docker daemon on the build machine." >&2
  exit 1
fi

APP_GIT_SHA="$(git -C "$REPO_ROOT" rev-parse HEAD)"
APP_BUILD_TIME="$(TZ=Asia/Shanghai date -Iseconds)"
mkdir -p "$OUT_DIR"
ARCHIVE="$OUT_DIR/daddycoach-server-prod.tar.gz"
META="$OUT_DIR/daddycoach-server-prod.meta"

if [[ "$RUNTIME_ONLY" == "1" ]]; then
  JAR_PATH="${JAR_PATH:-$REPO_ROOT/target/daddycoach-server-0.1.0-SNAPSHOT.jar}"
  if [[ ! -f "$JAR_PATH" ]]; then
    echo "RUNTIME_ONLY=1 requires a prebuilt jar at $JAR_PATH" >&2
    exit 1
  fi
  STAGE="$(mktemp -d)"
  cleanup() { rm -rf "$STAGE"; }
  trap cleanup EXIT
  cp "$JAR_PATH" "$STAGE/app.jar"
  docker buildx build \
    --platform "$TARGET_PLATFORM" \
    --build-arg "APP_GIT_SHA=$APP_GIT_SHA" \
    --build-arg "APP_BUILD_TIME=$APP_BUILD_TIME" \
    -t "$IMAGE_NAME" \
    -f "$SCRIPT_DIR/Dockerfile.runtime" \
    --load \
    "$STAGE"
else
  docker buildx build \
    --platform "$TARGET_PLATFORM" \
    --build-arg "APP_GIT_SHA=$APP_GIT_SHA" \
    --build-arg "APP_BUILD_TIME=$APP_BUILD_TIME" \
    -t "$IMAGE_NAME" \
    -f "$REPO_ROOT/Dockerfile" \
    --load \
    "$REPO_ROOT"
fi

IMAGE_ID="$(docker image inspect "$IMAGE_NAME" --format '{{.Id}}')"
IMAGE_SHA="$(docker image inspect "$IMAGE_NAME" --format '{{index .Config.Labels "org.opencontainers.image.revision"}}')"
if [[ "$IMAGE_SHA" != "$APP_GIT_SHA" ]]; then
  echo "Built image SHA label $IMAGE_SHA does not match $APP_GIT_SHA" >&2
  exit 1
fi

docker save "$IMAGE_NAME" | gzip -c > "$ARCHIVE"
if [[ ! -s "$ARCHIVE" ]]; then
  echo "Release archive is empty: $ARCHIVE" >&2
  exit 1
fi

cat > "$META" <<EOF
APP_GIT_SHA=$APP_GIT_SHA
IMAGE_NAME=$IMAGE_NAME
IMAGE_ID=$IMAGE_ID
TARGET_PLATFORM=$TARGET_PLATFORM
ARCHIVE=$ARCHIVE
EOF

echo "Wrote $ARCHIVE"
echo "Image $IMAGE_NAME id=$IMAGE_ID sha=$APP_GIT_SHA platform=$TARGET_PLATFORM"
echo "Copy the archive to the Lightsail host, then run deploy/prod/deploy.sh there."
echo "Also upload the prebuilt daddycoach-h5 dist/ to H5_DIST_DIR. Do not run npm/vite on the 1 GB host."
