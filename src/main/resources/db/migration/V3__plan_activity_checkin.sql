CREATE TABLE activity_type (
  id          VARCHAR(26) PRIMARY KEY,
  family_id   VARCHAR(26) NOT NULL REFERENCES family(id),
  code        VARCHAR(16) NOT NULL CHECK (code IN ('piano','dance','rope','juggling','math','english','custom')),
  name        VARCHAR(24) NOT NULL,
  category    VARCHAR(12) NOT NULL CHECK (category IN ('interest','sport','learning','custom')),
  icon_key    VARCHAR(32) NOT NULL,
  metric_type VARCHAR(12) NOT NULL CHECK (metric_type IN ('count','minutes','completion','learning')),
  unit        VARCHAR(8),
  pb_enabled  BOOLEAN NOT NULL,
  soft_limit  INT,
  hard_limit  INT,
  is_preset   BOOLEAN NOT NULL DEFAULT false,
  is_active   BOOLEAN NOT NULL DEFAULT true,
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
  replacement_history JSONB NOT NULL DEFAULT '[]',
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
  time_unconfirmed  BOOLEAN NOT NULL DEFAULT false,
  is_breakthrough   BOOLEAN NOT NULL DEFAULT false,
  version           INT NOT NULL DEFAULT 1,
  deleted_at        TIMESTAMPTZ,
  server_seq        BIGSERIAL,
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
