CREATE TABLE incomplete_reason (
  id                 VARCHAR(26) PRIMARY KEY,
  child_id           VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  business_date      DATE NOT NULL,
  target_type        VARCHAR(16) NOT NULL CHECK (target_type IN ('single','all_remaining')),
  target_item_ids    JSONB NOT NULL,
  voice_asset_id     VARCHAR(26) REFERENCES media_asset(id),
  duration_sec       NUMERIC(5,2) CHECK (duration_sec IS NULL OR duration_sec <= 30),
  transcript         TEXT,
  reason_tag         VARCHAR(24) CHECK (reason_tag IN ('late_class','lots_of_homework','tired')),
  status             VARCHAR(12) NOT NULL DEFAULT 'active' CHECK (status IN ('active','withdrawn','superseded')),
  expires_at         TIMESTAMPTZ NOT NULL,
  content_deleted_at TIMESTAMPTZ,
  version            INT NOT NULL DEFAULT 1,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_reason_child_date ON incomplete_reason(child_id, business_date);

CREATE TABLE incomplete_reason_item (
  reason_id    VARCHAR(26) NOT NULL REFERENCES incomplete_reason(id),
  plan_item_id VARCHAR(26) NOT NULL REFERENCES weekly_plan_item(id),
  active       BOOLEAN NOT NULL DEFAULT true,
  PRIMARY KEY (reason_id, plan_item_id)
);
CREATE UNIQUE INDEX ux_reason_item_active ON incomplete_reason_item(plan_item_id) WHERE active;
