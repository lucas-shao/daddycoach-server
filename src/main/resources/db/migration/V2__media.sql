CREATE TABLE media_asset (
  id            VARCHAR(26) PRIMARY KEY,
  family_id     VARCHAR(26) NOT NULL REFERENCES family(id),
  child_id      VARCHAR(26) REFERENCES child_profile(id),
  storage_key   VARCHAR(255) NOT NULL UNIQUE,
  media_type    VARCHAR(64)  NOT NULL,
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
