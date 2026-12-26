-- Read-only verification after cleanup. Do not UPDATE daily_check_in.status here.
SET TIME ZONE 'Asia/Shanghai';
SELECT current_database();
SELECT a.code,a.is_active,p.status FROM activity_type a
 LEFT JOIN weekly_plan_item p ON p.activity_type_id=a.id
 WHERE a.code IN ('rope','math','english');
SELECT * FROM activity_record;
SELECT * FROM personal_best;
SELECT * FROM dad_note;
SELECT (SELECT count(*) FROM mistake_entry) AS mistakes,
       (SELECT count(*) FROM daily_challenge) AS challenges;
SELECT * FROM daily_check_in ORDER BY business_date;
SELECT COUNT(*) AS greeting_rows FROM greeting_fallback_bank;
SELECT seq, greeting_text FROM greeting_fallback_bank WHERE seq IN (11,12,19,20,24) ORDER BY seq;
