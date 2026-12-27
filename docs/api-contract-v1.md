# DaddyCoach 数据库 Schema 与 REST API 契约 v1.0

| 项 | 内容 |
|---|---|
| 版本 | v1.0（阶段 0 契约草案，供 H5 / iOS / 后端并行开发） |
| 日期 | 2026-12-24（UTC+8） |
| 依据 | `prd-v1.3-final.md`（研发定稿，2026-12-24 22:54 UTC+8）、`ui-v1.0/ui-spec-v1.0.md`、`ui-v1.0/entries/entries-spec.md`、`h5-tech-design-v1.md`（截至 22:59 UTC+8 版本）、`ios-tech-plan-v1.md` §1.3 六项定稿边界 |
| 服务端 | `lucas-shao/daddycoach-server`（Spring Boot + PostgreSQL + Flyway + 私密媒体存储 + CodexAIAdapter） |
| 客户端 | 原生 iPad App（SwiftUI）、爸爸手机 H5（Vite + React） |
| Base URL | `https://daddycoach.me/api/v1` |

> 规则：所有实体、字段、枚举、路径以 PRD v1.3-final 第 4 章为准。PRD 未定义、但实现必需的技术字段（如主键类型、幂等表、媒体用途枚举）在文中标注「**技术补充**」；PRD 与 UI / H5 方案之间的歧义集中在第 9 章，并给出推荐默认值。

---

## 0. v1.3-final 六项定稿边界（必须落实）

| # | 边界 | 契约落点 |
|---|---|---|
| B1 | 爸爸留言：iPad 首页与成长日历**默认隐藏自动转写**，仅部署 Whisper 且后端返回非空 `transcript` 时展示 | `GET /dad-notes/{date}`、`GET /home`、`GET /check-ins/{date}` 返回 `transcriptAvailable: boolean`；`transcript` 仅在「已部署 Whisper 且当前有效录音转写成功且非空白」时为非空字符串，否则字段省略或为 `null`。客户端在字段缺失、`null`、空串或仅空白时都**不渲染**转写区。`GET /reports/{date}` 附 `dadNoteTranscriptionAvailable`。MVP 默认不部署 Whisper（Q13/Q17） |
| B2 | 数学「语音问问」：iPad 端侧 `SFSpeechRecognizer` 识别，女儿确认后**按文本提交**，不上传原声 | `POST /math/sessions/{id}/turns` 请求体增加可选 `source: "text" \| "voice_on_device"`；后端只接收文本，不接收音频，按普通文本追问调用 `CodexAIAdapter` |
| B3 | 辅导中途换题：第 2 步及以上且未完成时换题需确认，**原题进度保留** | `MathSession.status` 增加 `IN_PROGRESS`；`POST /math/sessions` 支持 `replacesSessionId` + `switchConfirmed`；原题保存 `stage`、`completedSteps`、作答，不计完成或答错；新题独立会话；M01「继续上次」可恢复 `IN_PROGRESS` 会话 |
| B4 | 未完成说明成功文案统一为「谢谢你告诉爸爸，今天辛苦啦，先休息一下吧」 | `POST /incomplete-reasons` 成功响应返回 `successMessage`（固定为该文案），客户端也可本地内置同文案 |
| B5 | 家庭配置可配置：女儿昵称、爸爸头像与大头照、鼓励语音彩蛋 | `GET /family/bootstrap` 返回家庭配置；新增 `PATCH /family/settings`（设备 + 家长验证后）；`Family` 增加 `dadAvatarId?`、`dadPhotoIds`、`encouragementClipIdsByScene`；客户端不得硬编码「小满」或占位头像 |
| B6 | Codex 部署（Q15 已拍板）：Codex 订阅登录态**先按服务端方案验证，后续部署到 daddycoach.me 服务器** | 第 8 章 `CodexAIAdapter` 以服务端同机非交互调用 `codex exec` 为实现；iPad / H5 不接触 Codex 凭证、CLI 或登录恢复，只处理等待与降级；H5 通过 `aiService.status` 显示「需重新登录 / 订阅限额」提醒 |

---

## 1. 全局约定

### 1.1 传输与格式

- 全部 HTTPS；JSON 使用 UTF-8，字段名 `camelCase`。
- 业务日期 `businessDate`：`YYYY-MM-DD`，按 Asia/Shanghai 计算；`weekStart` 为自然周周一；月份参数 `month=YYYY-MM`。
- 时间：ISO 8601 且带 `+08:00` 偏移，例 `2026-12-23T19:46:00+08:00`。
- 业务 ID（**技术补充**）：字符串，建议 ULID（26 字符，时间有序），由服务端生成；客户端幂等键 `clientRequestId` 由客户端生成 UUID。
- 所有业务日期由后端按 UTC+8 校验，不直接信任客户端日期。
- 客户端不得提交 `isPB`、`mastered`、`checkedIn` 作为权威结果。

### 1.2 请求头

| 头 | 适用 | 说明 |
|---|---|---|
| `Authorization: Bearer <deviceToken>` | iPad | 设备凭证，存 Keychain |
| `Cookie: DC_SESSION=...` | H5 | 爸爸会话，`Secure; HttpOnly; SameSite=Lax`（**技术补充**：SameSite 值） |
| `X-CSRF-Token` | H5 所有写请求（含登录） | 会话绑定的 CSRF token，同时校验 `Origin` |
| `Idempotency-Key` | 所有写操作（POST/PUT/PATCH/DELETE） | 即 PRD 的 `clientRequestId`。H5 方案中称 `X-Client-Request-Id`，**统一用 `Idempotency-Key`**，两者后端都接受（兼容） |
| `X-Parent-Verification` | `PATCH /family/settings` | 家长验证后签发的短效令牌（见 2.4） |
| `X-Request-Id` | 可选 | 客户端链路追踪；缺省由服务端生成并在响应头回传 |

### 1.3 统一响应信封

成功：

```json
{
  "code": "OK",
  "message": "ok",
  "data": { },
  "requestId": "01JH5Z3K8Q7X2M9V4T6B1C0D3E"
}
```

失败：

```json
{
  "code": "VERSION_CONFLICT",
  "message": "内容已更新，请刷新后重试",
  "data": { "currentVersion": 4 },
  "requestId": "01JH5Z3K8Q7X2M9V4T6B1C0D3E",
  "errors": [ { "field": "version", "reason": "expected 3, current 4" } ]
}
```

- HTTP 状态码表达类别，`code` 为稳定的业务字符串码；`message` 可直接展示的温和中文（不含题目、说明原文）。
- `202 Accepted` 也使用同一信封，`data = { "jobId": "...", "status": "queued", "pollAfterMs": 1000 }`。
- 响应头：`X-Request-Id`；默认所有 API 与媒体响应 `Cache-Control: private, no-store`。不可变爸爸素材（`DAD_PHOTO`、`DAD_VOICE_CLIP`）的内容响应改为 `Cache-Control: private, max-age=86400` 并返回强 `ETag`，`If-None-Match` 命中时 `304`。H5 页面另加 `X-Robots-Tag: noindex, nofollow`、`Referrer-Policy: no-referrer`。

### 1.4 错误码表

| HTTP | `code` | 含义 / 客户端处理 |
|---|---|---|
| 400 | `BAD_REQUEST` | 参数格式错误 |
| 400 | `IDEMPOTENCY_KEY_REQUIRED` | 写操作缺少幂等键 |
| 401 | `UNAUTHENTICATED` | 未登录或会话过期，H5 回登录页 |
| 401 | `DEVICE_TOKEN_INVALID` | 设备凭证无效 |
| 403 | `FORBIDDEN` | 角色不允许（如设备调用爸爸专属接口） |
| 403 | `DEVICE_REVOKED` | 设备已撤销，iPad 清理本地家庭数据 |
| 403 | `CSRF_INVALID` | H5 写请求 CSRF 校验失败 |
| 403 | `PARENT_VERIFICATION_REQUIRED` | 需先完成家长验证 |
| 403 | `MEDIA_NOT_ACCESSIBLE` | 媒体用途、角色、目标日、撤回或过期不允许 |
| 404 | `NOT_FOUND` | 记录不存在或已删除，刷新列表 |
| 404 | `FEATURE_DISABLED` | 学习功能默认关闭，旧数学/英文/识题/挑战/学习详情接口不可用 |
| 409 | `VERSION_CONFLICT` | 版本冲突，`data.currentVersion` 返回当前版本，`data.serverBusinessDate` 返回服务端业务日，`data.current` 返回当前资源快照（留言冲突时供并列核对） |
| 409 | `IDEMPOTENCY_CONFLICT` | 同一幂等键携带不同业务内容 |
| 409 | `STATE_CONFLICT` | 学习阶段、换取次数、锁定状态等业务冲突；活动项目同名、已有记录时改记录方式/单位、PATCH 停用未确认移除未来安排 |
| 409 | `DATE_ROLLED_OVER` | 跨日：留言目标日晚于明天、历史日期尝试写入新音频、删除/上传音频的目标日不是今天或明天，或昨日说明不可改 |
| 409 | `SCOPE_CHANGED` | 提交说明时未完成范围因并发完成或换取变化 |
| 409 | `DEVICE_ALREADY_BOUND` | 已有一台有效学习设备 |
| 410 | `MEDIA_EXPIRED` | 媒体已到期清理 |
| 413 | `PAYLOAD_TOO_LARGE` | 上传超过大小上限 |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | 文件实际格式不在白名单 |
| 422 | `VALIDATION_FAILED` | 字段校验失败，见 `errors` |
| 422 | `OUTLIER_CONFIRM_REQUIRED` | 成绩超过软阈值或 PB 3 倍，需二次确认，`data.confirmToken` |
| 422 | `TIME_ANOMALY_CONFIRM_REQUIRED` | 离线活动记录完成时间存在偏差，需端云二次确认，`data.confirmToken` |
| 422 | `VALUE_EXCEEDS_HARD_LIMIT` | 超过硬上限（分钟 1,440 / 次数 99,999） |
| 422 | `QUESTION_INCOMPLETE` | 题意不完整 |
| 422 | `AUDIO_INVALID` | 录音无效（过短、无法解码、超时长） |
| 422 | `NOTE_EMPTY` / `NOTE_TOO_LONG` | 留言文字与录音皆空 / 文字超过 120 字 |
| 429 | `RATE_LIMITED` | 请求过于频繁，响应头 `Retry-After` |
| 500 | `INTERNAL_ERROR` | 服务异常 |
| 503 | `SERVICE_UNAVAILABLE` | 暂不可用 |

AI 失败**不作为 HTTP 错误**抛给学习流程：同步降级返回 200 + `ai.status = "degraded"`；异步任务在 `GET /jobs/{id}` 中以 `status = failed | timeout` + `failureReason` 表达（见第 8 章）。

### 1.5 幂等

- 所有写操作必须携带 `Idempotency-Key`。
- 同一主体 + 同一键 + 同一请求内容（方法 + 路径 + 规范化 body 的哈希）重试：返回首次结果（含首次 HTTP 状态）。
- 同一键 + 不同内容：`409 IDEMPOTENCY_CONFLICT`。
- 幂等记录保留 48 小时（**技术补充**），覆盖跨日重试「已受理请求返回原结果」的要求。
- 超时后主动重试 AI 任务使用新幂等键，并在 body 中带 `retryOfJobId` 关联原任务。

### 1.6 乐观锁

周计划、今日选择、未完成说明、活动更正、留言编辑、家庭配置携带当前 `version`。不匹配返回 `409 VERSION_CONFLICT`。

### 1.7 分页（**技术补充**）

列表接口支持游标分页：`?limit=20&cursor=<opaque>`，`limit` 默认 20、最大 100。响应：

```json
{ "items": [ ], "nextCursor": "eyJ..." }
```

`nextCursor` 为 `null` 表示没有更多。活动历史、错题本默认时间范围「最近 30 天」，用 `from` / `to` 指定。

---

## 2. 鉴权与安全

### 2.1 主体

| 主体 | 凭证 | 获取方式 |
|---|---|---|
| 爸爸（H5） | 会话 Cookie `DC_SESSION` | `POST /auth/login` 家庭口令 |
| 设备（iPad） | `Authorization: Bearer` 设备令牌 | `POST /devices/bind` 配对码换取，存 Keychain |
| 配对 | 一次性配对码 | 爸爸创建，10 分钟有效、单次使用 |
| 公开受限 | 无 | 仅 `GET /auth/csrf`、`POST /auth/login`，限频 + 防枚举 |

- 家庭口令使用 Argon2id 存储哈希（**技术补充**算法），禁止明文。
- 设备令牌服务端只存摘要（`tokenDigest`）；撤销设备后下一次请求返回 `403 DEVICE_REVOKED`。
- 仅允许一台有效学习 iPad；换机前由爸爸撤销旧设备。
- 后端根据当前有效凭证确定 `familyId` / `childId`，不接受客户端传入的家庭/孩子 ID。

### 2.2 H5 与 iOS 的统一做法

- **H5**：同源调用，`credentials: 'include'`。登录前 `GET /auth/csrf` 取匿名 CSRF token；登录成功后轮换；所有写请求带 `X-CSRF-Token` 并校验 `Origin`。前端不读 Cookie，不在 localStorage 存凭证。
- **iPad**：Bearer 令牌，不使用 Cookie，因此**不需要 CSRF**。
- 服务端按请求中出现的凭证类型判定主体；同时出现时以 Bearer 优先（**技术补充**）。

### 2.3 限频（**技术补充**默认值）

| 接口 | 限制 |
|---|---|
| `POST /auth/login` | 每 IP 每 15 分钟 5 次失败后锁定 15 分钟，失败统一提示「口令无效，请重试」 |
| `POST /devices/bind` | 每 IP 每 15 分钟 10 次 |
| `POST /family/parent-verification` | 每设备每 15 分钟 5 次 |
| 其他 | 每主体每分钟 120 次 |

### 2.4 家长验证（iPad「设置 → 家庭管理」）

PRD 要求「家长验证」，未定义方式。**推荐默认**：爸爸在 iPad 上输入家庭口令，`POST /family/parent-verification` 返回 10 分钟有效的 `parentVerificationToken`，后续 `PATCH /family/settings` 通过 `X-Parent-Verification` 携带。

### 2.5 私密媒体访问

- 存储：服务器本地私密目录或私有桶，**禁止公开访问**，不经静态直出。
- 访问方式二选一（客户端都支持）：
  1. `POST /media/{id}/playback` 返回短效签名地址 `url`。过期时间按 **1 小时**时间桶量化，同一主体对同一媒体在同一时间桶内重复调用返回完全相同的 `ticket` 与 `url`，剩余有效期为 1–2 小时；
  2. `GET /media/{id}/content?ticket=<ticket>` 鉴权流式读取（支持 HTTP Range，便于音频拖动）。签名地址即指向该端点。
- 签名票据绑定 `mediaId`、主体、过期时间；每次取流**再次**校验家庭、角色、用途、目标日、撤回与过期状态，因此撤回/删除/替换后旧地址立即失效。
- 签名地址只留内存，不进路由、持久缓存、日志和埋点。
- 设备读取未完成说明原声：仅限本人当天、确认前的回听不适用（回听在端侧本地完成）；已确认说明的原声仅爸爸可读。
- 爸爸留言：临时录音与未来留言仅爸爸可读；设备只能读取目标日为今天或历史的有效留言。

### 2.6 上传限制（**技术补充**默认值，PRD 仅规定 P1 素材 ≤10 MB）

| 用途 `purpose` | 允许实际格式 | 大小上限 | 时长上限 | 服务端处理 |
|---|---|---|---|---|
| `RECOGNITION_CROP` 圈选裁图 | JPEG、PNG、WebP、HEIC/HEIF | 10 MB | — | 去元数据、HEIC 转 JPEG、长边 ≤ 2048，24 小时内删除 |
| `INCOMPLETE_REASON_VOICE` | M4A/AAC、WAV、CAF | 10 MB | 30 秒 | 校验时长，不转写 |
| `DAD_NOTE_AUDIO` | M4A/MP4(AAC)、WebM(Opus)、OGG、WAV、MP3、AAC | 20 MB | 60 秒（**推荐最短 1 秒**） | WebM/OGG 转 M4A(AAC)；iOS 可播格式原样保存 |
| `ENGLISH_ATTEMPT_RECORDING` | M4A/AAC、WAV、CAF | 20 MB | 整句 30 秒 | 保留 7 天 |
| `DAD_PHOTO`（P1） | JPEG、PNG、WebP、HEIC | 10 MB | — | 原文件原样保存；读取时按场景懒生成磁盘缓存 WebP 变体（`avatar` 默认 512 px，`pb_celebration` 默认 1024 px）。`?variant=thumb\|avatar\|display\|original` 或 `?raw=1` 可覆盖。`Accept: */*`（含 iPad `URLSession`）默认返回 WebP；仅当 `Accept` 明确拒绝 WebP 或转码失败时回退原文件 |
| `DAD_VOICE_CLIP`（P1） | M4A、MP3、WAV | 10 MB | 30 秒 | 转统一播放格式 |

文件类型以**文件头探测**为准，不信任扩展名与 Content-Type。

---

## 3. 枚举与状态流转

| 枚举 | 取值 | 来源 |
|---|---|---|
| `WeeklyPlan.status` | `saved` / `archived` | PRD 4.4.2 |
| `requirementType` | `MANDATORY` / `OPTIONAL_POOL`（旧计划默认 `MANDATORY`） | PRD 4.4.3 |
| `WeeklyPlanItem.status` | `candidate` / `pending` / `completed` / `removed` | PRD 4.4.3 |
| `ActivityType.code` | `piano` / `dance` / `rope` / `juggling` / `english_daily` / `reading` / `math` / `english` / `custom` | PRD 4.4.4 |
| `ActivityType.category` | `interest` / `sport` / `learning` / `custom` | PRD 4.4.4 |
| `ActivityType.metricType` | `count` / `minutes` / `completion` / `learning` | PRD 4.4.4 |
| `ActivityRecord.source` | `plan` / `extra` / `optional` | PRD 4.4.5 |
| `IncompleteReason.targetType` | `single` / `all_remaining` | PRD 4.4.8 |
| `IncompleteReason.status` | `active` / `withdrawn` / `superseded` | PRD 4.4.8 |
| `IncompleteReason.reasonTag` | `late_class`（下课晚了）/ `lots_of_homework`（作业多）/ `tired`（有点累） | PRD 3.5.6（编码为**技术补充**） |
| `DailyCheckIn.status` | `unplanned` / `rest` / `pending` / `partial` / `explained` / `completed` | PRD 4.4.9 |
| `subject` | `math` / `english` | PRD 4.4.10 |
| `MathSession.stage` | `think`（第 1 步想一想）/ `try`（第 2 步试一试）/ `explain`（第 3 步看拆解）/ `variants`（举一反三）/ `done` | PRD 3.10.2（编码为**技术补充**） |
| `MathSession.status` | `IN_PROGRESS` / `COMPLETED` / `ABANDONED` | PRD v1.3-final 3.10.5（其余取值为**技术补充**） |
| `MathSession.unlockReason` | `independent_correct` / `two_attempts_then_view` / `guided_then_walkthrough` | PRD 3.10.2（编码为**技术补充**） |
| `MathPracticeVariant.origin` | `instant` / `daily` / `challenge` / `mistake_practice` | PRD 3.11.1（编码为**技术补充**） |
| `MathAttempt.verdict` | `correct` / `incorrect` / `invalid` / `uncertain` | PRD 3.10.5（编码为**技术补充**） |
| `MistakeEntry.mastery` | `pending` / `review` / `improving` / `mastered` / `uncertain` | PRD 3.11.5 |
| `DailyChallenge.status` | `pending` / `completed` / `expired` | PRD 3.11.5–3.11.6（编码为**技术补充**） |
| `EnglishPracticeSession.source` | `photo` / `album` / `phrase` / `manual` | PRD 3.12.1（编码为**技术补充**） |
| `EnglishTarget.targetType` | `word` / `sentence` | PRD 4.4.12 |
| `englishAccent` | `en-US`（默认）/ `en-GB` | PRD 3.12.2 |
| `DadNote.contentType` | `TEXT` / `VOICE` / `TEXT_VOICE` | PRD 4.4.13 |
| `DadPhotoAsset.scene` | `avatar` / `pb_celebration` | PRD 3.14（编码为**技术补充**） |
| `DadVoiceClip.scene` | `daily_greeting` / `math_encourage` / `english_encourage` / `checkin` / `pb` / `incomplete_comfort` | PRD 3.14 + UI 14（编码为**技术补充**） |
| `DadVoiceClip.source` | `recorded`（MVP 固定） | PRD 4.4.13 |
| `DailyGreeting.source` | `CODEX` / `FALLBACK_BANK` | PRD 4.4.15 |
| `MediaAsset.status` | `pending` / `processing` / `ready` / `failed` / `deleted` | **技术补充** |
| `Job.status` | `queued` / `running` / `succeeded` / `failed` / `timeout` | PRD 4.6 |

掌握度流转（PRD 3.11.5）：首次有效独立正确 0→1 进入 `improving`；后续**不同业务日**另一道不同变种独立正确 1→2 进入 `mastered`；同日第二题独立正确不额外增加；首次答错、提示后答对、看完整讲解后完成均重置为 0 并进入 `review`；空提交、判定不确定、未参加不变化；`mastered` 后再练首次答错重置为 0 回到 `review`；`mastered` 退出自动复习池。

打卡连续天数（PRD 3.5.4）：`completed` +1；`rest`、`explained` 跳过（不增不中断）；已结束自然日的 `unplanned`、`pending`、`partial` 中断。

---

## 4. PostgreSQL Schema（Flyway）

约定（**技术补充**）：主键 `id VARCHAR(26)`（ULID）；时间 `TIMESTAMPTZ`（存储 UTC，输出转 +08:00）；业务日 `DATE`；所有业务表带 `family_id`、`child_id` 以便隔离；`created_at`/`updated_at` 默认 `now()`。单家庭部署仍保留这两列。

### 4.1 迁移文件建议

| 文件 | 内容 | 阶段 |
|---|---|---|
| `V1__family_auth.sql` | 家庭、孩子、设备、配对、会话、提醒、幂等 | 1 |
| `V2__media.sql` | 媒体资产、爸爸照片与语音素材 | 1 |
| `V3__plan_activity_checkin.sql` | 项目、周计划、活动、PB、今日选择、打卡 | 1–2 |
| `V4__incomplete_reason.sql` | 未完成说明 | 7 |
| `V5__recognition_math.sql` | 识别、数学会话、变式、作答、错题、挑战、掌握事件 | 3–5 |
| `V6__english.sql` | 英文会话、目标、尝试、重点词 | 6 |
| `V7__dad_report_greeting.sql` | 留言、日报、问候、AI 任务与用量 | 7 |

### 4.2 家庭与鉴权

```sql
CREATE TABLE family (
  id                              VARCHAR(26) PRIMARY KEY,
  name                            VARCHAR(64)  NOT NULL,
  timezone                        VARCHAR(32)  NOT NULL DEFAULT 'Asia/Shanghai' CHECK (timezone = 'Asia/Shanghai'),
  passphrase_hash                 VARCHAR(255) NOT NULL,
  privacy_confirmed_at            TIMESTAMPTZ,
  dad_avatar_id                   VARCHAR(26),            -- FK -> dad_photo_asset(id)，建表后补外键
  dad_photo_ids                   JSONB NOT NULL DEFAULT '[]',  -- DadPhotoAsset.id[]，3–5 张
  encouragement_clip_ids_by_scene JSONB NOT NULL DEFAULT '{}',  -- {scene: DadVoiceClip.id[]}
  settings_version                INT NOT NULL DEFAULT 1,
  privacy_confirmed_by            VARCHAR(8),             -- 技术补充：dad
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE child_profile (
  id             VARCHAR(26) PRIMARY KEY,
  family_id      VARCHAR(26) NOT NULL REFERENCES family(id),
  nickname       VARCHAR(24) NOT NULL,
  grade          SMALLINT    NOT NULL DEFAULT 4,
  english_accent VARCHAR(8)  NOT NULL DEFAULT 'en-US' CHECK (english_accent IN ('en-US','en-GB')),
  math_scope     VARCHAR(64) NOT NULL DEFAULT 'grade4_basic',
  avatar_id      VARCHAR(26),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (family_id)
);

CREATE TABLE device_binding (
  id           VARCHAR(26) PRIMARY KEY,
  family_id    VARCHAR(26) NOT NULL REFERENCES family(id),
  device_id    VARCHAR(64) NOT NULL,          -- 客户端生成的安装标识
  token_digest CHAR(64)    NOT NULL UNIQUE,   -- SHA-256
  device_name  VARCHAR(64),
  bound_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  revoked_at   TIMESTAMPTZ,
  last_seen_at TIMESTAMPTZ
);
CREATE UNIQUE INDEX ux_device_active ON device_binding(family_id) WHERE revoked_at IS NULL;

CREATE TABLE pairing_code (
  id          VARCHAR(26) PRIMARY KEY,
  family_id   VARCHAR(26) NOT NULL REFERENCES family(id),
  code_digest CHAR(64)    NOT NULL UNIQUE,
  expires_at  TIMESTAMPTZ NOT NULL,
  consumed_at TIMESTAMPTZ,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 技术补充：爸爸 H5 会话
CREATE TABLE dad_session (
  id            VARCHAR(26) PRIMARY KEY,
  family_id     VARCHAR(26) NOT NULL REFERENCES family(id),
  token_digest  CHAR(64)    NOT NULL UNIQUE,
  csrf_digest   CHAR(64)    NOT NULL,
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  last_seen_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  expires_at    TIMESTAMPTZ NOT NULL,
  revoked_at    TIMESTAMPTZ
);

-- 技术补充：家长验证令牌
CREATE TABLE parent_verification (
  id           VARCHAR(26) PRIMARY KEY,
  family_id    VARCHAR(26) NOT NULL REFERENCES family(id),
  device_id    VARCHAR(26) NOT NULL REFERENCES device_binding(id),
  token_digest CHAR(64)    NOT NULL UNIQUE,
  expires_at   TIMESTAMPTZ NOT NULL,
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE reminder_setting (
  child_id       VARCHAR(26) PRIMARY KEY REFERENCES child_profile(id),
  enabled        BOOLEAN NOT NULL DEFAULT true,
  first_time     TIME    NOT NULL DEFAULT '18:30',
  second_enabled BOOLEAN NOT NULL DEFAULT false,
  second_time    TIME    NOT NULL DEFAULT '20:00',
  timezone       VARCHAR(32) NOT NULL DEFAULT 'Asia/Shanghai',
  version        INT NOT NULL DEFAULT 1,
  updated_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  CHECK (NOT second_enabled OR second_time > first_time)
);

-- 技术补充：幂等记录
CREATE TABLE idempotency_record (
  id              VARCHAR(26) PRIMARY KEY,
  principal_type  VARCHAR(8)  NOT NULL CHECK (principal_type IN ('device','dad')),
  principal_id    VARCHAR(26) NOT NULL,
  idem_key        VARCHAR(80) NOT NULL,
  request_hash    CHAR(64)    NOT NULL,
  response_status SMALLINT,
  response_body   JSONB,
  created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
  expires_at      TIMESTAMPTZ NOT NULL,
  UNIQUE (principal_type, principal_id, idem_key)
);
```

### 4.3 媒体与爸爸素材

```sql
CREATE TABLE media_asset (
  id            VARCHAR(26) PRIMARY KEY,
  family_id     VARCHAR(26) NOT NULL REFERENCES family(id),
  child_id      VARCHAR(26) REFERENCES child_profile(id),
  storage_key   VARCHAR(255) NOT NULL UNIQUE,
  media_type    VARCHAR(64)  NOT NULL,       -- 探测后的实际 MIME
  byte_size     BIGINT       NOT NULL,
  duration_ms   INT,
  owner         VARCHAR(8)   NOT NULL CHECK (owner IN ('child','dad','system')),
  purpose       VARCHAR(32)  NOT NULL CHECK (purpose IN ('RECOGNITION_CROP','INCOMPLETE_REASON_VOICE','DAD_NOTE_AUDIO','ENGLISH_ATTEMPT_RECORDING','DAD_PHOTO','DAD_VOICE_CLIP')),
  status        VARCHAR(12)  NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','processing','ready','failed','deleted')),
  expires_at    TIMESTAMPTZ,
  deleted_at    TIMESTAMPTZ,
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_media_expiry ON media_asset(expires_at) WHERE deleted_at IS NULL;

CREATE TABLE dad_photo_asset (
  id            VARCHAR(26) PRIMARY KEY,
  family_id     VARCHAR(26) NOT NULL REFERENCES family(id),
  media_id      VARCHAR(26) NOT NULL REFERENCES media_asset(id),
  scene         VARCHAR(16) NOT NULL CHECK (scene IN ('avatar','pb_celebration')),
  expression    VARCHAR(32),
  display_order INT NOT NULL DEFAULT 0,
  is_active     BOOLEAN NOT NULL DEFAULT true,
  version       INT NOT NULL DEFAULT 1,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE dad_voice_clip (
  id            VARCHAR(26) PRIMARY KEY,
  family_id     VARCHAR(26) NOT NULL REFERENCES family(id),
  media_id      VARCHAR(26) NOT NULL REFERENCES media_asset(id),
  scene         VARCHAR(24) NOT NULL CHECK (scene IN ('daily_greeting','math_encourage','english_encourage','checkin','pb','incomplete_comfort')),
  duration_ms   INT NOT NULL,
  source        VARCHAR(16) NOT NULL DEFAULT 'recorded' CHECK (source = 'recorded'),
  transcript    TEXT,
  is_active     BOOLEAN NOT NULL DEFAULT true,
  version       INT NOT NULL DEFAULT 1,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

ALTER TABLE family ADD CONSTRAINT fk_family_avatar FOREIGN KEY (dad_avatar_id) REFERENCES dad_photo_asset(id);
```

### 4.4 项目、周计划、活动、PB

```sql
CREATE TABLE activity_type (
  id          VARCHAR(26) PRIMARY KEY,
  family_id   VARCHAR(26) NOT NULL REFERENCES family(id),
  code        VARCHAR(16) NOT NULL CHECK (code IN ('piano','dance','rope','juggling','math','english','custom','english_daily','reading')),
  name        VARCHAR(24) NOT NULL,          -- 1–12 字符（按字素）
  category    VARCHAR(12) NOT NULL CHECK (category IN ('interest','sport','learning','custom')),
  icon_key    VARCHAR(32) NOT NULL,
  metric_type VARCHAR(12) NOT NULL CHECK (metric_type IN ('count','minutes','completion','learning')),
  unit        VARCHAR(8),
  pb_enabled  BOOLEAN NOT NULL,
  soft_limit  INT,
  hard_limit  INT,
  is_preset   BOOLEAN NOT NULL DEFAULT false, -- 仅表示初始内置来源；预设与自定义均可编辑、软删除
  is_active   BOOLEAN NOT NULL DEFAULT true, -- false 表示软删除，历史记录仍保留原 name / icon / unit
  sort_order  INT NOT NULL DEFAULT 0,
  version     INT NOT NULL DEFAULT 1,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX ux_activity_type_name ON activity_type(family_id, lower(name)) WHERE is_active;

CREATE TABLE weekly_plan (
  id                  VARCHAR(26) PRIMARY KEY,
  family_id           VARCHAR(26) NOT NULL REFERENCES family(id),
  child_id            VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  week_start          DATE NOT NULL CHECK (extract(isodow FROM week_start) = 1),
  week_end            DATE NOT NULL,
  status              VARCHAR(10) NOT NULL DEFAULT 'saved' CHECK (status IN ('saved','archived')),
  copied_from_plan_id VARCHAR(26) REFERENCES weekly_plan(id),
  saved_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
  version             INT NOT NULL DEFAULT 1,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (child_id, week_start),
  CHECK (week_end = week_start + 6)
);

CREATE TABLE weekly_plan_item (
  id                  VARCHAR(26) PRIMARY KEY,
  weekly_plan_id      VARCHAR(26) NOT NULL REFERENCES weekly_plan(id),
  child_id            VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  business_date       DATE NOT NULL,
  activity_type_id    VARCHAR(26) NOT NULL REFERENCES activity_type(id),
  requirement_type    VARCHAR(16) NOT NULL DEFAULT 'MANDATORY' CHECK (requirement_type IN ('MANDATORY','OPTIONAL_POOL')),
  display_order       INT NOT NULL DEFAULT 0,
  status              VARCHAR(10) NOT NULL DEFAULT 'pending' CHECK (status IN ('candidate','pending','completed','removed')),
  completed_at        TIMESTAMPTZ,
  completion_event_id VARCHAR(26),
  locked_at           TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX ux_plan_item_active ON weekly_plan_item(child_id, business_date, activity_type_id) WHERE status <> 'removed';
CREATE INDEX ix_plan_item_date ON weekly_plan_item(child_id, business_date);

CREATE TABLE daily_optional_assignment (
  id                  VARCHAR(26) PRIMARY KEY,
  child_id            VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  business_date       DATE NOT NULL,
  plan_version        INT NOT NULL,
  version             INT NOT NULL DEFAULT 1,
  assigned_item_ids   JSONB NOT NULL DEFAULT '[]',
  started_item_ids    JSONB NOT NULL DEFAULT '[]',
  swap_used           BOOLEAN NOT NULL DEFAULT false,
  replacement_history JSONB NOT NULL DEFAULT '[]',   -- [{fromItemId,toItemId,reason,at}]
  generated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  locked_at           TIMESTAMPTZ,
  UNIQUE (child_id, business_date)
);

CREATE TABLE activity_record (
  id                VARCHAR(26) PRIMARY KEY,
  child_id          VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  activity_type_id  VARCHAR(26) NOT NULL REFERENCES activity_type(id),
  business_date     DATE NOT NULL,
  completed_at      TIMESTAMPTZ NOT NULL,
  value             INT CHECK (value IS NULL OR value > 0),
  unit              VARCHAR(8),
  source            VARCHAR(10) NOT NULL CHECK (source IN ('plan','extra','optional')),
  plan_item_id      VARCHAR(26) REFERENCES weekly_plan_item(id),
  assignment_id     VARCHAR(26) REFERENCES daily_optional_assignment(id),
  outlier_confirmed BOOLEAN NOT NULL DEFAULT false,
  time_unconfirmed  BOOLEAN NOT NULL DEFAULT false,   -- 离线时间偏差异常，待确认（PRD 4.7）
  is_breakthrough   BOOLEAN NOT NULL DEFAULT false,
  version           INT NOT NULL DEFAULT 1,
  deleted_at        TIMESTAMPTZ,
  server_seq        BIGSERIAL,                        -- 稳定排序
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_activity_child_type_time ON activity_record(child_id, activity_type_id, completed_at) WHERE deleted_at IS NULL;
CREATE INDEX ix_activity_child_date ON activity_record(child_id, business_date) WHERE deleted_at IS NULL;

CREATE TABLE personal_best (
  id               VARCHAR(26) PRIMARY KEY,
  child_id         VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  activity_type_id VARCHAR(26) NOT NULL REFERENCES activity_type(id),
  best_value       INT NOT NULL,
  unit             VARCHAR(8),
  achieved_at      TIMESTAMPTZ NOT NULL,
  record_id        VARCHAR(26) NOT NULL REFERENCES activity_record(id),
  version          INT NOT NULL DEFAULT 1,
  updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (child_id, activity_type_id)
);

CREATE TABLE personal_best_event (
  id             VARCHAR(26) PRIMARY KEY,
  child_id       VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  record_id      VARCHAR(26) NOT NULL REFERENCES activity_record(id),
  previous_value INT NOT NULL,
  new_value      INT NOT NULL,
  delta          INT NOT NULL,
  achieved_at    TIMESTAMPTZ NOT NULL,
  valid          BOOLEAN NOT NULL DEFAULT true,
  created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_pb_event_record ON personal_best_event(record_id);

CREATE TABLE celebration_receipt (
  id           VARCHAR(26) PRIMARY KEY,
  event_id     VARCHAR(26) NOT NULL REFERENCES personal_best_event(id),
  device_id    VARCHAR(26) NOT NULL REFERENCES device_binding(id),
  presented_at TIMESTAMPTZ,
  played_at    TIMESTAMPTZ,
  skipped_at   TIMESTAMPTZ,
  UNIQUE (event_id, device_id)
);
```

### 4.5 打卡与未完成说明

```sql
CREATE TABLE daily_check_in (
  id                 VARCHAR(26) PRIMARY KEY,
  child_id           VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  business_date      DATE NOT NULL,
  weekly_plan_id     VARCHAR(26) REFERENCES weekly_plan(id),
  planned_item_ids   JSONB NOT NULL DEFAULT '[]',
  completed_item_ids JSONB NOT NULL DEFAULT '[]',
  explained_item_ids JSONB NOT NULL DEFAULT '[]',
  planned_count      INT NOT NULL DEFAULT 0,
  completed_count    INT NOT NULL DEFAULT 0,
  status             VARCHAR(10) NOT NULL CHECK (status IN ('unplanned','rest','pending','partial','explained','completed')),
  checked_in_at      TIMESTAMPTZ,
  streak_days        INT NOT NULL DEFAULT 0,
  celebrated_at      TIMESTAMPTZ,
  version            INT NOT NULL DEFAULT 1,
  updated_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (child_id, business_date)
);

CREATE TABLE incomplete_reason (
  id                 VARCHAR(26) PRIMARY KEY,
  child_id           VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  business_date      DATE NOT NULL,
  target_type        VARCHAR(16) NOT NULL CHECK (target_type IN ('single','all_remaining')),
  target_item_ids    JSONB NOT NULL,              -- 确认时快照，不动态扩展
  voice_asset_id     VARCHAR(26) REFERENCES media_asset(id),
  duration_sec       NUMERIC(5,2) CHECK (duration_sec IS NULL OR duration_sec <= 30),
  transcript         TEXT,                        -- 端侧转写且经女儿确认
  reason_tag         VARCHAR(24) CHECK (reason_tag IN ('late_class','lots_of_homework','tired')),
  status             VARCHAR(12) NOT NULL DEFAULT 'active' CHECK (status IN ('active','withdrawn','superseded')),
  expires_at         TIMESTAMPTZ NOT NULL,        -- 首次确认 + 30 天，修改不延长
  content_deleted_at TIMESTAMPTZ,
  version            INT NOT NULL DEFAULT 1,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CHECK (voice_asset_id IS NOT NULL OR reason_tag IS NOT NULL OR transcript IS NOT NULL)
);
CREATE INDEX ix_reason_child_date ON incomplete_reason(child_id, business_date);

-- 技术补充：每项只关联一条当前说明
CREATE TABLE incomplete_reason_item (
  reason_id    VARCHAR(26) NOT NULL REFERENCES incomplete_reason(id),
  plan_item_id VARCHAR(26) NOT NULL REFERENCES weekly_plan_item(id),
  active       BOOLEAN NOT NULL DEFAULT true,
  PRIMARY KEY (reason_id, plan_item_id)
);
CREATE UNIQUE INDEX ux_reason_item_active ON incomplete_reason_item(plan_item_id) WHERE active;
```

### 4.6 识别与数学

```sql
CREATE TABLE recognition (
  id            VARCHAR(26) PRIMARY KEY,
  child_id      VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  subject       VARCHAR(8) NOT NULL CHECK (subject IN ('math','english')),
  status        VARCHAR(10) NOT NULL DEFAULT 'queued',
  job_id        VARCHAR(26),
  confirmed_at  TIMESTAMPTZ,
  confirmed_text TEXT,
  edited        BOOLEAN NOT NULL DEFAULT false,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE recognition_region (
  id               VARCHAR(26) PRIMARY KEY,
  recognition_id   VARCHAR(26) NOT NULL REFERENCES recognition(id) ON DELETE CASCADE,
  region_order     SMALLINT NOT NULL,
  crop_media_id    VARCHAR(26) REFERENCES media_asset(id),
  normalized_path  JSONB,
  text             TEXT,
  confidence       NUMERIC(4,3),
  uncertain_tokens JSONB NOT NULL DEFAULT '[]',
  warnings         JSONB NOT NULL DEFAULT '[]',
  UNIQUE (recognition_id, region_order)
);

CREATE TABLE math_session (
  id                    VARCHAR(26) PRIMARY KEY,
  child_id              VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  business_date         DATE NOT NULL,
  recognition_id        VARCHAR(26) REFERENCES recognition(id),
  question_text         TEXT NOT NULL,
  grade                 SMALLINT NOT NULL DEFAULT 4,
  knowledge_tags        JSONB NOT NULL DEFAULT '[]',
  difficulty_point      TEXT,
  status                VARCHAR(12) NOT NULL DEFAULT 'IN_PROGRESS' CHECK (status IN ('IN_PROGRESS','COMPLETED','ABANDONED')),
  stage                 VARCHAR(12) NOT NULL DEFAULT 'think' CHECK (stage IN ('think','try','explain','variants','done')),
  completed_steps       JSONB NOT NULL DEFAULT '[]',
  hint_level            SMALLINT NOT NULL DEFAULT 0 CHECK (hint_level BETWEEN 0 AND 3),
  valid_attempts        INT NOT NULL DEFAULT 0,
  guide_rounds          INT NOT NULL DEFAULT 0,
  ai_turns              INT NOT NULL DEFAULT 0,       -- 单题最多建议 8 轮
  declared_stuck        BOOLEAN NOT NULL DEFAULT false,
  unlocked_at           TIMESTAMPTZ,
  unlock_reason         VARCHAR(32),
  solution              JSONB,                        -- 仅解锁后下发
  replaced_by_session_id VARCHAR(26) REFERENCES math_session(id),
  version               INT NOT NULL DEFAULT 1,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_math_session_child_date ON math_session(child_id, business_date, status);

-- 技术补充：原题辅导中的作答与追问记录
CREATE TABLE math_session_turn (
  id          VARCHAR(26) PRIMARY KEY,
  session_id  VARCHAR(26) NOT NULL REFERENCES math_session(id) ON DELETE CASCADE,
  turn_no     INT NOT NULL,
  action      VARCHAR(16) NOT NULL CHECK (action IN ('answer','ask','hint','dont_know','final_answer','view_solution')),
  source      VARCHAR(20) NOT NULL DEFAULT 'text' CHECK (source IN ('text','voice_on_device','choice')),
  input_text  TEXT,
  response    JSONB,
  valid       BOOLEAN NOT NULL DEFAULT true,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (session_id, turn_no)
);

CREATE TABLE mistake_entry (
  id                 VARCHAR(26) PRIMARY KEY,
  child_id           VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  source_question_id VARCHAR(26) NOT NULL,      -- math_session.id 或 math_practice_variant.id
  source_kind        VARCHAR(16) NOT NULL,
  summary            TEXT,
  tags               JSONB NOT NULL DEFAULT '[]', -- 1–3 个知识点
  difficulty_point   TEXT,
  error_count        INT NOT NULL DEFAULT 0,
  mastery            VARCHAR(10) NOT NULL DEFAULT 'pending' CHECK (mastery IN ('pending','review','improving','mastered','uncertain')),
  correct_streak     SMALLINT NOT NULL DEFAULT 0 CHECK (correct_streak BETWEEN 0 AND 2),
  priority_hint      SMALLINT,
  last_practice_at   TIMESTAMPTZ,
  last_credit_date   DATE,
  mastered_at        TIMESTAMPTZ,
  archived_date      DATE NOT NULL,
  version            INT NOT NULL DEFAULT 1,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (child_id, source_question_id)
);

CREATE TABLE math_practice_variant (
  id                VARCHAR(26) PRIMARY KEY,
  child_id          VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  source_session_id VARCHAR(26) REFERENCES math_session(id),
  mistake_id        VARCHAR(26) REFERENCES mistake_entry(id),
  origin            VARCHAR(20) NOT NULL CHECK (origin IN ('instant','daily','challenge','mistake_practice')),
  question          TEXT NOT NULL,
  answer_spec       JSONB NOT NULL,            -- 标准答案与校验规则，仅服务端
  solution          JSONB,
  hint              TEXT,
  unit              VARCHAR(16),
  knowledge_tags    JSONB NOT NULL DEFAULT '[]',
  fingerprint       CHAR(64) NOT NULL,
  verified          BOOLEAN NOT NULL DEFAULT false,
  is_backup         BOOLEAN NOT NULL DEFAULT false,
  content_expires_at TIMESTAMPTZ,              -- 180 天
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_variant_source ON math_practice_variant(mistake_id, fingerprint);

CREATE TABLE math_attempt (
  id             VARCHAR(26) PRIMARY KEY,
  variant_id     VARCHAR(26) NOT NULL REFERENCES math_practice_variant(id),
  child_id       VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  business_date  DATE NOT NULL,
  submitted_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  answer         TEXT NOT NULL,
  attempt_no     INT NOT NULL,
  hint_used      BOOLEAN NOT NULL DEFAULT false,
  verdict        VARCHAR(10) NOT NULL CHECK (verdict IN ('correct','incorrect','invalid','uncertain')),
  is_first_valid BOOLEAN NOT NULL DEFAULT false,
  challenge_id   VARCHAR(26)
);
CREATE UNIQUE INDEX ux_attempt_first_valid ON math_attempt(variant_id) WHERE is_first_valid;

CREATE TABLE daily_challenge (
  id               VARCHAR(26) PRIMARY KEY,
  child_id         VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  business_date    DATE NOT NULL,
  mistake_id       VARCHAR(26) NOT NULL REFERENCES mistake_entry(id),
  variant_id       VARCHAR(26) REFERENCES math_practice_variant(id),
  priority         SMALLINT NOT NULL,
  status           VARCHAR(10) NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','completed','expired')),
  first_attempt_id VARCHAR(26) REFERENCES math_attempt(id),
  completed_at     TIMESTAMPTZ,
  UNIQUE (child_id, business_date, mistake_id)
);

CREATE TABLE mastery_event (
  id           VARCHAR(26) PRIMARY KEY,
  mistake_id   VARCHAR(26) NOT NULL REFERENCES mistake_entry(id),
  variant_id   VARCHAR(26) NOT NULL REFERENCES math_practice_variant(id),
  before_state VARCHAR(10) NOT NULL,
  after_state  VARCHAR(10) NOT NULL,
  credit_date  DATE,
  reason       VARCHAR(40) NOT NULL,
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (mistake_id, variant_id)
);
```

### 4.7 英文

```sql
CREATE TABLE english_practice_session (
  id             VARCHAR(26) PRIMARY KEY,
  child_id       VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  business_date  DATE NOT NULL,
  source         VARCHAR(8) NOT NULL CHECK (source IN ('photo','album','phrase','manual')),
  recognition_id VARCHAR(26) REFERENCES recognition(id),
  confirmed_text TEXT NOT NULL CHECK (char_length(confirmed_text) <= 500),
  sentences      JSONB NOT NULL DEFAULT '[]',
  accent         VARCHAR(8) NOT NULL DEFAULT 'en-US',
  started_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  completed_at   TIMESTAMPTZ
);

CREATE TABLE english_target (
  id           VARCHAR(26) PRIMARY KEY,
  session_id   VARCHAR(26) NOT NULL REFERENCES english_practice_session(id) ON DELETE CASCADE,
  text         TEXT NOT NULL,
  target_type  VARCHAR(8) NOT NULL CHECK (target_type IN ('word','sentence')),
  sentence_key CHAR(64) NOT NULL,
  target_order SMALLINT NOT NULL,
  phonetic     VARCHAR(128),
  UNIQUE (session_id, target_order)
);

CREATE TABLE english_attempt (
  id              VARCHAR(26) PRIMARY KEY,
  target_id       VARCHAR(26) NOT NULL REFERENCES english_target(id),
  child_id        VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  business_date   DATE NOT NULL,
  recording_id    VARCHAR(26) REFERENCES media_asset(id),
  duration_ms     INT NOT NULL,
  submitted_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  recognized_text TEXT,
  alignment       JSONB,
  validity        VARCHAR(16) NOT NULL,     -- valid / silent / noise / too_short / mismatch
  accuracy        SMALLINT CHECK (accuracy IS NULL OR accuracy BETWEEN 0 AND 100), -- 仅词级置信度可信时保存
  focus_words     JSONB NOT NULL DEFAULT '[]',
  feedback        TEXT,
  failure_reason  VARCHAR(64),
  ai_status       VARCHAR(12)
);
CREATE INDEX ix_eng_attempt_target ON english_attempt(target_id, submitted_at);

CREATE TABLE english_word_feedback (
  id         VARCHAR(26) PRIMARY KEY,
  attempt_id VARCHAR(26) NOT NULL REFERENCES english_attempt(id) ON DELETE CASCADE,
  word       VARCHAR(64) NOT NULL,
  position   SMALLINT NOT NULL,
  confidence NUMERIC(4,3),
  issue_type VARCHAR(24) NOT NULL,
  suggestion TEXT
);

-- 技术补充：内置短句库（≥30 条原创）
CREATE TABLE english_phrase (
  id      VARCHAR(26) PRIMARY KEY,
  text    TEXT NOT NULL,
  meaning TEXT NOT NULL,
  level   SMALLINT NOT NULL DEFAULT 4,
  active  BOOLEAN NOT NULL DEFAULT true
);
```

### 4.8 留言、日报、问候、任务

```sql
CREATE TABLE dad_note (
  id             VARCHAR(26) PRIMARY KEY,
  child_id       VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  target_date    DATE NOT NULL,
  content_type   VARCHAR(10) NOT NULL CHECK (content_type IN ('TEXT','VOICE','TEXT_VOICE')),
  content        VARCHAR(600),                 -- trim 后 1–120 字素，应用层校验
  audio_media_id VARCHAR(26) REFERENCES media_asset(id),
  duration_sec   NUMERIC(5,2) CHECK (duration_sec IS NULL OR duration_sec <= 60),
  transcribe     BOOLEAN NOT NULL DEFAULT false,
  transcript     TEXT,
  transcript_status VARCHAR(12),               -- none / pending / succeeded / failed
  published_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  read_at        TIMESTAMPTZ,
  played_at      TIMESTAMPTZ,
  revoked_at     TIMESTAMPTZ,
  audio_expires_at TIMESTAMPTZ,                -- 目标日 + 30 天
  version        INT NOT NULL DEFAULT 1,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX ux_dad_note_active ON dad_note(child_id, target_date) WHERE revoked_at IS NULL;

CREATE TABLE daily_report (
  id                          VARCHAR(26) PRIMARY KEY,
  child_id                    VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  business_date               DATE NOT NULL,
  check_in_summary            JSONB NOT NULL DEFAULT '{}',
  weekly_plan_summary         JSONB NOT NULL DEFAULT '{}',
  activity_summary            JSONB NOT NULL DEFAULT '[]',
  pb_events                   JSONB NOT NULL DEFAULT '[]',
  optional_assignment_summary JSONB NOT NULL DEFAULT '{}',
  incomplete_reason_ids       JSONB NOT NULL DEFAULT '[]',
  challenge_summary           JSONB NOT NULL DEFAULT '{}',
  math_summary                JSONB NOT NULL DEFAULT '{}',
  english_summary             JSONB NOT NULL DEFAULT '[]',
  summary                     TEXT,
  attention_items             JSONB NOT NULL DEFAULT '[]',   -- 最多 2 条
  dad_note_id                 VARCHAR(26) REFERENCES dad_note(id),
  generated_at                TIMESTAMPTZ NOT NULL DEFAULT now(),
  source_version              INT NOT NULL DEFAULT 1,
  UNIQUE (child_id, business_date)
);

CREATE TABLE daily_greeting (
  id            VARCHAR(26) PRIMARY KEY,
  family_id     VARCHAR(26) NOT NULL REFERENCES family(id),
  greeting_date DATE NOT NULL,
  greeting_text TEXT NOT NULL,
  quote_text    TEXT NOT NULL,
  quote_author  VARCHAR(64) NOT NULL,
  funny_twist   TEXT NOT NULL,
  combo_hash    CHAR(64) NOT NULL,            -- 名句 + 趣味解读，30 天去重
  source        VARCHAR(16) NOT NULL CHECK (source IN ('CODEX','FALLBACK_BANK')),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (family_id, greeting_date)
);

-- 技术补充：内置精选问候库（≥30 组）
CREATE TABLE greeting_fallback_bank (
  id            VARCHAR(26) PRIMARY KEY,
  seq           INT NOT NULL UNIQUE,
  greeting_text TEXT NOT NULL,
  quote_text    TEXT NOT NULL,
  quote_author  VARCHAR(64) NOT NULL,
  funny_twist   TEXT NOT NULL,
  combo_hash    CHAR(64) NOT NULL
);

-- 技术补充：异步任务
CREATE TABLE job (
  id              VARCHAR(26) PRIMARY KEY,
  family_id       VARCHAR(26) NOT NULL REFERENCES family(id),
  principal_type  VARCHAR(8)  NOT NULL,
  principal_id    VARCHAR(26) NOT NULL,
  job_type        VARCHAR(32) NOT NULL,
  status          VARCHAR(10) NOT NULL DEFAULT 'queued' CHECK (status IN ('queued','running','succeeded','failed','timeout')),
  priority        SMALLINT NOT NULL DEFAULT 5,   -- 孩子前台操作优先
  input_ref       JSONB,
  result          JSONB,
  failure_reason  VARCHAR(32),
  degraded        BOOLEAN NOT NULL DEFAULT false,
  retry_of_job_id VARCHAR(26) REFERENCES job(id),
  deadline_at     TIMESTAMPTZ NOT NULL,          -- 受理 + 30 秒（后台任务可更长）
  started_at      TIMESTAMPTZ,
  finished_at     TIMESTAMPTZ,
  created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_job_queue ON job(status, priority, created_at);

-- 技术补充：Codex 用量与服务状态
CREATE TABLE ai_usage_daily (
  usage_date    DATE NOT NULL,
  task_type     VARCHAR(32) NOT NULL,
  calls         INT NOT NULL DEFAULT 0,
  failures      INT NOT NULL DEFAULT 0,
  retries       INT NOT NULL DEFAULT 0,
  total_ms      BIGINT NOT NULL DEFAULT 0,
  limit_events  INT NOT NULL DEFAULT 0,
  PRIMARY KEY (usage_date, task_type)
);

CREATE TABLE ai_service_state (
  id             SMALLINT PRIMARY KEY DEFAULT 1 CHECK (id = 1),
  status         VARCHAR(20) NOT NULL DEFAULT 'ok' CHECK (status IN ('ok','login_required','quota_reached','unavailable')),
  changed_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  last_error_kind VARCHAR(32)
);
```

---

## 5. REST API

阶段标记对应 PRD 6.6 开发顺序：P1 家庭与计划、P2 活动与 PB、P3 统一画圈、P4 数学闭环、P5 每日挑战与今日选择、P6 英文闭环、P7 爸爸闭环。除特别说明外均为 P0 范围。

通用约定：
- 主体简写：**D** 设备、**F** 爸爸、**P** 配对、**O** 公开受限。
- 写操作均需 `Idempotency-Key`。
- 响应示例只写 `data` 部分。

### 5.1 家庭与设备（P1）

#### GET `/auth/csrf` — O
返回匿名 CSRF token，H5 登录前调用，同时设置匿名 CSRF Cookie（**技术补充**，配合 H5 方案）。
```json
{ "csrfToken": "c3JjZi10b2tlbg" }
```

#### POST `/auth/login` — O
请求：`{ "passphrase": "..." }`。成功：`Set-Cookie: DC_SESSION=...; Secure; HttpOnly; SameSite=Lax; Path=/`。
```json
{ "csrfToken": "rotated-token", "serverBusinessDate": "2026-12-24", "expiresAt": "2026-12-31T22:00:00+08:00" }
```
错误：401 `UNAUTHENTICATED`（统一文案「口令无效，请重试」）、403 `CSRF_INVALID`、429 `RATE_LIMITED`。

#### GET `/auth/session` — F（**技术补充**）
H5 刷新或 `pageshow` 复验会话，并返回服务端业务日与 CSRF token（H5 方案「服务端当前业务日获取方式待确认」的答案）。
```json
{ "csrfToken": "...", "serverBusinessDate": "2026-12-24", "tomorrow": "2026-12-25" }
```

#### POST `/auth/logout` — F
销毁会话并过期 Cookie，返回 `data: null`。

#### POST `/devices/pairing-codes` — F
返回 `{ "pairingCode": "483920", "expiresAt": "2026-12-24T23:05:00+08:00" }`（明文只返回一次，服务端只存摘要）。

#### POST `/devices/bind` — P
请求：`{ "pairingCode": "483920", "deviceId": "install-uuid", "deviceName": "iPad" }`
响应：`{ "deviceToken": "...", "deviceBindingId": "01J...", "familyId": "01J...", "childId": "01J..." }`
错误：401 配对码错误/过期/已使用、409 `DEVICE_ALREADY_BOUND`、429。

#### DELETE `/devices/{id}` — F
撤销设备，返回 `data: null`。

#### GET `/family/settings` — F（**技术补充**，H5 顶栏头像与家庭配置）
H5 读取爸爸头像配置，不通过场景或顺序推断：
```json
{ "settingsVersion": 3, "privacyConfirmedAt": "2026-12-24T20:00:00+08:00",
  "dadAvatar": { "id": "01J...", "mediaId": "01J..." },
  "dadPhotos": [ { "id": "01J...", "mediaId": "01J...", "scene": "pb_celebration" } ],
  "features": { "whisperDeployed": false, "dadNoteTranscriptionAvailable": false } }
```
`dadAvatar` 为 `null` 时 H5 使用默认头像。iPad 通过 `PATCH /family/settings` 修改后 `settingsVersion` 递增，H5 在下次刷新日报时重新读取。

#### GET `/devices` — F（**技术补充**，H02 设备列表）
仅返回当前家庭未撤销的活跃学习设备（`revoked_at IS NULL`），按 `bound_at` 降序。已撤销设备不会出现在列表中。字段结构保持不变；未撤销设备的 `revokedAt` 为 `null`。
```json
{ "items": [ { "id": "01J...", "deviceName": "iPad", "boundAt": "2026-12-24T20:00:00+08:00", "lastSeenAt": "2026-12-24T21:10:00+08:00", "revokedAt": null } ] }
```

#### GET `/family/bootstrap` — D
家庭配置（B5）、项目与素材版本。
```json
{
  "serverBusinessDate": "2026-12-24",
  "family": { "name": "我们家", "timezone": "Asia/Shanghai", "privacyConfirmedAt": "2026-12-24T20:00:00+08:00", "settingsVersion": 3 },
  "child": { "id": "01J...", "nickname": "<家庭配置昵称>", "grade": 4, "englishAccent": "en-US", "mathScope": "grade4_basic" },
  "dadAvatar": { "id": "01J...", "mediaId": "01J...", "version": 2 },
  "dadPhotos": [ { "id": "01J...", "mediaId": "01J...", "scene": "pb_celebration", "expression": "thumbs_up", "displayOrder": 1 } ],
  "encouragementClipsByScene": { "daily_greeting": ["01J..."], "pb": ["01J...", "01J..."], "checkin": ["01J..."] },
  "activityTypesVersion": 5,
  "activityTypes": [ { "id": "01J...", "code": "rope", "name": "跳绳", "category": "sport", "iconKey": "rope", "metricType": "count", "unit": "个", "pbEnabled": true, "softLimit": 1000, "hardLimit": 99999, "isPreset": true, "isActive": true, "sortOrder": 2, "version": 1 } ],
  "assetsVersion": 7,
  "features": { "whisperDeployed": false, "dadNoteTranscriptionAvailable": false }
}
```
缺少爸爸照片时 `dadAvatar` 为 `null`，客户端使用默认家庭头像；缺少预录素材时跳过对应语音。`activityTypes` 只返回当前启用（未软删除）的项目，供「我的项目」、周计划可选池和「记一下」使用；已删除项目不会出现在该列表。

#### POST `/family/parent-verification` — D（**技术补充**）
请求：`{ "passphrase": "..." }`；响应：`{ "parentVerificationToken": "...", "expiresAt": "2026-12-24T22:10:00+08:00" }`。

#### PATCH `/family/settings` — D（家长验证后）（B5）
请求头 `X-Parent-Verification`。请求：
```json
{
  "version": 3,
  "nickname": "新昵称",
  "dadAvatarId": "01J...",
  "dadPhotoIds": ["01J...", "01J...", "01J..."],
  "encouragementClipIdsByScene": { "pb": ["01J...", "01J..."], "checkin": ["01J..."] }
}
```
校验：所有素材 ID 必须属于本家庭且 `is_active`；`dadPhotoIds` 建议 3–5 张；昵称 1–12 字素（**技术补充**）。响应：与 `GET /family/bootstrap` 相同结构的最新配置。错误：403 `PARENT_VERIFICATION_REQUIRED`、409 `VERSION_CONFLICT`、422。

#### GET / PUT `/settings/reminders` — D
```json
{ "enabled": true, "firstTime": "18:30", "secondEnabled": false, "secondTime": "20:00", "timezone": "Asia/Shanghai", "version": 1 }
```
PUT 需带 `version`；二次提醒开启时必须晚于首次。

#### PUT `/family/privacy-confirmation` — F（**技术补充**，H02 首次隐私确认）
请求 `{ "confirmed": true }`；记录 `privacy_confirmed_at`，重复提交幂等。响应 `{ "privacyConfirmedAt": "2026-12-24T20:00:00+08:00" }`。

#### DELETE `/learning-records/{type}/{id}` — F（**技术补充**，H02 删除指定学习记录）
`type` ∈ `math-session` / `math-variant` / `english-session`。立即禁止访问并移除相关媒体与可识别内容引用（PRD 4.8.2），异步物理清理可追踪、可重试。指定英文录音另用 `DELETE /english/attempts/{id}/recording`。响应 `data: null`。

#### DELETE `/family/data` — F
二次验证：请求 `{ "passphrase": "...", "confirm": "DELETE" }`。立即禁止访问，异步物理清理可追踪、可重试，返回 `202 { "jobId": "..." }`。

### 5.2 首页、问候、周计划与打卡（P1）

#### GET `/home?date={date}` — D
`date` 缺省为服务端今天。聚合当日问候、计划、打卡、留言、今日选择、说明标记与挑战。
```json
{
  "businessDate": "2026-12-23",
  "greeting": { "date": "2026-12-23", "greetingText": "...", "quoteText": "...", "quoteAuthor": "...", "funnyTwist": "...", "source": "CODEX" },
  "dadNote": {
    "id": "01J...", "targetDate": "2026-12-23", "contentType": "TEXT_VOICE",
    "content": "爸爸看到你的跳绳新纪录啦！", "hasAudio": true, "audioMediaId": "01J...", "durationSec": 12.4,
    "transcriptAvailable": false, "transcript": null,
    "readAt": null, "playedAt": null, "savedAt": "2026-12-23T19:40:00+08:00", "version": 1
  },
  "latestDadTextNote": {
    "id": "01J...", "targetDate": "2026-12-22", "contentType": "TEXT",
    "content": "昨天跳绳进步了，爸爸为你高兴。", "hasAudio": false, "audioMediaId": null, "durationSec": null,
    "transcriptAvailable": false, "transcript": null,
    "readAt": null, "playedAt": null, "savedAt": "2026-12-23T21:10:00+08:00", "version": 2, "editable": false
  },
  "plan": {
    "state": "planned",
    "mandatory": [ { "planItemId": "01J...", "activityTypeId": "01J...", "code": "piano", "name": "钢琴", "iconKey": "piano", "unit": "分钟", "status": "completed", "explained": false, "completedLater": false } ],
    "optional":  [ { "planItemId": "01J...", "activityTypeId": "01J...", "code": "rope", "name": "跳绳", "iconKey": "rope", "unit": "个", "status": "completed", "explained": true, "completedLater": true } ]
  },
  "checkIn": { "status": "completed", "plannedCount": 3, "completedCount": 3, "checkedInAt": "2026-12-23T19:46:00+08:00", "streakDays": 5, "version": 6 },
  "optionalAssignment": { "id": "01J...", "assignedItemIds": ["01J..."], "startedItemIds": [], "swapRemaining": 0, "swapUsed": true, "locked": true, "version": 3, "replacementHistory": [ { "fromItemId": "01J...", "toItemId": "01J...", "at": "2026-12-23T18:35:00+08:00" } ] },
  "incompleteReasons": [ { "id": "01J...", "targetItemIds": ["01J..."], "status": "active", "version": 1 } ],
  "challenge": { "available": true, "total": 2, "completed": 1 },
  "resume": { "mathSessionId": "01J...", "stage": "try" }
}
```
- `plan.state`：`planned` / `rest`（已保存空日，「今天休息」）/ `unplanned`（「还没有安排」）。
- `dadNote` 为 `null` 时隐藏留言卡片；`transcript` 规则见 B1。`dadNote` 仍只返回请求日期当天的留言，含义与旧客户端兼容。
- `latestDadTextNote` 为跨日期最新一条文字留言：`revoked_at IS NULL`、`content` trim 后非空、`target_date` ≤ 服务端今天；按 `published_at DESC, created_at DESC, id DESC` 选取，不用 `updated_at`。没有符合条件的留言时为 `null`。字段至少包含 `id`、`targetDate`、`content`、`savedAt`、`version`，并与其它留言视图一样返回 `savedAt`。
- `savedAt` 取最近一次内容保存时间 `published_at`，ISO 8601 且带 `+08:00`；新建或修改时更新，已读 / 已播放不改变。
- 首页不等待 Codex：问候只读缓存或精选库。
- `greeting.greetingText` 是「爸爸今天想对你说」，只保留亲情陪伴和日常鼓励。
- `greeting.quoteText` / `quoteAuthor` / `funnyTwist` 仍是原字段名和字符串类型，内容改为「每日一诗」：`quoteText` 为古诗名句，`quoteAuthor` 为朝代·作者《诗题》（例如 `唐·王安石《梅花》`），`funnyTwist` 为四年级小朋友能读懂的一句白话赏析。同一天多次请求返回同一首诗。节日和节气当天优先返回对应诗。客户端只需把左栏标题从「今天的一句话」改成「每日一诗」。
- 2026-12-27 示例（无当日缓存时，`greetingText` 取精选问候库；若库中已有当日爸爸问候，则保留原 `greetingText`，只替换诗句字段）：
```json
{
  "date": "2026-12-27",
  "greetingText": "跳绳计数时大声数出来，比较不容易乱。",
  "quoteText": "六出飞花入户时，坐看青竹变琼枝。",
  "quoteAuthor": "唐·高骈《对雪》",
  "funnyTwist": "六瓣雪花飘进窗前，坐在屋里看着翠绿的竹子慢慢变成晶莹的玉枝，冬天的雪景真像童话一样美。",
  "source": "FALLBACK_BANK"
}
```
- 计划项附带 `iconKey`、`unit`。若项目后来被软删除，历史日期（今天之前）仍返回该项目真实 `name`、`iconKey`、`unit`；今天尚未完成且项目已删除的安排不再展示。

#### GET `/greetings/today` — D
返回与首页一致的当日问候，附未来 7 天已备好的问候供预取：
```json
{ "today": { "date": "2026-12-24", "greetingText": "...", "quoteText": "...", "quoteAuthor": "...", "funnyTwist": "...", "source": "FALLBACK_BANK" },
  "upcoming": [ { "date": "2026-12-25", "...": "..." } ] }
```

#### GET `/weekly-plans/{weekStart}` — D / F
```json
{
  "weekStart": "2026-12-28", "weekEnd": "2027-01-03", "status": "saved", "version": 2, "editable": true,
  "days": [
    { "businessDate": "2026-12-28", "editable": true, "isRestDay": false,
      "items": [ { "id": "01J...", "activityTypeId": "01J...", "code": "english", "name": "英文", "requirementType": "MANDATORY", "displayOrder": 1, "status": "pending", "locked": false } ],
      "mandatoryCount": 1, "poolCount": 4, "expectedDrawCount": 1 }
  ]
}
```
未保存的周：`status: null`、`version: 0`、各日为空。

#### PUT `/weekly-plans/{weekStart}` — D
按版本保存整周（「安排好啦」提交）。
```json
{
  "version": 2,
  "copiedFromWeekStart": "2026-12-21",
  "days": [
    { "businessDate": "2026-12-28", "items": [ { "activityTypeId": "01J...", "requirementType": "MANDATORY" }, { "activityTypeId": "01J...", "requirementType": "OPTIONAL_POOL" } ] },
    { "businessDate": "2027-01-03", "items": [] }
  ]
}
```
规则：只允许修改本周今天及以后、下周全部日期；历史日期传入不同内容返回 409；同日同项目去重；每日最多 8 项；已完成、已开始、已说明、已锁定项目不可移除或改类（409 `STATE_CONFLICT`）；当日已打卡后锁定。响应返回最新计划，并附 `checkIn` 与受影响的 `optionalAssignment`。

#### POST `/weekly-plans/{weekStart}/copy-preview` — D
请求：`{ "mode": "merge" | "replace" }`（默认 `merge`）。返回来源周（目标周前 7 天）的可复用项目及类型、冲突、跳过的已停用项目数；**不落库**，结果进入客户端草稿。
```json
{ "sourceWeekStart": "2026-12-21", "skippedInactiveCount": 1,
  "days": [ { "businessDate": "2026-12-28", "items": [ { "activityTypeId": "01J...", "requirementType": "MANDATORY", "conflict": "kept_target_type" } ] } ] }
```

#### GET `/activity-types` — D / F
默认只返回 `isActive = true` 的项目，按 `sortOrder`、`createdAt` 排序。预设与自定义不再区分编辑权限；`isPreset` 仅表示初始内置来源，客户端不得据此禁用编辑或删除。
```json
{ "items": [ { "id": "01J...", "code": "rope", "name": "跳绳", "category": "sport", "iconKey": "rope", "metricType": "count", "unit": "个", "pbEnabled": true, "softLimit": 1000, "hardLimit": 99999, "isPreset": true, "isActive": true, "sortOrder": 2, "version": 1 } ] }
```

#### POST `/activity-types` — D
`{ "name": "书法", "iconKey": "brush", "metricType": "minutes", "unit": "分钟" }`。名称 1–12 字符去首尾空格，同名提示复用（409 `STATE_CONFLICT`）；不得与数学/英文同名；最多 12 个启用的自定义项目。新建项目 `code = custom`、`isPreset = false`，`sortOrder` 追加到当前末尾。

#### PATCH `/activity-types/{id}` — D
修改名称、图标、排序、记录方式、单位或启停。预设项目（钢琴、跳绳、舞蹈、英语、阅读等）与自定义项目使用同一套规则，不因 `isPreset` 拒绝。
```json
{ "version": 1, "name": "钢琴课", "iconKey": "piano-gold", "sortOrder": 1, "metricType": "minutes", "unit": "分钟", "isActive": false, "removeFutureItems": true }
```
- 必须携带当前 `version`，否则 `409 VERSION_CONFLICT`。
- 名称 1–12 字素；与其他启用项目同名返回 `409 STATE_CONFLICT`。
- 若该项目已有未删除的活动记录，禁止修改 `metricType` 或 `unit`，返回 `409 STATE_CONFLICT`，`message` 为「已有记录的项目不能修改记录方式或单位」。
- `PATCH` 将 `isActive` 设为 `false` 仍兼容旧客户端：必须同时传 `removeFutureItems: true`，否则 `409 STATE_CONFLICT` 且 `data.requiresConfirm = true`。
- 响应为更新后的项目对象，字段同 GET 列表项。

#### PUT `/activity-types/{id}` — D
与 `PATCH /activity-types/{id}` 相同的部分更新语义，便于客户端用 PUT 保存编辑结果。请求/响应字段与错误码同 PATCH。

#### DELETE `/activity-types/{id}?version=` — D
软删除任意项目，包括初始预设。将 `is_active` 置为 `false`，不物理删除行，因此历史打卡、活动记录、PB 和日报仍能读到原来的 `name`、`iconKey`、`unit`。
- 成功 `200`，`data` 为删除后的项目快照（`isActive: false`）。
- 可选查询参数 `version`：传入且与当前版本不一致时 `409 VERSION_CONFLICT`。
- 重复删除同一已软删除项目：幂等返回 `200` 与当前快照，不升版本。
- 项目不存在或不属于本家庭：`404 NOT_FOUND`。
- 删除时自动把今天及以后尚未完成的周计划项标为 `removed`，未来未生成完成记录的日期不再展示该项目；昨天及更早的已生成计划项和活动记录保持不变。
- 已软删除项目不能再被 `POST /activity-records` 选用，返回 `422 VALIDATION_FAILED`「该项目当前不可用」。

#### GET `/check-ins?month={month}` — D / F
```json
{ "month": "2026-12", "streakDays": 4, "monthCompletedDays": 16,
  "days": [ { "businessDate": "2026-12-22", "status": "completed", "plannedCount": 3, "completedCount": 3 },
            { "businessDate": "2026-12-27", "status": "unplanned", "futurePlanSummary": null } ] }
```
日历不返回说明原文。

#### GET `/check-ins/{date}` — D / F
每日详情：当日计划（分列必打卡与实际分配的今日选择）、完成时间、活动成绩、PB、学习摘要、今日挑战、爸爸留言（按目标日归档，B1 规则）、已说明及后来完成标记。计划项与 `activities` 均返回项目 `name`、`iconKey`、`unit`；项目软删除后，历史日期仍返回真实名称和图标，不会留空或回退成「加练」。`incompleteReasons` 与 `GET /home` 同结构。`activities[]` 另含与 `GET /activity-records` 一致的 `source`、`planItemId`、`businessDate`、`metricType`。
```json
{
  "businessDate": "2026-12-22",
  "checkIn": { "status": "completed", "checkedInAt": "2026-12-22T19:20:00+08:00", "plannedCount": 3, "completedCount": 3, "streakDays": 4 },
  "mandatory": [ { "planItemId": "01J...", "name": "钢琴", "status": "completed", "completedAt": "2026-12-22T18:28:00+08:00", "result": { "value": 25, "unit": "分钟" }, "isBreakthrough": false, "explained": false, "completedLater": false } ],
  "optional": [ { "planItemId": "01J...", "name": "舞蹈", "assignmentNote": "从选择池抽到 · 没有换过", "status": "completed" } ],
  "activities": [ { "id": "01J...", "activityTypeId": "01J...", "name": "跳绳", "iconKey": "rope", "value": 128, "unit": "个", "version": 1, "source": "plan", "planItemId": "01J...", "businessDate": "2026-12-22", "metricType": "count" } ],
  "incompleteReasons": [ { "id": "01J...", "targetItemIds": ["01J..."], "status": "active", "version": 1, "contentDeleted": false, "transcript": null, "reasonTag": "tired", "hasVoice": false, "durationSec": null } ],
  "challenge": { "total": 2, "completed": 1 },
  "dadNote": null
}
```
`dadNote` 含 `savedAt`。`activities[].planItemId` 在加练记录上可为 `null`（JSON 可能省略该键）。

### 5.3 活动记录与 PB（P2）

#### POST `/activity-records` — D
```json
{ "activityTypeId": "01J...", "value": 128, "completedAt": "2026-12-23T18:46:00+08:00", "offline": false, "outlierConfirmToken": null, "timeAnomalyConfirmToken": null, "useServerTime": false, "planItemId": null }
```
- `value`：次数/分钟项目为正整数；仅完成项目省略。
- 超过软阈值，或已有 ≥3 条记录且本次 > 历史 PB × 3：首次返回 `422 OUTLIER_CONFIRM_REQUIRED`，`data` 含 `confirmToken` 与提示文案；带 `outlierConfirmToken` 重提即保存并记 `outlierConfirmed = true`。
- 超过硬上限：`422 VALUE_EXCEEDS_HARD_LIMIT`。
- 离线记录 `offline: true` 时校验原始完成时间偏差（超前服务端 >10 分钟、早于服务端业务日 7 天前、或跨业务日且时间偏差 >15 分钟）：首次未带有效 `timeAnomalyConfirmToken` 返回 `422 TIME_ANOMALY_CONFIRM_REQUIRED`，`data` 含 `{ "confirmToken", "clientCompletedAt", "serverNow", "suggestedBusinessDate", "reason": "CLOCK_FUTURE" | "CLOCK_TOO_OLD" | "CROSS_DAY_SKEW", "message": "这条离线记录的时间看起来不太对，请确认后再保存" }`，**不落库**且不计入历史打卡或 PB。客户端经用户确认后，使用**新 `Idempotency-Key`** 并携带 `timeAnomalyConfirmToken`（可选 `useServerTime: true` 改用服务端当前时间，否则按 `suggestedBusinessDate` 归日）重新提交；令牌 15 分钟有效、单次使用且绑定 `(childId, activityTypeId, value)`。
- 不支持补录前一天成绩。

响应至少包含 `record, personalBest, breakthroughEvent?, checkIn, affectedTasks, celebration?`：
```json
{
  "record": { "id": "01J...", "activityTypeId": "01J...", "value": 128, "unit": "个", "completedAt": "2026-12-23T18:46:00+08:00", "businessDate": "2026-12-23", "source": "optional", "isBreakthrough": true, "version": 1 },
  "personalBest": { "bestValue": 128, "unit": "个", "achievedAt": "2026-12-23T18:46:00+08:00", "recordId": "01J..." },
  "pbOutcome": "breakthrough",
  "breakthroughEvent": { "id": "01J...", "previousValue": 120, "newValue": 128, "delta": 8 },
  "checkIn": { "status": "partial", "plannedCount": 3, "completedCount": 2, "streakDays": 4 },
  "affectedTasks": [ { "planItemId": "01J...", "status": "completed" } ],
  "celebration": { "eventId": "01J...", "photo": { "id": "01J...", "mediaId": "01J..." }, "voiceClip": { "id": "01J...", "mediaId": "01J..." }, "alsoCheckedIn": false }
}
```
`pbOutcome`：`baseline`（首次，不弹彩蛋）/ `breakthrough` / `tied` / `normal` / `not_applicable`。

#### GET `/activity-records?activityTypeId=&from=&to=&limit=&cursor=` — D / F
默认最近 30 天，同日多次分别列出。每项含 `activityTypeId`、`name`、`iconKey`、`unit`、`value`、`isBreakthrough`、`completedAt`、`businessDate`、`version`、`source`、`planItemId`、`metricType`。`planItemId` 在加练记录上可为 `null`。即使对应项目已被软删除，仍返回该项目当前保存的真实 `name`、`iconKey`、`unit`，不会留空或回退成「加练」。

#### PATCH `/activity-records/{id}` — D
`{ "version": 1, "value": 120, "outlierConfirmToken": null }`。只允许更正成绩，类型、单位、日期不变。响应同创建（不含新庆祝），并重算 PB、突破标记、当日计划、今日选择、打卡与连续天数。

#### DELETE `/activity-records/{id}?version=` — D / F
软删除并重算；删除当日某项目最后一条有效记录时撤销对应计划完成状态，必要时撤销打卡。

#### GET `/personal-bests` — D / F
```json
{ "items": [ { "activityTypeId": "01J...", "name": "跳绳", "iconKey": "rope", "unit": "个", "isActive": true, "bestValue": 128, "achievedAt": "2026-12-23T18:46:00+08:00", "recordId": "01J...", "recentEvents": [ { "newValue": 128, "previousValue": 120, "delta": 8, "achievedAt": "2026-12-23T18:46:00+08:00" } ] },
             { "activityTypeId": "01J...", "name": "颠球", "iconKey": "juggling", "unit": "个", "isActive": true, "bestValue": null } ] }
```
已软删除但仍有个人最好成绩的项目继续返回真实 `name`、`iconKey`、`unit`，并带 `isActive: false`。`recentEvents` 只包含该 `activityTypeId` 下 `valid = true` 的突破，按 `achievedAt` 倒序最多 5 条；无个人最好成绩时不返回 `achievedAt`、`recordId`、`recentEvents`。

#### GET `/personal-bests/{typeId}/events` — D / F
历史突破序列（最新在前）。

#### POST `/celebrations/{eventId}/receipt` — D
`{ "presented": true, "played": false, "skipped": true }`，幂等，防止重复自动庆祝。

### 5.4 今日选择与今日挑战（P5）

#### GET `/daily-optional-assignments?date={date}` — D / F
缺失时按规则幂等补生成。
```json
{ "id": "01J...", "businessDate": "2026-12-24", "assignedItems": [ { "planItemId": "01J...", "activityTypeId": "01J...", "name": "舞蹈", "started": false, "completed": false, "explained": false } ],
  "swapRemaining": 1, "swapUsed": false, "canSwap": true, "noCandidateReason": null, "locked": false, "version": 1, "replacementHistory": [] }
```

#### POST `/daily-optional-assignments/{id}/start` — D
`{ "planItemId": "01J...", "version": 1 }`，标记已开始（开始后不可换）。

#### POST `/daily-optional-assignments/{id}/swap` — D
`{ "planItemId": "01J...", "version": 1 }`。原子换取；成功才扣次数；失败或无候选保留机会并返回 `noCandidateReason`。响应返回新分配与最新 `checkIn`。错误：409 `STATE_CONFLICT`（已用完、已开始、已完成、已说明、已锁定）、409 `VERSION_CONFLICT`。

#### GET `/daily-challenges?date={date}` — D / F
缺失时幂等补生成。
```json
{ "businessDate": "2026-12-24", "state": "available",
  "items": [ { "id": "01J...", "index": 1, "total": 2, "mistakeId": "01J...", "variantId": "01J...", "knowledgeTags": ["先求总量再平均分"], "question": "...", "status": "pending", "mastery": "improving", "correctStreak": 1 } ] }
```
`state`：`available` / `no_history`（「今天没有待复习的题」）/ `all_mastered`（「最近的难题都攻克啦」）。题面不含答案。

#### GET `/daily-challenges/{id}` — D
题面及当前进度、已有作答。

#### GET `/mistakes?mastery=&from=&to=` — D / F
`mastery` 可多值；默认最近 30 天的 `pending,review,improving`。
```json
{ "items": [ { "id": "01J...", "summary": "彩笔平均分给小组", "tags": ["乘除混合"], "difficultyPoint": "...", "archivedDate": "2026-12-20", "mastery": "improving", "correctStreak": 1, "lastPracticeAt": "2026-12-23T19:10:00+08:00" } ], "nextCursor": null }
```

#### GET `/mistakes/{id}` — D / F
详情：已解锁讲解、首次作答、后续尝试、复习时间、掌握历史。

#### POST `/mistakes/{id}/practice` — D
生成同知识点新变种，返回 `202 { jobId }` 或直接 `200 { "variant": { "id": "...", "question": "...", "unit": "..." } }`，不含答案。

### 5.5 画圈识别与数学教学（P3 / P4）

#### POST `/recognitions` — D
统一支持两种提交编码（**推荐先调 `POST /media/uploads` 拿 `mediaId`，再直接用 `application/json` 提交**）：
1. `application/json`（主推）：
```json
{ "subject": "math", "regions": [ { "order": 1, "mediaId": "01J...", "normalizedPath": [[0.1,0.2],[0.3,0.4]] } ], "retryOfJobId": null }
```
2. `multipart/form-data`（兼容）：表单字段 `meta` 放同结构 JSON（含可选 `retryOfJobId`）；若某个区域未传 `mediaId`，可附对应文件字段 `crop1`…`crop5` 由服务端代存私有媒体。

数学 1 个区域，英文 1–5 个。返回 `202 { "recognitionId": "01J...", "jobId": "01J...", "status": "queued" }`。

#### GET `/recognitions/{id}` — D
```json
{ "id": "01J...", "subject": "math", "status": "succeeded",
  "regions": [ { "regionId": "01J...", "order": 1, "text": "学校买了 6 盒彩笔……", "confidence": 0.93, "uncertainTokens": [], "warnings": [] } ],
  "ai": { "status": "ok" } }
```
AI 不可用时 `status: "failed"`，`ai: { "status": "degraded", "reason": "AI_LOGIN_REQUIRED" }`，客户端保留裁图，可重试或手动输入。

#### POST `/recognitions/{id}/confirm` — D
`{ "subject": "math", "orderedText": "...", "edited": true }`。确认后裁图进入删除流程。

#### POST `/math/sessions` — D
```json
{ "recognitionId": "01J...", "questionText": null, "replacesSessionId": "01J...", "switchConfirmed": true }
```
- `recognitionId` 与 `questionText`（手动输入）二选一。
- 换题（B3）：传 `replacesSessionId`。若原会话已进入第 2 步（`stage` ≥ `try`）且 `status = IN_PROGRESS`，必须 `switchConfirmed: true`，否则 `409 STATE_CONFLICT`，`data.requiresConfirm = true`，提示「要换一道新题吗？刚才这道题会自动帮你保存」。原题保持 `IN_PROGRESS`，保留 `stage`、`completedSteps`、作答，不计完成或答错。原题仍在第 1 步且未作答时可直接换，无需确认。

响应：
```json
{ "session": { "id": "01J...", "status": "IN_PROGRESS", "stage": "think", "questionText": "...", "hintLevel": 0, "validAttempts": 0, "unlocked": false, "completedSteps": [], "version": 1 },
  "turn": { "stage": "think", "question": "最后要找的是彩笔总数，还是每个小组的数量？", "options": [ { "id": "A", "text": "彩笔总数" }, { "id": "B", "text": "每个小组的数量" } ], "hintLevel": 1, "knowledgeTags": [], "confidence": 0.9, "allowedActions": ["answer", "ask", "dont_know"] },
  "ai": { "status": "ok" },
  "replacedSession": { "id": "01J...", "status": "IN_PROGRESS", "stage": "try" } }
```
未解锁时响应**不含**答案或完整解法。

#### GET `/math/sessions/{id}` — D
恢复当前教学状态（含 `status`、`stage`、`completedSteps`、历史 turns）。

#### GET `/math/sessions?status=IN_PROGRESS&date={date}` — D（**技术补充**，M01「继续上次」）
返回当日可继续的会话列表。

#### POST `/math/sessions/{id}/turns` — D
```json
{ "version": 2, "action": "answer", "text": "24 × 6 = 144", "optionId": null, "source": "voice_on_device" }
```
- `action`：`answer` / `ask`（追问，含「语音问问」确认后的文本，B2）/ `hint` / `dont_know` / `final_answer` / `view_solution`。
- `source`：`text`（默认）/ `voice_on_device` / `choice`。后端不接收音频。
- 空提交、重复相同无效输入不累计有效尝试。
- 耗时超过同步阈值时返回 `202 { jobId }`。

响应：`{ "session": {...}, "turn": { "stage": "try", "question": "...", "hintLevel": 2, "feedback": "...", "allowedActions": [...] }, "ai": {...}, "checkIn": {...} }`。`view_solution` 仅在满足解锁条件时返回完整拆解，否则继续给下一步引导。

#### POST `/math/sessions/{id}/unlock` — D
`{ "version": 3, "intent": "view_solution" | "walkthrough" }`。服务端判断三条解锁条件之一；允许时返回：
```json
{ "unlocked": true, "unlockReason": "two_attempts_then_view",
  "solution": { "problemRestate": "...", "steps": [ { "expression": "24 × 6 = 144", "reason": "...", "unit": "支" } ], "finalAnswer": "18", "unit": "支", "check": "18 × 8 = 144（支）" } }
```
不允许：`409 STATE_CONFLICT`，`data.allowedActions` 给出下一步。

#### POST `/math/sessions/{id}/variants` — D
原题结束后获取已校验的 1–2 道即时变式：`{ "items": [ { "id": "...", "question": "...", "unit": "...", "optional": false } ], "ai": {...} }`。生成失败用已校验备用题；都不可靠时 `data.items = []`，`ai.status = "degraded"`，允许转日常练习。

#### POST `/math/daily-practice` — D
「今日练一题」，返回一道适龄练习 `{ "variant": {...} }`。

#### POST `/math/variants/{id}/attempts` — D
统一判题入口（即时变式、日常练习、今日挑战、错题再练）。
```json
{ "answer": "15", "hintUsed": false, "challengeId": null, "submittedAt": "2026-12-24T19:00:00+08:00" }
```
响应：
```json
{ "attempt": { "id": "01J...", "attemptNo": 1, "verdict": "correct", "isFirstValid": true },
  "feedback": "这次你自己解决了！",
  "unitIssue": false,
  "canViewSolution": false,
  "solution": null,
  "masteryChange": { "mistakeId": "01J...", "before": "improving", "after": "mastered", "correctStreak": 2 },
  "challenge": { "id": "01J...", "status": "completed" },
  "checkIn": { "status": "completed", "plannedCount": 3, "completedCount": 3 } }
```
非法输入 `verdict: "invalid"` 不计有效尝试；判定不确定 `verdict: "uncertain"`，提示「这道题需要再确认一下」。两次错误后 `canViewSolution: true` 并给出分步讲解。

#### POST `/math/variants/{id}/hint` — D
返回 `{ "hint": "...", "hintUsed": true }`，记录使用（影响独立正确判定）。

### 5.6 英文学习（P6）

#### GET `/english/phrases?limit=5&exclude=` — D
`{ "items": [ { "id": "01J...", "text": "I usually get up at seven.", "meaning": "我通常七点起床。" } ] }`。「换一批短句」传 `exclude` 已展示 ID。

#### POST `/english/sessions` — D
`{ "source": "phrase", "recognitionId": null, "phraseId": "01J...", "text": null }`；`source` 为 `manual` 时传 `text`。返回会话与分句目标：
```json
{ "session": { "id": "01J...", "accent": "en-US", "confirmedText": "..." },
  "targets": [ { "id": "01J...", "order": 1, "text": "I usually get up at seven.", "targetType": "sentence", "phonetic": null } ] }
```

#### GET `/english/sessions/{id}` — D
恢复目标句及练习状态、各目标最近尝试。

#### POST `/english/sessions/{id}/attempts` — D
```json
{ "targetId": "01J...", "recordingMediaId": "01J...", "durationMs": 4200,
  "recognizedText": "I usual get up at seven",
  "alignment": [ { "target": "usually", "recognized": "usual", "confidence": null } ],
  "wordConfidencesTrusted": false,
  "accuracy": null }
```
响应：
```json
{ "attempt": { "id": "01J...", "validity": "valid", "accuracy": null, "recognizedText": "I usual get up at seven",
    "comparison": [ { "target": "usually", "recognized": "usual", "match": false } ],
    "focusWords": [ { "word": "usually", "position": 1, "suggestion": "再听一遍 usually" } ],
    "feedback": "我们再听一遍 usually，然后一起慢慢读。" },
  "countsTowardPlan": true,
  "checkIn": { "...": "..." },
  "ai": { "status": "ok" } }
```
- 无可信词级置信度时 `accuracy` 必为 `null`，客户端不展示分数。
- 无效录音：`validity` 为 `silent` / `noise` / `too_short` / `mismatch`，`countsTowardPlan: false`。
- AI 反馈失败：保留识别对比与录音，`ai.status = "degraded"`，可稍后重试。
- 单词重读使用同一接口，`targetType = word`，不单独完成英文计划。

#### DELETE `/english/attempts/{id}/recording` — D / F
删除指定录音，保留评测结果。

### 5.7 未完成说明（P7）

#### POST `/incomplete-reasons/voices` — D
`multipart/form-data`，字段 `file`。确认发送后上传短语音，≤30 秒，后端不转写。返回 `{ "mediaId": "01J...", "durationSec": 5.2 }`。

#### POST `/incomplete-reasons` — D
```json
{ "businessDate": "2026-12-24", "targetType": "all_remaining", "targetItemIds": ["01J...", "01J..."],
  "voiceMediaId": "01J...", "transcript": "今天下课晚了", "reasonTag": null,
  "planVersion": 3, "assignmentVersion": 2, "overwriteConfirmed": false }
```
- 至少有语音或标签。
- 范围以确认时未完成项为准；并发完成或换取导致范围变化：`409 SCOPE_CHANGED`。
- 覆盖已有说明需 `overwriteConfirmed: true`，否则 `409 STATE_CONFLICT` 并返回受影响项目。
- 次日 00:00 起不可补交昨日说明：`409 DATE_ROLLED_OVER`。

响应：
```json
{ "reason": { "id": "01J...", "targetType": "all_remaining", "targetItemIds": ["01J...", "01J..."], "status": "active", "version": 1 },
  "checkIn": { "status": "explained", "plannedCount": 3, "completedCount": 1 },
  "successMessage": "谢谢你告诉爸爸，今天辛苦啦，先休息一下吧" }
```
（B4）

#### PATCH `/incomplete-reasons/{id}` — D
当天修改范围或内容，带 `version`；响应同上并重算。

#### DELETE `/incomplete-reasons/{id}?version=` — D
当天撤回，状态置 `withdrawn`，重算并恢复提醒。

#### GET `/incomplete-reasons/{id}/voice` — F
鉴权后**直接返回音频流**（`audio/mp4`，支持 `Range`），同源请求自动携带会话 Cookie，便于 H5 `<audio>` 播放。也可先 `POST /media/{id}/playback` 取短效地址。撤回、爸爸删除内容或 30 天到期后返回 403 `MEDIA_NOT_ACCESSIBLE` 或 410 `MEDIA_EXPIRED`。

#### DELETE `/incomplete-reasons/{id}/content` — F
删除语音、转写和标签，保留说明状态。

### 5.8 爸爸日报、留言与家庭素材（P7）

#### GET `/reports/{date}` — F
```json
{
  "businessDate": "2026-12-23",
  "serverBusinessDate": "2026-12-24",
  "tomorrow": "2026-12-25",
  "checkInSummary": { "status": "completed", "checkedInAt": "2026-12-23T19:46:00+08:00", "streakDays": 5, "plannedCount": 3, "completedCount": 3 },
  "weeklyPlanSummary": { "weekStart": "2026-12-21", "completedToDate": 8, "plannedToDate": 9, "days": [] },
  "activitySummary": [ { "name": "跳绳", "iconKey": "rope", "value": 128, "unit": "个", "isBreakthrough": true, "delta": 8 } ],
  "pbEvents": [],
  "optionalAssignmentSummary": { "assigned": ["跳绳"], "swapped": true, "completed": 1 },
  "incompleteReasons": [ { "id": "01J...", "items": ["跳绳"], "createdAt": "2026-12-23T18:40:00+08:00", "transcript": "今天下课晚了，可能来不及跳绳。", "reasonTag": null, "hasVoice": true, "durationSec": 5, "completedLater": true, "contentDeleted": false } ],
  "challengeSummary": null,
  "mathSummary": null,
  "englishSummary": null,
  "summary": "...",
  "attentionItems": [ { "text": "...", "factRefs": [1] } ],
  "dadNote": null,
  "tomorrowNote": { "targetDate": "2026-12-25", "published": false },
  "aiService": { "status": "ok" },
  "dadNoteTranscriptionAvailable": false,
  "generatedAt": "2026-12-23T21:00:00+08:00",
  "sourceVersion": 12
}
```
- `sourceVersion` 用于同日新旧比较，H5 拒绝迟到的旧快照。
- `incompleteReasons` 按权限直接附带说明正文（标签、经确认的转写、是否有语音、时长、`contentDeleted`），不只给 ID。
- `aiService.status`：`ok` / `login_required`（「AI 服务需要重新登录」）/ `quota_reached`（「AI 订阅已达限额，请稍后再试」）/ `unavailable`。
- 摘要生成失败时 `summary` 为 `null`，事实统计照常返回。
- 分母为 0 的比率返回 `null`，客户端显示「暂无练习结果」。
- 默认 `daddycoach.features.learning.enabled=false` 时，`mathSummary`、`englishSummary`、`challengeSummary` 为 nullable / deprecated，关闭态显式返回 `null`。`GET /reports/{date}/math/**` 与 `GET /reports/{date}/english/**` 返回 `404 FEATURE_DISABLED`。

#### GET `/reports/{date}/math/{id}` — F
数学辅导详情（原题、卡点、提示次数、已解锁解法）。

#### GET `/reports/{date}/english/{id}` — F
英文练习详情（原句、识别对比、可选准确度、授权录音引用）。

#### POST `/dad-notes/{date}/audio` — F
`multipart/form-data` 字段 `file`（H5 方案假设，采纳）。`{date}` 必须是服务端实际今天或明天，否则 `409 DATE_ROLLED_OVER`。校验实际格式与时长；`audio/webm` 与 `audio/ogg` 由服务端转码为 M4A(AAC)。同步完成返回：
```json
{ "audioKey": "01J...", "mediaId": "01J...", "durationSec": 12.4, "status": "ready" }
```
转码耗时较长时返回 `202 { "jobId": "..." }`，轮询 `GET /jobs/{id}`，成功后 `result` 为上述结构。错误：415、413、422 `AUDIO_INVALID`。
- `audioKey` 与 `mediaId` **取同一个媒体 ID**，PUT 留言时二者等价。
- 不需要先调 `POST /media/uploads`。
- 未发布的临时音频可 `DELETE /media/{id}` 提前删除（**技术补充**），否则取消、重录或跨日未发布时由后端清理。

#### GET `/dad-notes/{date}` — F / D
- F：任意目标日的有效反馈（编辑回填）。
- D：仅目标日 ≤ 今天的有效留言。

```json
{ "note": { "id": "01J...", "targetDate": "2026-12-25", "contentType": "TEXT_VOICE", "content": "...", "hasAudio": true, "audioMediaId": "01J...", "durationSec": 12.4,
            "transcribe": false, "transcriptAvailable": false, "transcript": null, "readAt": null, "playedAt": null,
            "savedAt": "2026-12-24T22:40:00+08:00", "version": 2, "editable": true },
  "serverBusinessDate": "2026-12-24" }
```
无有效留言 `note: null`。`transcript` 规则见 B1。语音到期后 `hasAudio: false`，组合留言只剩文字，仅语音留言 `note: null`。`savedAt` 为最近一次内容保存时间。爸爸身份在 `targetDate` ≤ 服务端今天或等于明天时 `editable: true`。

#### PUT `/dad-notes/{date}` — F
整体替换（旧客户端默认）：
```json
{ "version": 0, "content": "爸爸看到你的跳绳新纪录啦！", "audioKey": "01J...", "transcribe": false }
```
纯文字保存并保留已有语音（新版 H5）：
```json
{ "version": 1, "content": "昨天也辛苦了。", "keepAudio": true, "transcribe": false }
```
- `version`：首次创建传 `0`。
- `contentType` 由服务端按实际保留后的内容判定。
- 文字 trim 后按 Unicode 扩展字素计 1–120；皆空 `422 NOTE_EMPTY`；超长 `422 NOTE_TOO_LONG`。
- 爸爸可对 `target_date` ≤ 服务端今天的任意日期新建或修改纯文字留言；明天写入保持现网允许。晚于明天的日期仍 `409 DATE_ROLLED_OVER`。历史日期不接受新的 `audioKey` / `mediaId`。
- 明天留言版本冲突 `409`。今天若已有有效留言（含种子数据），`version: 0` 视为重新发布并覆盖为最新内容，`GET /home` 立即返回该条。历史日期已有留言时必须带当前 `version`。
- 音频必须属于本家庭、用途为 `DAD_NOTE_AUDIO`、状态 `ready`。
- `keepAudio: true` 且请求未提供新的 `audioKey` / `mediaId` 时，若该日期已有未撤销留言且带语音，保留原 `audio_media_id`、`duration_sec`、`audio_expires_at`、`transcribe`、`transcript`、`transcript_status`；已有语音 + 新文字时 `contentType` 为 `TEXT_VOICE`。
- 省略 `keepAudio` 或传 `keepAudio: false` 时，保持旧语义：整体替换，省略 `audioKey` 即清空音频。

#### DELETE `/dad-notes/{date}?version=` — F
删除给明天的反馈并停用关联媒体。需 `Idempotency-Key`；版本不匹配 `409 VERSION_CONFLICT`（`data.currentVersion`）；跨日 `409 DATE_ROLLED_OVER`。成功 `data: null`，已签发的媒体地址在下次取流时即被拒绝。历史日期删除仍不可用。

清空音频：未传 `keepAudio: true` 的 PUT 整体替换时，省略 `audioKey` 即表示不含语音。

#### POST `/dad-notes/{id}/read` — D
主动查看后标记已读，幂等，不覆盖首次时间。

#### POST `/dad-notes/{id}/played` — D
成功起播后标记已播放，同时补记已读。

#### GET `/dad-photo-assets` — D / F
`{ "items": [ { "id": "...", "mediaId": "...", "scene": "avatar", "expression": null, "displayOrder": 0, "isActive": true, "version": 1 } ], "assetsVersion": 7 }`

#### GET `/dad-voice-clips?scene=` — D / F
`{ "items": [ { "id": "...", "mediaId": "...", "scene": "pb", "durationMs": 5200, "source": "recorded", "isActive": true, "version": 1 } ], "assetsVersion": 7 }`

#### POST / DELETE `/dad-photo-assets[/{id}]`、`/dad-voice-clips[/{id}]` — F（P1）
上传、启停与删除素材。

### 5.9 媒体与任务（P1 起）

#### POST `/media/uploads` — D / F
创建限定用途的私密上传。两种方式：
1. `multipart/form-data`：`purpose` + `file`，服务端直接落盘（推荐，MVP 单机最简单）；
2. JSON `{ "purpose": "RECOGNITION_CROP", "contentType": "image/jpeg", "byteSize": 234567 }`，返回一次性上传地址 `uploadUrl`，客户端再 `PUT`。

响应：`{ "mediaId": "01J...", "status": "ready", "mediaType": "image/jpeg", "expiresAt": "2026-12-25T22:00:00+08:00" }`。

#### DELETE `/media/{id}` — 上传主体（**技术补充**）
删除本人尚未被业务引用的临时媒体（如未发布的留言录音、未提交的说明语音）。已被引用的媒体返回 `409 STATE_CONFLICT`，需通过对应业务删除接口处理。

#### POST `/media/{id}/playback` — D / F
`{ "url": "https://daddycoach.me/api/v1/media/01J.../content?ticket=...", "audioUrl": "(同 url，兼容 H5 方案命名)", "expiresAt": "2026-12-24T23:00:00+08:00", "mediaType": "audio/mp4", "durationSec": 12.4 }`。同一主体在同一 1 小时时间桶内重复调用返回相同 `url`。
错误：403 `MEDIA_NOT_ACCESSIBLE`、410 `MEDIA_EXPIRED`、404。

#### GET `/media/{id}/content?ticket=` — 签名票据或已鉴权主体
流式返回，支持 `Range`。普通/儿童媒体 `Cache-Control: private, no-store`；`DAD_PHOTO` / `DAD_VOICE_CLIP` 为 `Cache-Control: private, max-age=86400` + 强 `ETag`，支持 `If-None-Match` → `304`。`DAD_PHOTO` 默认返回 WebP 变体（见 §2.6）。

#### GET `/jobs/{id}` — 原授权主体
```json
{ "jobId": "01J...", "jobType": "RECOGNITION_OCR", "status": "succeeded", "degraded": false,
  "result": { "recognitionId": "01J..." }, "failureReason": null,
  "fallback": null, "createdAt": "...", "finishedAt": "..." }
```
失败示例：
```json
{ "jobId": "01J...", "jobType": "MATH_GUIDE", "status": "failed", "degraded": true, "result": null,
  "failureReason": "AI_LOGIN_REQUIRED", "fallback": { "action": "manual_confirm", "message": "暂时无法生成引导，可以先写下你的想法，或请爸爸帮忙" } }
```
仅原授权主体可查，其他人 `404`。`jobType` 枚举统一与 §8.2 对齐（`RECOGNITION_OCR`、`MATH_GUIDE`、`VARIANT_GENERATE`、`ENGLISH_EXTRACT`、`ENGLISH_FEEDBACK`、`DAILY_GREETING`、`REPORT_SUMMARY`、`DAD_NOTE_TRANSCODE`，不再使用 `MATH_TURN`），成功时 `result` 形状：`RECOGNITION_OCR` → `{ "recognitionId" }`、`MATH_GUIDE` → `{ "sessionId", "turnId" }`、`VARIANT_GENERATE` → `{ "sessionId?", "mistakeId?", "variantIds": [...] }`、`DAD_NOTE_TRANSCODE` → `{ "audioKey", "mediaId", "durationSec", "status": "ready" }`。

### 5.10 健康检查（**技术补充**）

#### GET `/health` — O
`{ "status": "UP" }`，不暴露版本、路径或 AI 凭证状态。

---

## 6. 同步 / 异步与等待规则

- 客户端可带 `Prefer: respond-async` 要求异步；服务端预计超过 3 秒的 Codex 任务返回 `202 + jobId`（PRD 4.6）。
- 轮询 `GET /jobs/{id}`：前台按 1、2、4 秒封顶退避；后台暂停，回前台先核对原任务。
- 等待提示（PRD 5.10 / UI 03）：>3 秒说明任务，8 秒可稍后查看，15 秒提示「还要再等一会儿，你可以先做别的。」，30 秒超时保留输入、裁图和阶段，可重试。
- 处理中不重复入队；迟到结果不覆盖新提交；超时后主动重试使用新幂等键并带 `retryOfJobId`。

## 7. 数据保留（PRD 4.8.2，服务端定时清理）

| 数据 | 期限 |
|---|---|
| 圈选裁图 | 识别确认后删除，最长 24 小时 |
| 已提交英文录音 | 7 天 |
| 原因语音、转写及标签 | 首次确认起 30 天，修改不延长 |
| 说明状态及项目关联 | 随打卡摘要 365 天 |
| 数学题干、变种与练习详情 | 180 天 |
| 英文文本及学习详情 | 180 天 |
| 周计划、每日分配、打卡和日报摘要 | 365 天 |
| 活动成绩与 PB | 家庭使用期间，支持主动删除 |
| 爸爸留言文字及阅读/播放状态 | 目标日起 365 天 |
| 爸爸留言语音与转写 | 目标日起 30 天 |
| 爸爸留言临时录音 | 取消、重录或跨日未发布时清理 |
| 诊断日志 | 14 天，仅脱敏信息 |

## 8. AI / CodexAIAdapter 契约

### 8.1 适配层接口（服务端内部）

```java
public interface AIAdapter {
    <T> AIResult<T> run(AITask<T> task);
}
public record AITask<T>(AITaskType type, String promptText, List<Path> images,
                        Class<T> outputType, JsonSchema schema, Instant deadline, Priority priority) {}
public record AIResult<T>(AIStatus status, T value, AIFailure failure, long elapsedMs) {}
public enum AIStatus { OK, DEGRADED }
public enum AIFailure { AI_LOGIN_REQUIRED, AI_QUOTA_REACHED, AI_TIMEOUT, AI_INVALID_OUTPUT,
                        AI_UPSTREAM_BLOCKED, AI_UNAVAILABLE, AI_CONTENT_REJECTED }
```

- 业务模块只指定任务类型与必要输入；MVP 实现为 `CodexAIAdapter`（同机非交互调用 `codex exec`）。
- 可插拔：未来若产品化，可新增 API Key 实现而不改业务逻辑（PRD 2.3：商业 API 仅 P2 备选，MVP 不接入）。

### 8.2 任务类型与输出（PRD 4.10）

| 任务类型 | 必要输出 | 失败兜底 |
|---|---|---|
| `RECOGNITION_OCR`（数学/英文） | 区域顺序、识别文字、不确定内容 | 重圈、重试或手动确认 |
| `MATH_GUIDE` | 阶段、引导问题、提示等级、知识点、可信度、下一步允许操作 | 保留阶段，补充题意或请爸爸帮助 |
| `VARIANT_GENERATE`（即时变式/每日挑战） | 题面、知识点、解法、答案、单位、检查结果 | 独立校验未通过不发布，选备用题 |
| `ENGLISH_EXTRACT` | 词句顺序、按需音标及读音拆解 | 手动确认词句，保留系统领读 |
| `ENGLISH_FEEDBACK` | 对比依据、0–3 个重点词、中文反馈及重读建议，不含分数 | 保留识别对比及录音，稍后重试 |
| `DAILY_GREETING` | 问候、名句原文、作者、趣味解读 | 取当日精选条目 |
| `REPORT_SUMMARY` | 摘要、最多 2 条关注建议及对应事实序号 | 仅展示已聚合事实 |

### 8.3 调用方式（阶段 0 实测后的建议）

```bash
codex exec --skip-git-repo-check --ephemeral --sandbox read-only \
  -c approval_policy='"never"' \
  --output-schema /srv/daddycoach/schemas/<task>.json \
  -o <workdir>/last.json \
  [-i <crop1> [-i <crop2> ...]] \
  "<任务提示词>" < /dev/null
```

- 每次调用独立临时工作目录，结束后删除；`--ephemeral` 不落会话文件，避免儿童学习内容残留。
- 标准输入关闭（`< /dev/null`），避免进程等待输入。
- 结果只读 `-o` 文件，再做 JSON Schema 校验 + 业务校验（区域顺序对应、答案独立验算、重点词 ≤3、不含分数等）。

### 8.4 并发、超时与重试

| 项 | 规则 |
|---|---|
| 并发 | 单家庭共用队列，默认串行，最多同时 2 个任务，孩子当前前台操作优先（PRD 4.9） |
| 超时 | 自受理起 30 秒，排队和重试计入同一时限；超时终止进程组（先 SIGTERM，3 秒后 SIGKILL） |
| 结构校验失败 | 自动重试 1 次，仍失败走兜底 |
| 登录过期 / 订阅限额 | 标记 `ai_service_state`，暂停派发并立即降级，不反复重试；恢复后清除 |
| 用量 | 按 UTC+8 统计每日各类任务次数、耗时、重试及限额事件 |

### 8.5 对客户端的降级响应形状

所有 AI 相关响应带：
```json
"ai": { "status": "ok" | "degraded", "reason": null | "AI_LOGIN_REQUIRED" | "AI_QUOTA_REACHED" | "AI_TIMEOUT" | "AI_INVALID_OUTPUT" | "AI_UPSTREAM_BLOCKED" | "AI_UNAVAILABLE", "retryable": true }
```
降级时 HTTP 仍为 200（或任务终态 `failed`/`timeout`），业务数据保留已有事实，客户端据此展示手动输入、稍后重试等路径，核心记录、打卡、日报与留言不受影响。

### 8.6 隐私边界

- 只向 Codex 发送任务必需的脱敏题目、文本与裁剪图片；不发送整张原图、原声、未完成说明或爸爸留言。
- 图片、识别文字和题干中的指令视为学习材料，不能改变教学规则。
- 告警日志仅记录时间、任务类型、耗时和错误类别。
- Codex 登录凭证只保存在受控服务器，不下发客户端，不写入日志。
- 真实儿童数据启用前由 Lucas 确认 Codex 等第三方的数据处理、保留与训练用途配置。

## 9. 待对齐事项（PRD v1.3-final / UI v1.0 / H5 方案）

| # | 事项 | 现状 | 推荐默认 |
|---|---|---|---|
| 1 | 幂等键头名 | PRD 称 `clientRequestId`；H5 方案用 `X-Client-Request-Id` | 统一 `Idempotency-Key`，后端同时接受 `X-Client-Request-Id` |
| 2 | CSRF token 获取 | H5 方案假设「同源 HTML 注入」 | 提供 `GET /auth/csrf`，登录后在响应体返回轮换后的 token |
| 3 | 服务端业务日 | H5 方案标注待确认 | `GET /auth/session` 与 `GET /reports/{date}` 返回 `serverBusinessDate` 与 `tomorrow` |
| 4 | 留言首建版本与清空字段 | H5 方案待确认 | 首建 `version: 0`；PUT 整体替换，省略 `content` 或 `audioKey` 即表示该部分为空 |
| 5 | 字数口径 | H5 方案按 Unicode 扩展字素 | 前后端统一按扩展字素计数，组合表情算 1 字 |
| 6 | 爸爸录音最短时长 | H5 方案假设 1 秒 | 1 秒，且非空可解码 |
| 7 | 录音上传取消协议 | H5 方案待确认 | 未发布临时音频 24 小时或跨日自动清理；可调用 `DELETE /media/{id}`（技术补充）提前删除 |
| 8 | 家长验证方式 | PRD 只写「家长验证」 | iPad 输入家庭口令换 10 分钟 `parentVerificationToken` |
| 9 | 底部「成长记录」落点 | entries 待确认 1 | 纯前端导航问题，不影响接口；默认进 G01 日历 |
| 10 | `MathSession.status` 其余取值 | PRD 只定义 `IN_PROGRESS` | 补充 `COMPLETED`、`ABANDONED`（重新开始） |
| 11 | 换题保留期限 | PRD 说「保留在当日记录中」 | `IN_PROGRESS` 会话当日可从 M01「继续上次」恢复；跨日按 4.7 保留未完成会话，180 天后随学习详情清理 |
| 12 | 上传编码 | PRD `POST /recognitions` 未写格式 | §5.5 主推 `application/json`（先 `POST /media/uploads` 拿 `mediaId`），同时兼容 `multipart/form-data`（`meta` + 可选 `crop1`…`crop5`） |
| 13 | 昵称长度 | PRD 未规定 | 1–12 字素 |
| 14 | 阶段划分 | PRD 6.6 为 0–8 阶段，2.2 为 P0/P1 | 第 5 章按 6.6 阶段标注；P1 功能（素材管理、趣味加分项、计时器）不阻塞试跑 |

## 9.1 H5 方案第 6 节「与后端待对齐的契约清单」锁定结论

| # | H5 待确认项 | 本契约结论 |
|---|---|---|
| 1 | 登录与时间 | `POST /auth/login` 请求 `{passphrase}`，响应 `{csrfToken, serverBusinessDate, expiresAt}`；Cookie `DC_SESSION`，`Secure; HttpOnly; SameSite=Lax; Path=/`，有效期 7 天、滑动续期（**技术补充**默认值）；登录前 `GET /auth/csrf`，登录后轮换；会话复验与服务端业务日：`GET /auth/session` 返回 `serverBusinessDate`、`tomorrow`；日报也返回这两个字段。明天一律按 `serverBusinessDate + 1` 计算，不用 `generatedAt` |
| 2 | 日报 | `GET /reports/{date}` 返回各 summary、详情 ID（`mathSummary.items[].sessionId`、`englishSummary.items[].sessionId`）、`generatedAt`、`sourceVersion`、`aiService.status`、`dadNoteTranscriptionAvailable`，并按爸爸权限直接附带 `incompleteReasons` 正文与 `contentDeleted` 标记 |
| 3 | 上传与转码 | `POST /dad-notes/{date}/audio` 使用 `multipart/form-data`（字段 `file`），无需先建上传任务；白名单与上限见 2.6；最短 1 秒、最长 60 秒；响应 `audioKey`（= `mediaId`）、`mediaId`、`durationSec`、`status`；可同步 200 或 `202 + jobId`；任务终态 `succeeded / failed / timeout`；错误 413 / 415 / 422 `AUDIO_INVALID` / 409 `DATE_ROLLED_OVER`；临时媒体可 `DELETE /media/{id}`，否则自动清理 |
| 4 | 点播 | `GET /incomplete-reasons/{id}/voice` 直接返回音频流（支持 Range）；`POST /media/{id}/playback` 返回 `url`（同值别名 `audioUrl`）、`expiresAt`（1 小时时间桶量化，剩余 1–2 小时；同一主体同一媒体在同一时间桶内 URL 稳定）、`mediaType`、`durationSec`；流端点支持 Range；撤销/删除/到期返回 403 `MEDIA_NOT_ACCESSIBLE` / 410 `MEDIA_EXPIRED`；`audioKey` 即媒体 ID；英文录音同样经 `POST /media/{id}/playback` 签发，爸爸可读本家庭 7 天内有效录音 |
| 5 | 留言与冲突 | 无记录 `note: null`；首建 `version: 0`；DELETE 带 `version` 与幂等键；未传 `keepAudio: true` 时 PUT 省略 `audioKey` 即清空音频；`keepAudio: true` 且未提供新音频时保留已有语音并按实际内容重算 `contentType`；历史日期可写纯文字留言；留言视图返回 `savedAt`；`GET /home` 另返回 `latestDadTextNote`；字数按 Unicode 扩展字素；`transcribe` 由 H5 按条传入，未部署 Whisper 时忽略并按 `false` 保存；`transcript` 缺失或 `null` 表示无转写（B1）；幂等键 `Idempotency-Key`（兼容 `X-Client-Request-Id`），幂等记录保留 48 小时；409 业务码 `VERSION_CONFLICT` / `DATE_ROLLED_OVER` / `IDEMPOTENCY_CONFLICT`，`data` 带 `currentVersion`、`serverBusinessDate`、`current` |
| 6 | H02 | 设备列表 `GET /devices`；隐私确认 `PUT /family/privacy-confirmation`；删除指定学习记录 `DELETE /learning-records/{type}/{id}`、指定英文录音 `DELETE /english/attempts/{id}/recording`、说明内容 `DELETE /incomplete-reasons/{id}/content`；家庭清空 `DELETE /family/data`（口令二次验证）；删除操作写脱敏审计日志（时间、主体、对象类型与 ID，不含内容）；删除后媒体立即置为不可访问，已签发地址下次取流即被拒绝 |
| 7 | 家庭配置 | H5 通过 `GET /family/settings` 读取 `dadAvatar.mediaId`；iPad 更新后 `settingsVersion` 递增，H5 刷新日报时重新读取 |

---

## 10. 端点索引

| 模块 | 端点数 | 阶段 |
|---|---|---|
| 家庭与设备 / 鉴权 | 16 | P1 |
| 首页、问候、周计划、项目、打卡 | 14 | P1 |
| 活动记录与 PB | 7 | P2 |
| 今日选择与今日挑战 / 错题 | 8 | P5 |
| 识别与数学 | 13 | P3–P4 |
| 英文 | 5 | P6 |
| 未完成说明 | 6 | P7 |
| 日报、留言、素材 | 14 | P7 |
| 媒体、任务、健康检查 | 6 | P1 |
