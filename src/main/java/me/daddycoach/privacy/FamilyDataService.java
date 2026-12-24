package me.daddycoach.privacy;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import me.daddycoach.audit.AuditService;
import me.daddycoach.auth.AuthService;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.Jsons;
import me.daddycoach.common.Ulids;
import me.daddycoach.job.JobService;
import me.daddycoach.media.MediaService;
import me.daddycoach.security.AuthPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FamilyDataService {
  private final JdbcTemplate jdbc;
  private final Clock clock;
  private final Jsons jsons;
  private final AuthService authService;
  private final MediaService mediaService;
  private final AuditService auditService;
  private final JobService jobService;

  public FamilyDataService(JdbcTemplate jdbc, Clock clock, Jsons jsons, AuthService authService,
                           MediaService mediaService, AuditService auditService, JobService jobService) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.jsons = jsons;
    this.authService = authService;
    this.mediaService = mediaService;
    this.auditService = auditService;
    this.jobService = jobService;
  }

  @Transactional
  public void deleteLearningRecord(AuthPrincipal principal, String type, String id) {
    AuthService.requireDad(principal);
    switch (type) {
      case "math-session" -> deleteMathSession(principal, id);
      case "math-variant" -> deleteMathVariant(principal, id);
      case "english-session" -> deleteEnglishSession(principal, id);
      default -> throw ApiException.badRequest("参数格式错误");
    }
    auditService.record(principal, "DELETE_LEARNING_RECORD", type, id);
  }

  @Transactional
  public Map<String, Object> wipeFamily(AuthPrincipal principal, Map<String, Object> body) {
    AuthService.requireDad(principal);
    String confirm = body.get("confirm") == null ? "" : String.valueOf(body.get("confirm"));
    if (!"DELETE".equals(confirm)) {
      throw ApiException.validation("请输入 DELETE 确认清空家庭数据", List.of());
    }
    String passphrase = body.get("passphrase") == null ? null : String.valueOf(body.get("passphrase"));
    if (!authService.matchesPassphrase(passphrase)) {
      throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "口令无效，请重试");
    }
    String jobId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO job (id, family_id, principal_type, principal_id, job_type, status, input_ref, deadline_at)
        VALUES (?,?, 'dad', ?, 'FAMILY_DATA_WIPE', 'queued', '{}'::jsonb, ?)
        """,
        jobId, principal.familyId(), principal.principalId(),
        java.sql.Timestamp.from(clock.instant().plus(5, ChronoUnit.MINUTES)));
    revokeAllMedia(principal.familyId());
    wipeLearningData(principal.childId(), principal.familyId(), jobId);
    auditService.record(principal, "FAMILY_DATA_WIPE", "family", principal.familyId());
    jobService.succeed(jobId, Map.of("familyId", principal.familyId()));
    return Map.of("jobId", jobId, "status", "queued", "pollAfterMs", 1000);
  }

  public void revokeAllMedia(String familyId) {
    List<Map<String, Object>> media = jdbc.queryForList(
        "SELECT * FROM media_asset WHERE family_id = ? AND deleted_at IS NULL", familyId);
    for (Map<String, Object> row : media) {
      mediaService.markDeleted(String.valueOf(row.get("id")), row);
    }
    jdbc.update("UPDATE dad_photo_asset SET is_active = false, updated_at = now() WHERE family_id = ?", familyId);
    jdbc.update("UPDATE dad_voice_clip SET is_active = false, updated_at = now() WHERE family_id = ?", familyId);
  }

  public void wipeLearningData(String childId, String familyId, String keepJobId) {
    jdbc.update("DELETE FROM mastery_event WHERE mistake_id IN (SELECT id FROM mistake_entry WHERE child_id = ?)", childId);
    jdbc.update("DELETE FROM daily_challenge WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM math_attempt WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM math_variant_hint WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM math_practice_variant WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM math_session_turn WHERE session_id IN (SELECT id FROM math_session WHERE child_id = ?)", childId);
    jdbc.update("UPDATE math_session SET replaced_by_session_id = NULL WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM math_session WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM mistake_entry WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM recognition_region WHERE recognition_id IN (SELECT id FROM recognition WHERE child_id = ?)", childId);
    jdbc.update("DELETE FROM recognition WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM english_word_feedback WHERE attempt_id IN (SELECT id FROM english_attempt WHERE child_id = ?)", childId);
    jdbc.update("DELETE FROM english_attempt WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM english_target WHERE session_id IN (SELECT id FROM english_practice_session WHERE child_id = ?)", childId);
    jdbc.update("DELETE FROM english_practice_session WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM daily_report WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM celebration_receipt WHERE event_id IN (SELECT id FROM personal_best_event WHERE child_id = ?)", childId);
    jdbc.update("DELETE FROM personal_best_event WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM personal_best WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM activity_record WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM incomplete_reason_item WHERE reason_id IN (SELECT id FROM incomplete_reason WHERE child_id = ?)", childId);
    jdbc.update("DELETE FROM incomplete_reason WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM daily_check_in WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM daily_optional_assignment WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM weekly_plan_item WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM weekly_plan WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM dad_note WHERE child_id = ?", childId);
    jdbc.update("DELETE FROM daily_greeting WHERE family_id = ?", familyId);
    jdbc.update("DELETE FROM time_anomaly_token WHERE child_id = ?", childId);
    if (keepJobId == null) {
      jdbc.update("DELETE FROM job WHERE family_id = ?", familyId);
    } else {
      jdbc.update("DELETE FROM job WHERE family_id = ? AND id <> ?", familyId, keepJobId);
    }
  }

  private void deleteMathSession(AuthPrincipal principal, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM math_session WHERE id = ? AND child_id = ?", id, principal.childId());
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    List<Map<String, Object>> variants = jdbc.queryForList(
        "SELECT id FROM math_practice_variant WHERE source_session_id = ?", id);
    for (Map<String, Object> variant : variants) {
      deleteVariantRows(String.valueOf(variant.get("id")));
    }
    jdbc.update("DELETE FROM mastery_event WHERE mistake_id IN (SELECT id FROM mistake_entry WHERE source_question_id = ?)", id);
    jdbc.update("DELETE FROM daily_challenge WHERE mistake_id IN (SELECT id FROM mistake_entry WHERE source_question_id = ?)", id);
    jdbc.update("DELETE FROM mistake_entry WHERE child_id = ? AND source_question_id = ?", principal.childId(), id);
    jdbc.update("DELETE FROM math_session_turn WHERE session_id = ?", id);
    jdbc.update("UPDATE math_session SET replaced_by_session_id = NULL WHERE replaced_by_session_id = ?", id);
    jdbc.update("DELETE FROM math_session WHERE id = ?", id);
    Object recognitionId = rows.getFirst().get("recognition_id");
    if (recognitionId != null) {
      revokeRecognitionMedia(String.valueOf(recognitionId));
    }
  }

  private void deleteMathVariant(AuthPrincipal principal, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM math_practice_variant WHERE id = ? AND child_id = ?", id, principal.childId());
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    deleteVariantRows(id);
  }

  private void deleteVariantRows(String variantId) {
    jdbc.update("UPDATE daily_challenge SET first_attempt_id = NULL WHERE variant_id = ?", variantId);
    jdbc.update("DELETE FROM math_attempt WHERE variant_id = ?", variantId);
    jdbc.update("DELETE FROM math_variant_hint WHERE variant_id = ?", variantId);
    jdbc.update("DELETE FROM mastery_event WHERE variant_id = ?", variantId);
    jdbc.update("DELETE FROM daily_challenge WHERE variant_id = ?", variantId);
    jdbc.update("DELETE FROM math_practice_variant WHERE id = ?", variantId);
  }

  private void deleteEnglishSession(AuthPrincipal principal, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM english_practice_session WHERE id = ? AND child_id = ?", id, principal.childId());
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    List<Map<String, Object>> attempts = jdbc.queryForList(
        """
        SELECT a.* FROM english_attempt a
        JOIN english_target t ON t.id = a.target_id
        WHERE t.session_id = ?
        """,
        id);
    for (Map<String, Object> attempt : attempts) {
      if (attempt.get("recording_id") != null) {
        try {
          Map<String, Object> media = mediaService.load(String.valueOf(attempt.get("recording_id")));
          mediaService.markDeleted(String.valueOf(attempt.get("recording_id")), media);
        } catch (ApiException ignored) {
        }
      }
    }
    jdbc.update(
        "DELETE FROM english_word_feedback WHERE attempt_id IN (SELECT a.id FROM english_attempt a JOIN english_target t ON t.id = a.target_id WHERE t.session_id = ?)",
        id);
    jdbc.update(
        "DELETE FROM english_attempt WHERE target_id IN (SELECT id FROM english_target WHERE session_id = ?)", id);
    jdbc.update("DELETE FROM english_target WHERE session_id = ?", id);
    jdbc.update("DELETE FROM english_practice_session WHERE id = ?", id);
  }

  private void revokeRecognitionMedia(String recognitionId) {
    List<Map<String, Object>> regions = jdbc.queryForList(
        "SELECT crop_media_id FROM recognition_region WHERE recognition_id = ?", recognitionId);
    for (Map<String, Object> region : regions) {
      if (region.get("crop_media_id") != null) {
        try {
          Map<String, Object> media = mediaService.load(String.valueOf(region.get("crop_media_id")));
          mediaService.markDeleted(String.valueOf(region.get("crop_media_id")), media);
        } catch (ApiException ignored) {
        }
      }
    }
  }
}
