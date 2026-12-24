-- Phase 3: English phrases, audit log, retention helpers, content_deleted flag.
-- Do not edit V1–V9.

ALTER TABLE english_practice_session DROP CONSTRAINT IF EXISTS english_practice_session_source_check;
ALTER TABLE english_practice_session
  ADD CONSTRAINT english_practice_session_source_check
  CHECK (source IN ('photo', 'album', 'phrase', 'manual', 'recognition'));

ALTER TABLE incomplete_reason
  ADD COLUMN IF NOT EXISTS content_deleted BOOLEAN NOT NULL DEFAULT false;

ALTER TABLE english_attempt
  ADD COLUMN IF NOT EXISTS counts_toward_plan BOOLEAN NOT NULL DEFAULT false;

ALTER TABLE math_session
  ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMPTZ;

ALTER TABLE math_practice_variant
  ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMPTZ;

ALTER TABLE english_practice_session
  ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMPTZ;

CREATE TABLE audit_log (
  id           VARCHAR(26) PRIMARY KEY,
  occurred_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  actor_type   VARCHAR(8)  NOT NULL CHECK (actor_type IN ('device', 'dad', 'system')),
  actor_id     VARCHAR(26) NOT NULL,
  family_id    VARCHAR(26) NOT NULL REFERENCES family(id),
  action       VARCHAR(40) NOT NULL,
  object_type  VARCHAR(40) NOT NULL,
  object_id    VARCHAR(26) NOT NULL
);
CREATE INDEX ix_audit_log_family_time ON audit_log(family_id, occurred_at);
CREATE INDEX ix_audit_log_expiry ON audit_log(occurred_at);

INSERT INTO english_phrase (id, text, meaning, level, active) VALUES
  ('01PHASE3PHRASE000000000001', 'I usually get up at seven.', '我通常七点起床。', 4, true),
  ('01PHASE3PHRASE000000000002', 'She is eight years old.', '她八岁了。', 4, true),
  ('01PHASE3PHRASE000000000003', 'We have English class on Monday.', '我们星期一有英语课。', 4, true),
  ('01PHASE3PHRASE000000000004', 'Please open your book to page ten.', '请把书翻到第十页。', 4, true),
  ('01PHASE3PHRASE000000000005', 'My favourite fruit is apple.', '我最喜欢的水果是苹果。', 4, true),
  ('01PHASE3PHRASE000000000006', 'The library is next to the playground.', '图书馆在操场旁边。', 4, true),
  ('01PHASE3PHRASE000000000007', 'Can I borrow your pencil, please?', '我可以借你的铅笔吗？', 4, true),
  ('01PHASE3PHRASE000000000008', 'It is sunny and warm today.', '今天天气晴朗暖和。', 4, true),
  ('01PHASE3PHRASE000000000009', 'I like reading stories after dinner.', '我喜欢晚饭后读故事。', 4, true),
  ('01PHASE3PHRASE00000000000A', 'There are four seasons in a year.', '一年有四个季节。', 4, true),
  ('01PHASE3PHRASE00000000000B', 'Let us share the crayons together.', '我们一起分享蜡笔吧。', 4, true),
  ('01PHASE3PHRASE00000000000C', 'The cat is sleeping under the chair.', '猫在椅子下面睡觉。', 4, true),
  ('01PHASE3PHRASE00000000000D', 'I brush my teeth every morning.', '我每天早上刷牙。', 4, true),
  ('01PHASE3PHRASE00000000000E', 'Dad cooks noodles on Sunday.', '爸爸星期天煮面条。', 4, true),
  ('01PHASE3PHRASE00000000000F', 'Birds can fly high in the sky.', '鸟儿能在天空中高飞。', 4, true),
  ('01PHASE3PHRASE00000000000G', 'Please wash your hands before lunch.', '午饭前请洗手。', 4, true),
  ('01PHASE3PHRASE00000000000H', 'Our classroom is bright and clean.', '我们的教室明亮又干净。', 4, true),
  ('01PHASE3PHRASE00000000000J', 'I walk to school with my friend.', '我和朋友一起走路去学校。', 4, true),
  ('01PHASE3PHRASE00000000000K', 'The moon is round tonight.', '今晚的月亮是圆的。', 4, true),
  ('01PHASE3PHRASE00000000000M', 'May I have a glass of water?', '我可以喝一杯水吗？', 4, true),
  ('01PHASE3PHRASE00000000000N', 'Spring is a good time to plant trees.', '春天是种树的好时候。', 4, true),
  ('01PHASE3PHRASE00000000000P', 'He plays the piano after school.', '他放学后弹钢琴。', 4, true),
  ('01PHASE3PHRASE00000000000Q', 'We should be kind to animals.', '我们应该善待动物。', 4, true),
  ('01PHASE3PHRASE00000000000R', 'The train arrives at nine o clock.', '火车九点到达。', 4, true),
  ('01PHASE3PHRASE00000000000S', 'I finished my homework by myself.', '我自己完成了作业。', 4, true),
  ('01PHASE3PHRASE00000000000T', 'Look at the beautiful rainbow.', '看那道美丽的彩虹。', 4, true),
  ('01PHASE3PHRASE00000000000V', 'Grandma tells me funny stories.', '奶奶给我讲有趣的故事。', 4, true),
  ('01PHASE3PHRASE00000000000W', 'Keep your desk tidy, please.', '请把书桌收拾整齐。', 4, true),
  ('01PHASE3PHRASE00000000000X', 'The children are playing football.', '孩子们正在踢足球。', 4, true),
  ('01PHASE3PHRASE00000000000Y', 'Thank you for helping me today.', '谢谢你今天帮助我。', 4, true)
ON CONFLICT (id) DO NOTHING;
