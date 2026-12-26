-- Idempotent MVP check-in cleanup. Historical learning rows stay in place.
-- Run with: psql -v ON_ERROR_STOP=1
SET TIME ZONE 'Asia/Shanghai';
SELECT current_database();
SELECT id, code, is_active, version FROM activity_type WHERE code IN ('math','english');
SELECT p.* FROM weekly_plan_item p JOIN activity_type a ON a.id=p.activity_type_id
 WHERE a.code IN ('math','english');
SELECT * FROM daily_check_in;
BEGIN;
CREATE TABLE IF NOT EXISTS mvp_v1_activity_before AS
 SELECT id, is_active, version FROM activity_type
 WHERE code IN ('math','english') AND is_active=true;
CREATE TABLE IF NOT EXISTS mvp_v1_plan_before AS
 SELECT p.id, p.status FROM weekly_plan_item p JOIN activity_type a ON a.id=p.activity_type_id
 WHERE a.code IN ('math','english') AND p.status IN ('pending','candidate');
UPDATE activity_type SET is_active=false, version=version+1
 WHERE code IN ('math','english') AND is_active=true
 AND id IN (SELECT id FROM mvp_v1_activity_before);
UPDATE weekly_plan_item SET status='removed'
 WHERE activity_type_id IN (SELECT id FROM activity_type WHERE code IN ('math','english'))
 AND status IN ('pending','candidate') AND id IN (SELECT id FROM mvp_v1_plan_before);
COMMIT;
