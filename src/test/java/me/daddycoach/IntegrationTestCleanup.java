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
  }
}
