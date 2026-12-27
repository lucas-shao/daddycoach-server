# daddycoach-server

DaddyCoach 家庭后端（Spring Boot 3 / Java 21 / PostgreSQL / Flyway）。

契约见 [`docs/api-contract-v1.md`](docs/api-contract-v1.md)。

## 本地运行

需要 Java 21、Maven Wrapper 与 PostgreSQL。

```bash
export DADDYCOACH_DB_URL=jdbc:postgresql://localhost:5432/daddycoach
export DADDYCOACH_DB_USER=daddycoach
export DADDYCOACH_DB_PASSWORD=daddycoach
export DADDYCOACH_FAMILY_PASSPHRASE='replace-with-family-passphrase'
export DADDYCOACH_MEDIA_HMAC_SECRET='replace-with-long-random-secret'
./mvnw spring-boot:run
```

测试：

```bash
./mvnw -B clean test
```

测试默认连接 `jdbc:postgresql://localhost:5432/daddycoach_test`，使用真实 PostgreSQL 跑 Flyway。CI 通过 GitHub Actions 服务容器提供同一引擎。本阶段未使用 Testcontainers（环境无 Docker）。

本地一键编排（PostgreSQL 16 + 服务，默认 Mock AI）：

```bash
cp deploy/local/.env.example deploy/local/.env
# 编辑口令与媒体密钥后：
bash deploy/local/up.sh
# 需要演示数据时，把 DADDYCOACH_SEED_ENABLED=true 后重启，再执行：
bash deploy/local/seed.sh
bash deploy/local/down.sh
```

脚本回归：`bash deploy/local/test-scripts.sh`。生产部署准备见 [`deploy/prod/README.md`](deploy/prod/README.md)，脚本回归：`bash deploy/prod/test-scripts.sh`。

合并后清理问候/日报缓存中的旧学科措辞：重启服务以应用 Flyway V12，或在暂停写入后执行 `DADDYCOACH_R4_P2_CLEANUP_CONFIRM=yes bash deploy/local/r4-p2-cache-cleanup.sh`。只读复核：`bash deploy/local/r4-p2-cache-verify.sh`。

新增「英语」「阅读」普通打卡项后，重启服务以应用 Flyway V13。只读复核：`bash deploy/local/v13-english-reading-verify.sh`。维护重算仅针对上海今日及之后已有计划的日期，例如 `2026-12-26` 与 `2026-12-27`，不要重算 `2026-12-25`。

## 主要环境变量

| 变量 | 说明 |
|---|---|
| `DADDYCOACH_DB_URL` / `DADDYCOACH_DB_USER` / `DADDYCOACH_DB_PASSWORD` | PostgreSQL |
| `DADDYCOACH_FAMILY_PASSPHRASE` | 首次启动写入家庭口令哈希 |
| `DADDYCOACH_CHILD_NICKNAME` | 初始昵称，默认「小朋友」 |
| `DADDYCOACH_MEDIA_DIR` | 私密媒体目录 |
| `DADDYCOACH_MEDIA_HMAC_SECRET` | 播放签名密钥 |
| `DADDYCOACH_AI_ADAPTER` | `codex` 或 `mock` |
| `DADDYCOACH_FFMPEG_PATH` / `DADDYCOACH_FFPROBE_PATH` | WebM/OGG 转码与时长探测，默认 `ffmpeg` / `ffprobe` |
| `DADDYCOACH_COOKIE_SECURE` | 生产默认 `true` |
