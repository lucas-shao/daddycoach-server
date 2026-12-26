-- Read-only verification after cached subject-wording cleanup.
-- Do not UPDATE, DELETE, INSERT, or DROP in this file.
SET TIME ZONE 'Asia/Shanghai';
SELECT current_database();

SELECT seq, greeting_text, quote_text, quote_author, funny_twist
FROM greeting_fallback_bank
WHERE greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR quote_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR quote_author ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
ORDER BY seq;

SELECT greeting_date, greeting_text, quote_text, quote_author, funny_twist, source
FROM daily_greeting
WHERE greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR quote_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR quote_author ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
ORDER BY greeting_date;

SELECT business_date, summary, attention_items
FROM daily_report
WHERE (summary IS NOT NULL AND summary ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正')
   OR attention_items::text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
ORDER BY business_date;

SELECT COUNT(*) AS leftover_fallback_rows
FROM greeting_fallback_bank
WHERE greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR quote_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR quote_author ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正';

SELECT COUNT(*) AS leftover_greeting_rows
FROM daily_greeting
WHERE greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR quote_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR quote_author ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
   OR funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正';

SELECT COUNT(*) AS leftover_report_rows
FROM daily_report
WHERE (summary IS NOT NULL AND summary ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正')
   OR attention_items::text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正';

SELECT seq, greeting_text FROM greeting_fallback_bank WHERE seq IN (11,12,19,20,24) ORDER BY seq;
SELECT seq, funny_twist FROM greeting_fallback_bank WHERE seq IN (2,23) ORDER BY seq;

SELECT target_date, content, version, read_at, played_at
FROM dad_note
WHERE content = '不错不错，继续加油'
ORDER BY target_date;

SELECT business_date, value, source, is_breakthrough, deleted_at
FROM activity_record
WHERE value IN (86, 120)
ORDER BY business_date, value;

SELECT best_value, version FROM personal_best;

SELECT (SELECT count(*) FROM mistake_entry) AS mistakes,
       (SELECT count(*) FROM daily_challenge) AS challenges,
       (SELECT count(*) FROM math_session) AS math_sessions,
       (SELECT count(*) FROM english_practice_session) AS english_sessions,
       (SELECT count(*) FROM media_asset) AS media_assets;
