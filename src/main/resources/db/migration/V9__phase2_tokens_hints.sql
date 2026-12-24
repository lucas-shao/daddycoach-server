-- Phase 2: offline time-anomaly confirm tokens and variant hint usage.
-- Do not edit V1–V8.

CREATE TABLE time_anomaly_token (
  token                    VARCHAR(64) PRIMARY KEY,
  child_id                 VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  activity_type_id         VARCHAR(26) NOT NULL REFERENCES activity_type(id),
  value                    INT,
  client_completed_at      TIMESTAMPTZ NOT NULL,
  suggested_business_date  DATE NOT NULL,
  reason                   VARCHAR(24) NOT NULL CHECK (reason IN ('CLOCK_FUTURE','CLOCK_TOO_OLD','CROSS_DAY_SKEW')),
  expires_at               TIMESTAMPTZ NOT NULL,
  consumed_at              TIMESTAMPTZ,
  created_at               TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_time_anomaly_expiry ON time_anomaly_token(expires_at) WHERE consumed_at IS NULL;

CREATE TABLE math_variant_hint (
  variant_id  VARCHAR(26) PRIMARY KEY REFERENCES math_practice_variant(id),
  child_id    VARCHAR(26) NOT NULL REFERENCES child_profile(id),
  used_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
