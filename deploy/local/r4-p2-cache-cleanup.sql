-- Idempotent cleanup of leftover subject/learning wording in greeting caches,
-- the greeting fallback bank, and daily report summary/attention copy.
-- Same statements as Flyway V12. Replaces affected text in place.
-- Does not delete rows or touch dad notes, activity records, personal bests,
-- media, mistake_entry, daily_challenge, or math/english tables.
-- Safe to run more than once: already-safe rows stay unchanged.
-- V11 greeting_text updates for seq 11, 12, 19, 20, 24 are left intact.

-- Known fallback leftovers that V11 did not cover.
UPDATE greeting_fallback_bank
SET funny_twist = '会把事情做完很棒，喜欢把事情做完更棒，笑着做完就去玩一会儿。',
    combo_hash = encode(sha256(convert_to(
      greeting_text || '|' || quote_text || '|' || quote_author || '|' ||
      '会把事情做完很棒，喜欢把事情做完更棒，笑着做完就去玩一会儿。',
      'UTF8')), 'hex')
WHERE seq = 2
  AND funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正';

UPDATE greeting_fallback_bank
SET greeting_text = '今天也试着把动作做稳一点。',
    combo_hash = encode(sha256(convert_to(
      '今天也试着把动作做稳一点。' || '|' || quote_text || '|' || quote_author || '|' || funny_twist,
      'UTF8')), 'hex')
WHERE seq = 23
  AND greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正';

UPDATE greeting_fallback_bank
SET funny_twist = '动作做稳，练习看起来都会更有精神。',
    combo_hash = encode(sha256(convert_to(
      greeting_text || '|' || quote_text || '|' || quote_author || '|' ||
      '动作做稳，练习看起来都会更有精神。',
      'UTF8')), 'hex')
WHERE seq = 23
  AND funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正';

-- Catch the same leftover words in any other fallback-bank field.
UPDATE greeting_fallback_bank
SET greeting_text = CASE
      WHEN greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
        THEN '每一次坚持都值得开心'
      ELSE greeting_text
    END,
    quote_text = CASE
      WHEN quote_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
        THEN '天行健，君子以自强不息。'
      ELSE quote_text
    END,
    quote_author = CASE
      WHEN quote_author ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
        THEN '周易'
      ELSE quote_author
    END,
    funny_twist = CASE
      WHEN funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
        THEN '太阳每天都升起，你也可以每天比昨天多会一点点。'
      ELSE funny_twist
    END,
    combo_hash = encode(sha256(convert_to(
      CASE
        WHEN greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
          THEN '每一次坚持都值得开心'
        ELSE greeting_text
      END
      || '|' ||
      CASE
        WHEN quote_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
          THEN '天行健，君子以自强不息。'
        ELSE quote_text
      END
      || '|' ||
      CASE
        WHEN quote_author ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
          THEN '周易'
        ELSE quote_author
      END
      || '|' ||
      CASE
        WHEN funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
          THEN '太阳每天都升起，你也可以每天比昨天多会一点点。'
        ELSE funny_twist
      END,
      'UTF8')), 'hex')
WHERE greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR quote_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR quote_author ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正';

-- Cached daily greetings, including historical dates.
UPDATE daily_greeting
SET greeting_text = CASE
      WHEN greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
        THEN '每一次坚持都值得开心'
      ELSE greeting_text
    END,
    quote_text = CASE
      WHEN quote_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
        THEN '天行健，君子以自强不息。'
      ELSE quote_text
    END,
    quote_author = CASE
      WHEN quote_author ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
        THEN '周易'
      ELSE quote_author
    END,
    funny_twist = CASE
      WHEN funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
        THEN '太阳每天都升起，你也可以每天比昨天多会一点点。'
      ELSE funny_twist
    END,
    combo_hash = encode(sha256(convert_to(
      CASE
        WHEN greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
          THEN '每一次坚持都值得开心'
        ELSE greeting_text
      END
      || '|' ||
      CASE
        WHEN quote_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
          THEN '天行健，君子以自强不息。'
        ELSE quote_text
      END
      || '|' ||
      CASE
        WHEN quote_author ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
          THEN '周易'
        ELSE quote_author
      END
      || '|' ||
      CASE
        WHEN funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
          THEN '太阳每天都升起，你也可以每天比昨天多会一点点。'
        ELSE funny_twist
      END,
      'UTF8')), 'hex')
WHERE greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR quote_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR quote_author ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正';

-- Cached daily report copy. Leave math_summary / english_summary / challenge_summary intact.
-- Ordinary 「英语」 minute-check-in wording is allowed in reports; keep intercepting
-- 英文 / 跟读 / 单词 and the other learning feature words. Greeting caches still treat 「英语」 as forbidden.
UPDATE daily_report
SET summary = CASE
      WHEN COALESCE(check_in_summary->>'status', '') = 'rest'
        THEN '今天是休息日，没有安排练习。'
      ELSE '今天按自己的节奏完成了练习。'
    END
WHERE summary IS NOT NULL
  AND summary ~ '数学|英文|单词|做题|跟读|错题|卷子|字写得端正';

UPDATE daily_report
SET attention_items = '[]'::jsonb
WHERE attention_items::text ~ '数学|英文|单词|做题|跟读|错题|卷子|字写得端正';
