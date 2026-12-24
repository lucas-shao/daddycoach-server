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
  validity        VARCHAR(16) NOT NULL,
  accuracy        SMALLINT CHECK (accuracy IS NULL OR accuracy BETWEEN 0 AND 100),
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

CREATE TABLE english_phrase (
  id      VARCHAR(26) PRIMARY KEY,
  text    TEXT NOT NULL,
  meaning TEXT NOT NULL,
  level   SMALLINT NOT NULL DEFAULT 4,
  active  BOOLEAN NOT NULL DEFAULT true
);
