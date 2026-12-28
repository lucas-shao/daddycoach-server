# DaddyCoach production deploy

Single-host production for **AWS Lightsail $7/mo: 1 GB RAM / 2 vCPU / 40 GB SSD**, Ubuntu 24.04 LTS. The same files also work on a 1 GB EC2 instance. Images are multi-arch (`linux/amd64` and `linux/arm64`). Lightsail $7 is typically `x86_64` / `linux/amd64`. Domain: `daddycoach.me`.

This directory prepares the host, loads a **prebuilt** server image, serves the H5 `dist`, and migrates only real dad media assets. It does not deploy by itself.

## Why builds stay off the 1 GB host

Maven (`./mvnw`) and the H5 Node/Vite build need far more RAM than this box has after the OS, Docker, PostgreSQL, and the JVM are running. Compiling on the Lightsail host will OOM or freeze SSH. Build on a Mac or CI machine, then copy artifacts:

1. `bash deploy/prod/package-release.sh` builds `daddycoach-server:prod` with `docker buildx` and writes `deploy/prod/releases/daddycoach-server-prod.tar.gz`.
2. Build `daddycoach-h5` on the same off-host machine (`VITE_API_MODE=real npm run build`) and copy `dist/` to `/opt/daddycoach/h5-dist`.
3. On the 1 GB host, `deploy/prod/deploy.sh` only `docker load`s the archive, starts Compose with `--no-build`, then checks `/api/v1/health` plus the running image ID and `org.opencontainers.image.revision` label.

`deploy/prod/Dockerfile.runtime` can wrap an already built `app.jar` if CI produced the jar separately (`RUNTIME_ONLY=1`).

## Pre-deployment checklist

1. Create the Lightsail instance (Ubuntu 24.04 LTS, 1 GB / 2 vCPU) or an equivalent EC2 host. Prefer `amd64` unless the plan is ARM.
2. Point DNS `A` records for `daddycoach.me` and `www.daddycoach.me` at the instance public IP.
3. Open only ports **22, 80, 443**:
   - **Lightsail**: instance Networking → IPv4 firewall. Allow SSH 22, HTTP 80, HTTPS 443. Remove unused rules.
   - **EC2**: security group inbound TCP 22, 80, 443 only. No 5432 or 8080.
4. Create a non-root deploy user if needed (`ubuntu` is fine) and SSH in as that user.
5. Copy this repo (or at least `deploy/prod/`) onto the host.
6. Run host init as root:

```bash
sudo DEPLOY_USER=ubuntu bash deploy/prod/init-host.sh
```

This idempotently creates 2 GB `/swapfile` (`chmod 600`, `mkswap`, `swapon`, `/etc/fstab`), sets `vm.swappiness=10`, installs Docker Engine + Compose plugin, and adds the deploy user to the `docker` group. Re-login after the first run.

7. Generate secrets:

```bash
bash deploy/prod/init-env.sh
```

`.env.prod` is written `chmod 600` and owned by the deploy user. Store `DADDYCOACH_FAMILY_PASSPHRASE`.

8. Upload the prebuilt image archive to `/opt/daddycoach/releases/daddycoach-server-prod.tar.gz` and set `TARGET_GIT_SHA` in `.env.prod` to the commit that was built.
9. Upload the H5 production `dist` to `/opt/daddycoach/h5-dist` (`index.html` required). Optional marker: `version.json`.
10. Start the stack as the non-root deploy user:

```bash
bash deploy/prod/deploy.sh
```

`deploy.sh` refuses root, refuses unreadable/root-owned `.env.prod`, never runs Maven/Node, and fails before the health check if image load or container startup fails.

## Memory plan for 1 GB RAM

| Process | Limit | Notes |
|---|---|---|
| PostgreSQL 16 | 256 MB | `shared_buffers=128MB`, `work_mem=4MB`, `maintenance_work_mem=32MB`, `max_connections=30`, `effective_cache_size=256MB` |
| daddycoach-server | 576 MB | `-Xms128m -Xmx384m -XX:MaxMetaspaceSize=160m -XX:+UseSerialGC` |
| Caddy | 128 MB | TLS + reverse proxy + static files |
| Host swap | 2 GB | `vm.swappiness=10` |

PostgreSQL and the Spring Boot app publish **no host ports**. Caddy publishes `80` and `443`, terminates Let's Encrypt HTTPS, reverse-proxies `/api/` to `daddycoach-server:8080`, and serves the H5 SPA.

## Daily database backup

```bash
bash deploy/prod/backup-db.sh
```

Dumps are custom-format `pg_dump -Fc` files under `BACKUP_DIR`, timestamped in `Asia/Shanghai`. Older dumps are pruned only after a successful non-empty dump. Retention is 14 days.

Cron (deploy user):

```cron
15 3 * * * /bin/bash /opt/daddycoach/daddycoach-server/deploy/prod/backup-db.sh >> /opt/daddycoach/backups/backup.log 2>&1
```

systemd timer alternative: a oneshot service that runs the same script, plus a timer with `OnCalendar=*-*-* 03:15:00` and `Timezone=Asia/Shanghai`.

Restore verification:

```bash
# List dump contents
docker exec -i daddycoach-prod-postgres pg_restore -l < /opt/daddycoach/backups/daddycoach-YYYYMMDD-HHMMSS.dump

# Restore into a scratch database, then compare row counts
docker exec daddycoach-prod-postgres createdb -U daddycoach daddycoach_restore_check
docker exec -i daddycoach-prod-postgres pg_restore -U daddycoach -d daddycoach_restore_check < /opt/daddycoach/backups/daddycoach-YYYYMMDD-HHMMSS.dump
```

Do not restore over the live database unless you are intentionally rolling back.

## Local Mac → production asset migration

Production starts **clean**. Do not copy test `daily_check_in`, `activity_record`, `weekly_plan`, `weekly_plan_item`, or `dad_note` rows.

Migrate only:

- 6 active BGM-mixed dad encouragement voices: `dad_voice_clip.version = 3`, plus linked `media_asset` rows and `.m4a` files
- 8 active comic dad photos: 1 `avatar` + 7 `pb_celebration`, plus linked `media_asset` rows and `.png` files

The importer maps those rows onto the **production** `family_id` created at first boot. Placeholder `dad_voice_clip` slots (`version <> 3`) are left in place.

On the Mac, with local Compose running:

```bash
bash deploy/prod/migrate-from-local.sh --export --out ./daddycoach-assets-export
```

Copy the bundle to the host, then:

```bash
bash deploy/prod/migrate-from-local.sh --import --bundle ./daddycoach-assets-export --dry-run
bash deploy/prod/migrate-from-local.sh --import --bundle ./daddycoach-assets-export
```

Import takes a pre-import `pg_dump`, rewrites `family_id` / `storage_key`, checks row counts and media SHA-256, then checks HTTP 200 and Range 206 playback. `--mode=full` is refused.

## Rollback

1. Keep the previous image archive and H5 `dist`.
2. `docker load` the previous archive, restore the matching H5 files, set `TARGET_GIT_SHA` to that commit, rerun `deploy.sh`.
3. If a bad asset import landed, restore the pre-import dump into PostgreSQL and copy the previous media volume snapshot if needed.
4. Confirm `/api/v1/health` and the running container image ID / git SHA label.

## Production healthcheck

GitHub Actions runs `deploy/prod/healthcheck.sh` hourly during waking hours 08:17–23:17 UTC+8 (`cron: '17 0-15 * * *'` UTC) and on `workflow_dispatch`. The schedule stays quiet 00:00–07:59 UTC+8. The script checks:

- `https://daddycoach.me/` returns HTTP 200 with a non-empty body that is not a 502/503 error page, within 10 seconds; slower than 5 seconds is an anomaly
- `https://www.daddycoach.me/` returns HTTP 301 without following redirects, and `Location` is `https://daddycoach.me` or `https://daddycoach.me/`
- `https://daddycoach.me/api/v1/health` returns HTTP 200 and JSON `code == "OK"`, `data.status == "UP"`, `data.db == "UP"`; slower than 5 seconds is an anomaly
- TLS certificate on `daddycoach.me:443` is currently valid and expires in at least 15 days (`openssl s_client` + `openssl x509`)

Healthy runs exit 0 and do **not** call the alert webhook. Any anomaly is collected into one JSON payload and POSTed only when `ALERT_WEBHOOK_URL` and `ALERT_WEBHOOK_SECRET` are set. Configure those two GitHub Actions secrets before relying on alerts. The workflow never prints secret values. An anomaly still fails the workflow after a successful webhook delivery.

Override URLs and thresholds with `HEALTHCHECK_*` variables for local tests. Do not point regression tests at the production webhook.

## Script tests

```bash
bash deploy/prod/test-scripts.sh
bash deploy/prod/test-healthcheck.sh
bash deploy/local/test-scripts.sh
docker compose -f deploy/prod/docker-compose.yml --env-file deploy/prod/.env.example config
```

## Verification boundary

These scripts can be syntax-checked and unit-tested without a Lightsail host. A green local/CI script test does **not** mean the 1 GB instance, Let’s Encrypt, or a real `docker load` + container switch has been exercised. Record that separately after an actual host deploy.
