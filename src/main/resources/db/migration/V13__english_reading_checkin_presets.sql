-- V13__english_reading_checkin_presets.sql
-- 业务日固定按 Asia/Shanghai，禁止直接使用 CURRENT_DATE。
-- 幂等：约束按名称重建；预设按 family_id + code 判重；计划项跳过任意状态的已有行。

ALTER TABLE activity_type
    DROP CONSTRAINT IF EXISTS activity_type_code_check;

ALTER TABLE activity_type
    ADD CONSTRAINT activity_type_code_check
    CHECK (code IN (
        'piano', 'dance', 'rope', 'juggling',
        'math', 'english', 'custom',
        'english_daily', 'reading'
    ));

-- 48 位毫秒时间戳 + 80 位随机数，编码为 26 位 Crockford Base32。
-- 使用 PostgreSQL 内置 gen_random_uuid()，不依赖新增业务表。
CREATE OR REPLACE FUNCTION pg_temp.dc_v13_ulid()
RETURNS varchar
LANGUAGE plpgsql VOLATILE AS $$
DECLARE
    alphabet constant text := '0123456789ABCDEFGHJKMNPQRSTVWXYZ';
    n numeric := floor(extract(epoch FROM clock_timestamp()) * 1000);
    entropy bytea := sha256(uuid_send(gen_random_uuid()));
    result text := '';
    i integer;
BEGIN
    FOR i IN 0..9 LOOP
        n := n * 256 + get_byte(entropy, i);
    END LOOP;

    FOR i IN 1..26 LOOP
        result := substr(alphabet, mod(n, 32)::integer + 1, 1)
                  || result;
        n := div(n, 32);
    END LOOP;

    RETURN result;
END;
$$;

-- 1. 按家庭补预设，跳过已有 code 或活跃同名项目。
WITH presets(code, name) AS (
    VALUES ('english_daily', '英语'),
           ('reading', '阅读')
)
INSERT INTO activity_type (
    id, family_id, code, name, category, icon_key,
    metric_type, unit, pb_enabled, soft_limit, hard_limit,
    is_preset, is_active, version
)
SELECT pg_temp.dc_v13_ulid(),
       f.id, p.code, p.name, 'interest', p.code,
       'minutes', '分钟', true, 120, 1440,
       true, true, 1
FROM family f
CROSS JOIN presets p
WHERE NOT EXISTS (
    SELECT 1
    FROM activity_type a
    WHERE a.family_id = f.id
      AND a.code = p.code
)
AND NOT EXISTS (
    SELECT 1
    FROM activity_type a
    WHERE a.family_id = f.id
      AND a.is_active
      AND lower(a.name) = lower(p.name)
);

-- 2. 仅向现有周计划的今日及未来日期追加必打卡项。
WITH params AS (
    SELECT (now() AT TIME ZONE 'Asia/Shanghai')::date AS today
),
plan_days AS (
    SELECT w.id AS plan_id,
           w.family_id,
           w.child_id,
           w.week_start + g.offset_day AS business_date
    FROM weekly_plan w
    CROSS JOIN params p
    CROSS JOIN LATERAL
        generate_series(0, w.week_end - w.week_start) AS g(offset_day)
    WHERE w.week_end >= p.today
      AND w.week_start + g.offset_day >= p.today
),
day_stats AS (
    SELECT d.plan_id, d.family_id, d.child_id, d.business_date,
           count(i.id) FILTER (
               WHERE i.status <> 'removed'
           ) AS active_count,
           coalesce(max(i.display_order), 0) AS max_order
    FROM plan_days d
    LEFT JOIN weekly_plan_item i
      ON i.child_id = d.child_id
     AND i.business_date = d.business_date
    GROUP BY d.plan_id, d.family_id, d.child_id, d.business_date
),
candidates AS (
    SELECT d.*,
           a.id AS type_id,
           row_number() OVER (
               PARTITION BY d.child_id, d.business_date
               ORDER BY CASE a.code
                   WHEN 'english_daily' THEN 1
                   WHEN 'reading' THEN 2
               END, a.id
           ) AS rn
    FROM day_stats d
    JOIN activity_type a
      ON a.family_id = d.family_id
     AND a.code IN ('english_daily', 'reading')
     AND a.is_preset
     AND a.is_active
     AND a.category = 'interest'
     AND a.metric_type = 'minutes'
    WHERE d.active_count < 8
      AND NOT EXISTS (
          SELECT 1
          FROM weekly_plan_item old
          WHERE old.child_id = d.child_id
            AND old.business_date = d.business_date
            AND old.activity_type_id = a.id
          -- 包含 removed，保护家长主动删除。
      )
),
inserted AS (
    INSERT INTO weekly_plan_item (
        id, weekly_plan_id, child_id, business_date,
        activity_type_id, requirement_type, display_order, status
    )
    SELECT pg_temp.dc_v13_ulid(),
           plan_id, child_id, business_date,
           type_id, 'MANDATORY',
           (max_order + rn)::integer, 'pending'
    FROM candidates
    WHERE active_count + rn <= 8
    ON CONFLICT (child_id, business_date, activity_type_id)
        WHERE status <> 'removed'
    DO NOTHING
    RETURNING weekly_plan_id
)
UPDATE weekly_plan w
SET version = w.version + 1,
    updated_at = now()
WHERE EXISTS (
    SELECT 1
    FROM inserted n
    WHERE n.weekly_plan_id = w.id
);

DROP FUNCTION pg_temp.dc_v13_ulid();
