-- Restore math/english activity and plan rows from the MVP snapshot.
-- Stop if versions drifted or unique conflicts appear; compare against the dump first.
BEGIN;
UPDATE activity_type a SET is_active=b.is_active, version=b.version
 FROM mvp_v1_activity_before b WHERE a.id=b.id AND a.is_active=false
 AND a.version=b.version+1;
UPDATE weekly_plan_item p SET status=b.status
 FROM mvp_v1_plan_before b WHERE p.id=b.id AND p.status='removed';
COMMIT;
