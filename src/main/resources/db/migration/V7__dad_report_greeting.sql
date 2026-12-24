CREATE TABLE dad_note (
  id             VARCHAR(26) PRIMARY KEY,
  child_id       VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  target_date    DATE NOT NULL,
  content_type   VARCHAR(10) NOT NULL CHECK (content_type IN ('TEXT','VOICE','TEXT_VOICE')),
  content        VARCHAR(600),
  audio_media_id VARCHAR(26) REFERENCES media_asset(id),
  duration_sec   NUMERIC(5,2) CHECK (duration_sec IS NULL OR duration_sec <= 60),
  transcribe     BOOLEAN NOT NULL DEFAULT false,
  transcript     TEXT,
  transcript_status VARCHAR(12),
  published_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  read_at        TIMESTAMPTZ,
  played_at      TIMESTAMPTZ,
  revoked_at     TIMESTAMPTZ,
  audio_expires_at TIMESTAMPTZ,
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
  attention_items             JSONB NOT NULL DEFAULT '[]',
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
  combo_hash    CHAR(64) NOT NULL,
  source        VARCHAR(16) NOT NULL CHECK (source IN ('CODEX','FALLBACK_BANK')),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (family_id, greeting_date)
);

CREATE TABLE greeting_fallback_bank (
  id            VARCHAR(26) PRIMARY KEY,
  seq           INT NOT NULL UNIQUE,
  greeting_text TEXT NOT NULL,
  quote_text    TEXT NOT NULL,
  quote_author  VARCHAR(64) NOT NULL,
  funny_twist   TEXT NOT NULL,
  combo_hash    CHAR(64) NOT NULL
);

CREATE TABLE job (
  id              VARCHAR(26) PRIMARY KEY,
  family_id       VARCHAR(26) NOT NULL REFERENCES family(id),
  principal_type  VARCHAR(8)  NOT NULL,
  principal_id    VARCHAR(26) NOT NULL,
  job_type        VARCHAR(32) NOT NULL,
  status          VARCHAR(10) NOT NULL DEFAULT 'queued' CHECK (status IN ('queued','running','succeeded','failed','timeout')),
  priority        SMALLINT NOT NULL DEFAULT 5,
  input_ref       JSONB,
  result          JSONB,
  failure_reason  VARCHAR(32),
  degraded        BOOLEAN NOT NULL DEFAULT false,
  retry_of_job_id VARCHAR(26) REFERENCES job(id),
  deadline_at     TIMESTAMPTZ NOT NULL,
  started_at      TIMESTAMPTZ,
  finished_at     TIMESTAMPTZ,
  created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_job_queue ON job(status, priority, created_at);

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

INSERT INTO ai_service_state (id, status) VALUES (1, 'ok')
ON CONFLICT (id) DO NOTHING;
