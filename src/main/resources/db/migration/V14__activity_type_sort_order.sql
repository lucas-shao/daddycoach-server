-- Persist user-defined order for 「我的项目」. Soft-delete continues to use is_active.
ALTER TABLE activity_type
    ADD COLUMN IF NOT EXISTS sort_order INT NOT NULL DEFAULT 0;

WITH ordered AS (
    SELECT id,
           (row_number() OVER (
               PARTITION BY family_id
               ORDER BY is_preset DESC, created_at, id
           ) - 1)::int AS rn
    FROM activity_type
)
UPDATE activity_type a
SET sort_order = ordered.rn
FROM ordered
WHERE a.id = ordered.id;
