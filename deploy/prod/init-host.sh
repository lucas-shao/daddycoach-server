#!/usr/bin/env bash
set -euo pipefail

# Idempotent host bootstrap for AWS Lightsail 1 GB RAM / 2 vCPU, Ubuntu 24.04 LTS.
# Run as root or with sudo. Creates 2 GB swap, installs Docker, and grants the deploy user.

if [[ "$(id -u)" -ne 0 ]]; then
  echo "Run init-host.sh as root or via sudo." >&2
  exit 1
fi

DEPLOY_USER="${DEPLOY_USER:-${SUDO_USER:-ubuntu}}"
SWAPFILE="${SWAPFILE:-/swapfile}"
SWAP_SIZE_GB="${SWAP_SIZE_GB:-2}"

if [[ "$DEPLOY_USER" == "root" ]]; then
  echo "DEPLOY_USER must be a non-root account." >&2
  exit 1
fi
if ! id "$DEPLOY_USER" >/dev/null 2>&1; then
  echo "Deploy user does not exist: $DEPLOY_USER" >&2
  exit 1
fi

if [[ ! -f "$SWAPFILE" ]]; then
  fallocate -l "${SWAP_SIZE_GB}G" "$SWAPFILE"
fi
chmod 600 "$SWAPFILE"
if ! swapon --show=NAME --noheadings | grep -qx "$SWAPFILE"; then
  mkswap "$SWAPFILE"
  swapon "$SWAPFILE"
fi
if ! grep -qE "^${SWAPFILE}[[:space:]]" /etc/fstab; then
  printf '%s none swap sw 0 0\n' "$SWAPFILE" >> /etc/fstab
fi

install -d -m 755 /etc/sysctl.d
cat > /etc/sysctl.d/99-daddycoach-swap.conf <<'EOF'
vm.swappiness=10
EOF
sysctl -p /etc/sysctl.d/99-daddycoach-swap.conf >/dev/null

export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y --no-install-recommends ca-certificates curl gnupg docker.io docker-compose-v2
systemctl enable --now docker

if ! getent group docker >/dev/null; then
  groupadd docker
fi
if ! id -nG "$DEPLOY_USER" | tr ' ' '\n' | grep -qx docker; then
  usermod -aG docker "$DEPLOY_USER"
fi

install -d -o "$DEPLOY_USER" -g "$DEPLOY_USER" -m 755 /opt/daddycoach
install -d -o "$DEPLOY_USER" -g "$DEPLOY_USER" -m 755 /opt/daddycoach/h5-dist
install -d -o "$DEPLOY_USER" -g "$DEPLOY_USER" -m 700 /opt/daddycoach/backups
install -d -o "$DEPLOY_USER" -g "$DEPLOY_USER" -m 755 /opt/daddycoach/releases

docker --version
docker compose version
swapon --show
sysctl vm.swappiness
echo "Host init complete. Re-login as $DEPLOY_USER so docker group membership takes effect."
echo "Do not run Maven or Node builds on this 1 GB host."
