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
  ai_turns              INT NOT NULL DEFAULT 0,
  declared_stuck        BOOLEAN NOT NULL DEFAULT false,
  unlocked_at           TIMESTAMPTZ,
  unlock_reason         VARCHAR(32),
  solution              JSONB,
  replaced_by_session_id VARCHAR(26) REFERENCES math_session(id),
  version               INT NOT NULL DEFAULT 1,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_math_session_child_date ON math_session(child_id, business_date, status);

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
  source_question_id VARCHAR(26) NOT NULL,
  source_kind        VARCHAR(16) NOT NULL,
  summary            TEXT,
  tags               JSONB NOT NULL DEFAULT '[]',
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
  answer_spec       JSONB NOT NULL,
  solution          JSONB,
  hint              TEXT,
  unit              VARCHAR(16),
  knowledge_tags    JSONB NOT NULL DEFAULT '[]',
  fingerprint       CHAR(64) NOT NULL,
  verified          BOOLEAN NOT NULL DEFAULT false,
  is_backup         BOOLEAN NOT NULL DEFAULT false,
  content_expires_at TIMESTAMPTZ,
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
