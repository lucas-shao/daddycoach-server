package me.daddycoach;

import org.springframework.jdbc.core.JdbcTemplate;

final class IntegrationTestCleanup {
  private IntegrationTestCleanup() {}

  static void reset(JdbcTemplate jdbc) {
    jdbc.update("DELETE FROM audit_log");
    jdbc.update("DELETE FROM mastery_event");
    jdbc.update("DELETE FROM daily_challenge");
    jdbc.update("DELETE FROM math_attempt");
    jdbc.update("DELETE FROM math_variant_hint");
    jdbc.update("DELETE FROM math_practice_variant");
    jdbc.update("DELETE FROM math_session_turn");
    jdbc.update("UPDATE math_session SET replaced_by_session_id = NULL");
    jdbc.update("DELETE FROM math_session");
    jdbc.update("DELETE FROM mistake_entry");
    jdbc.update("DELETE FROM recognition_region");
    jdbc.update("DELETE FROM recognition");
    jdbc.update("DELETE FROM english_word_feedback");
    jdbc.update("DELETE FROM english_attempt");
    jdbc.update("DELETE FROM english_target");
    jdbc.update("DELETE FROM english_practice_session");
    jdbc.update("DELETE FROM job");
    jdbc.update("DELETE FROM time_anomaly_token");
    jdbc.update("DELETE FROM daily_report");
    jdbc.update("DELETE FROM celebration_receipt");
    jdbc.update("DELETE FROM personal_best_event");
    jdbc.update("DELETE FROM personal_best");
    jdbc.update("DELETE FROM activity_record");
    jdbc.update("DELETE FROM incomplete_reason_item");
    jdbc.update("DELETE FROM incomplete_reason");
    jdbc.update("DELETE FROM daily_check_in");
    jdbc.update("DELETE FROM daily_optional_assignment");
    jdbc.update("DELETE FROM weekly_plan_item");
    jdbc.update("DELETE FROM weekly_plan");
    jdbc.update("DELETE FROM daily_greeting");
    jdbc.update("UPDATE dad_note SET audio_media_id = NULL");
    jdbc.update("DELETE FROM dad_note");
    jdbc.update("UPDATE family SET dad_avatar_id = NULL, settings_version = 1");
    jdbc.update("DELETE FROM dad_photo_asset");
    jdbc.update("DELETE FROM dad_voice_clip");
    jdbc.update("DELETE FROM media_asset");
    jdbc.update("DELETE FROM idempotency_record");
    jdbc.update("UPDATE child_profile SET nickname = '小朋友'");
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
    jdbc.update("DELETE FROM activity_type WHERE is_preset = false");
    jdbc.update(
        """
        UPDATE activity_type SET
          name = CASE code
            WHEN 'piano' THEN '钢琴'
            WHEN 'dance' THEN '舞蹈'
            WHEN 'rope' THEN '跳绳'
            WHEN 'juggling' THEN '颠球'
            WHEN 'english_daily' THEN '英语'
            WHEN 'reading' THEN '阅读'
            WHEN 'math' THEN '数学'
            WHEN 'english' THEN '英文'
            ELSE name
          END,
          icon_key = CASE code
            WHEN 'piano' THEN 'piano'
            WHEN 'dance' THEN 'dance'
            WHEN 'rope' THEN 'rope'
            WHEN 'juggling' THEN 'juggling'
            WHEN 'english_daily' THEN 'english_daily'
            WHEN 'reading' THEN 'reading'
            WHEN 'math' THEN 'math'
            WHEN 'english' THEN 'english'
            ELSE icon_key
          END,
          metric_type = CASE
            WHEN code IN ('rope','juggling') THEN 'count'
            WHEN code IN ('math','english') THEN 'learning'
            WHEN is_preset THEN 'minutes'
            ELSE metric_type
          END,
          unit = CASE
            WHEN code IN ('rope','juggling') THEN '个'
            WHEN code IN ('math','english') THEN NULL
            WHEN is_preset THEN '分钟'
            ELSE unit
          END,
          pb_enabled = CASE WHEN code IN ('math','english') THEN false ELSE pb_enabled END,
          is_active = CASE WHEN code IN ('piano','dance','rope','juggling','english_daily','reading') THEN true ELSE is_active END,
          sort_order = CASE code
            WHEN 'piano' THEN 0
            WHEN 'dance' THEN 1
            WHEN 'rope' THEN 2
            WHEN 'juggling' THEN 3
            WHEN 'english_daily' THEN 4
            WHEN 'reading' THEN 5
            WHEN 'math' THEN 6
            WHEN 'english' THEN 7
            ELSE sort_order
          END,
          version = 1
        WHERE is_preset = true
        """);
  }
}
