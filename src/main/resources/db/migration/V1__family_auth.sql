CREATE TABLE family (
  id                              VARCHAR(26) PRIMARY KEY,
  name                            VARCHAR(64)  NOT NULL,
  timezone                        VARCHAR(32)  NOT NULL DEFAULT 'Asia/Shanghai' CHECK (timezone = 'Asia/Shanghai'),
  passphrase_hash                 VARCHAR(255) NOT NULL,
  privacy_confirmed_at            TIMESTAMPTZ,
  dad_avatar_id                   VARCHAR(26),
  dad_photo_ids                   JSONB NOT NULL DEFAULT '[]',
  encouragement_clip_ids_by_scene JSONB NOT NULL DEFAULT '{}',
  settings_version                INT NOT NULL DEFAULT 1,
  privacy_confirmed_by            VARCHAR(8),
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
  device_id    VARCHAR(64) NOT NULL,
  token_digest CHAR(64)    NOT NULL UNIQUE,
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
