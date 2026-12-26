-- Read-only verification for V13 english_daily / reading presets.
-- Do not UPDATE, DELETE, INSERT, DROP, ALTER, TRUNCATE, or CREATE in this file.
-- Business date is always Asia/Shanghai. Never recompute 2026-12-25 as part of this change.

SET TIME ZONE 'Asia/Shanghai';

-- ① Target database, business day, and CHECK.
SELECT current_database(),
       current_setting('TimeZone') AS db_timezone,
       (now() AT TIME ZONE 'Asia/Shanghai')::date AS business_today;

SELECT conname, pg_get_constraintdef(oid)
FROM pg_constraint
WHERE conrelid = 'activity_type'::regclass
  AND conname = 'activity_type_code_check';

-- ② Preset fields and legacy learning rows.
SELECT family_id, id, code, name, category, icon_key,
       metric_type, unit, pb_enabled, soft_limit, hard_limit,
       is_preset, is_active, version
FROM activity_type
WHERE code IN ('english_daily', 'reading', 'math', 'english')
ORDER BY family_id, code;

-- ③ Active same-name custom items that caused a preset skip.
WITH expected(code, name) AS (
    VALUES ('english_daily', '英语'), ('reading', '阅读')
)
SELECT a.family_id, e.code AS skipped_preset,
       a.id AS custom_id, a.name, a.metric_type, a.unit
FROM activity_type a
JOIN expected e ON lower(a.name) = lower(e.name)
WHERE a.is_active AND NOT a.is_preset
  AND a.code = 'custom';

-- ④ Missing, duplicate, or abnormal presets. Compare with ③.
WITH expected(code) AS (
    VALUES ('english_daily'), ('reading')
)
SELECT f.id AS family_id, e.code,
       count(a.id) AS total_rows,
       count(a.id) FILTER (
           WHERE a.is_preset AND a.is_active
       ) AS active_presets
FROM family f
CROSS JOIN expected e
LEFT JOIN activity_type a
  ON a.family_id = f.id AND a.code = e.code
GROUP BY f.id, e.code
HAVING count(a.id) <> 1
    OR count(a.id) FILTER (
        WHERE a.is_preset AND a.is_active
    ) <> 1;

-- ⑤ Daily plan rows from 2026-12-25 onward, including historical dates that V13 must not rewrite.
SELECT w.child_id, w.week_start, w.version,
       i.business_date, i.id, a.code, a.name,
       i.requirement_type, i.status, i.display_order
FROM weekly_plan w
JOIN weekly_plan_item i ON i.weekly_plan_id = w.id
JOIN activity_type a ON a.id = i.activity_type_id
WHERE i.business_date >= DATE '2026-12-25'
ORDER BY w.child_id, i.business_date, i.display_order;

-- ⑥ Over-limit or duplicate non-removed items must return 0 rows.
SELECT child_id, business_date, count(*) AS active_items
FROM weekly_plan_item
WHERE status <> 'removed'
GROUP BY child_id, business_date
HAVING count(*) > 8;

SELECT child_id, business_date, activity_type_id, count(*)
FROM weekly_plan_item
WHERE status <> 'removed'
GROUP BY child_id, business_date, activity_type_id
HAVING count(*) > 1;

-- ⑦ Daily check-in aggregates and optional assignments.
SELECT child_id, business_date, status,
       planned_count, completed_count, version,
       planned_item_ids, completed_item_ids
FROM daily_check_in
ORDER BY child_id, business_date;

SELECT child_id, business_date, assigned_item_ids,
       started_item_ids, swap_used, version
FROM daily_optional_assignment
ORDER BY child_id, business_date;

-- ⑧ Protected records, personal bests, dad notes, and media.
SELECT r.id, r.child_id, r.business_date, a.code,
       r.value, r.unit, r.source, r.plan_item_id,
       r.completed_at, r.deleted_at, r.version
FROM activity_record r
JOIN activity_type a ON a.id = r.activity_type_id
WHERE r.business_date IN (DATE '2026-12-25', DATE '2026-12-26')
ORDER BY r.business_date, r.completed_at, r.server_seq;

SELECT p.child_id, a.code, p.best_value, p.unit,
       p.record_id, p.version
FROM personal_best p
JOIN activity_type a ON a.id = p.activity_type_id
ORDER BY p.child_id, a.code;

SELECT d.id, d.child_id, d.target_date, d.content_type,
       d.content, d.audio_media_id, m.byte_size,
       d.version, d.revoked_at
FROM dad_note d
LEFT JOIN media_asset m ON m.id = d.audio_media_id
WHERE d.target_date BETWEEN DATE '2026-12-25' AND DATE '2026-12-27'
ORDER BY d.target_date;

SELECT count(*) AS media_count FROM media_asset;
SELECT id, byte_size FROM media_asset ORDER BY id;

-- ⑨ Original MVP snapshot tables, if present. Read-only.
SELECT CASE
         WHEN to_regclass('public.mvp_v1_activity_before') IS NULL THEN 'absent'
         ELSE 'present'
       END AS mvp_v1_activity_before;
SELECT CASE
         WHEN to_regclass('public.mvp_v1_plan_before') IS NULL THEN 'absent'
         ELSE 'present'
       END AS mvp_v1_plan_before;
