package me.daddycoach.privacy;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import me.daddycoach.audit.AuditService;
import me.daddycoach.common.Times;
import me.daddycoach.media.MediaService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RetentionCleanupService {
  private static final Logger log = LoggerFactory.getLogger(RetentionCleanupService.class);

  private final JdbcTemplate jdbc;
  private final Clock clock;
  private final MediaService mediaService;
  private final AuditService auditService;
  private final boolean enabled;

  public RetentionCleanupService(JdbcTemplate jdbc, Clock clock, MediaService mediaService, AuditService auditService,
                                 @Value("${daddycoach.retention.enabled:true}") boolean enabled) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.mediaService = mediaService;
    this.auditService = auditService;
    this.enabled = enabled;
  }

  @Scheduled(cron = "${daddycoach.retention.cron:0 20 3 * * *}")
  public void scheduled() {
    if (!enabled) {
      return;
    }
    runCleanup(clock.instant());
  }

  @Transactional
  public Map<String, Object> runCleanup(Instant now) {
    int crops = expireMedia("RECOGNITION_CROP", now, now.minus(24, ChronoUnit.HOURS), "RETENTION_CROP");
    int recordings = expireEnglishRecordings(now);
    int reasons = expireReasonContent(now);
    int notes = expireDadNoteAudio(now);
    int math = expireMath(now);
    int english = expireEnglishLearning(now);
    int longLived = expireLongLived(now);
    int diagnostic = expireDiagnostic(now);
    log.info("Retention cleanup crops={} recordings={} reasons={} notes={} math={} english={} longLived={} diagnostic={}",
        crops, recordings, reasons, notes, math, english, longLived, diagnostic);
    return Map.of(
        "crops", crops,
        "recordings", recordings,
        "reasons", reasons,
        "notes", notes,
        "math", math,
        "english", english,
        "longLived", longLived,
        "diagnostic", diagnostic);
  }

  private int expireMedia(String purpose, Instant now, Instant createdBefore, String action) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        """
        SELECT * FROM media_asset
        WHERE purpose = ? AND deleted_at IS NULL
          AND (expires_at <= ? OR created_at <= ?)
        """,
        purpose, java.sql.Timestamp.from(now), java.sql.Timestamp.from(createdBefore));
    for (Map<String, Object> row : rows) {
      mediaService.markDeleted(String.valueOf(row.get("id")), row);
      auditService.recordSystem(String.valueOf(row.get("family_id")), action, "media_asset", String.valueOf(row.get("id")));
    }
    return rows.size();
  }

  private int expireEnglishRecordings(Instant now) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        """
        SELECT a.id AS attempt_id, m.*
        FROM english_attempt a
        JOIN media_asset m ON m.id = a.recording_id
        WHERE m.deleted_at IS NULL
          AND (m.expires_at <= ? OR m.created_at <= ?)
        """,
        java.sql.Timestamp.from(now), java.sql.Timestamp.from(now.minus(7, ChronoUnit.DAYS)));
    for (Map<String, Object> row : rows) {
      mediaService.markDeleted(String.valueOf(row.get("id")), row);
      jdbc.update("UPDATE english_attempt SET recording_id = NULL WHERE id = ?", row.get("attempt_id"));
      auditService.recordSystem(String.valueOf(row.get("family_id")), "RETENTION_ENGLISH_RECORDING",
          "english_attempt", String.valueOf(row.get("attempt_id")));
    }
    List<Map<String, Object>> orphans = jdbc.queryForList(
        """
        SELECT * FROM media_asset
        WHERE purpose = 'ENGLISH_ATTEMPT_RECORDING' AND deleted_at IS NULL
          AND (expires_at <= ? OR created_at <= ?)
        """,
        java.sql.Timestamp.from(now), java.sql.Timestamp.from(now.minus(7, ChronoUnit.DAYS)));
    for (Map<String, Object> row : orphans) {
      mediaService.markDeleted(String.valueOf(row.get("id")), row);
      auditService.recordSystem(String.valueOf(row.get("family_id")), "RETENTION_ENGLISH_RECORDING",
          "media_asset", String.valueOf(row.get("id")));
    }
    return rows.size() + orphans.size();
  }

  private int expireReasonContent(Instant now) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        """
        SELECT r.*, c.family_id FROM incomplete_reason r
        JOIN child_profile c ON c.id = r.child_id
        WHERE r.content_deleted_at IS NULL AND r.expires_at <= ?
        """,
        java.sql.Timestamp.from(now));
    for (Map<String, Object> row : rows) {
      if (row.get("voice_asset_id") != null) {
        try {
          Map<String, Object> media = mediaService.load(String.valueOf(row.get("voice_asset_id")));
          mediaService.markDeleted(String.valueOf(row.get("voice_asset_id")), media);
        } catch (Exception ignored) {
        }
      }
      jdbc.update(
          """
          UPDATE incomplete_reason
          SET voice_asset_id = NULL, transcript = NULL, reason_tag = NULL,
              content_deleted_at = ?, content_deleted = true, updated_at = now()
          WHERE id = ?
          """,
          java.sql.Timestamp.from(now), row.get("id"));
      auditService.recordSystem(String.valueOf(row.get("family_id")), "RETENTION_REASON_CONTENT",
          "incomplete_reason", String.valueOf(row.get("id")));
    }
    return rows.size();
  }

  private int expireDadNoteAudio(Instant now) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        """
        SELECT n.*, c.family_id FROM dad_note n
        JOIN child_profile c ON c.id = n.child_id
        WHERE n.revoked_at IS NULL
          AND (n.audio_media_id IS NOT NULL OR n.transcript IS NOT NULL OR n.content_type IN ('VOICE','TEXT_VOICE'))
          AND (n.audio_expires_at <= ? OR n.target_date <= ?)
        """,
        java.sql.Timestamp.from(now),
        java.sql.Date.valueOf(Times.businessDate(clock).minusDays(30)));
    int count = 0;
    for (Map<String, Object> row : rows) {
      LocalDate target = ((java.sql.Date) row.get("target_date")).toLocalDate();
      Instant cutoff = Times.startOfDay(target.plusDays(30));
      if (cutoff.isAfter(now) && (row.get("audio_expires_at") instanceof java.sql.Timestamp ts && ts.toInstant().isAfter(now))) {
        continue;
      }
      if (row.get("audio_media_id") != null) {
        try {
          Map<String, Object> media = mediaService.load(String.valueOf(row.get("audio_media_id")));
          mediaService.markDeleted(String.valueOf(row.get("audio_media_id")), media);
        } catch (Exception ignored) {
        }
      }
      String type = String.valueOf(row.get("content_type"));
      if ("VOICE".equals(type)) {
        jdbc.update(
            "UPDATE dad_note SET audio_media_id = NULL, transcript = NULL, revoked_at = ?, updated_at = now() WHERE id = ?",
            java.sql.Timestamp.from(now), row.get("id"));
      } else {
        jdbc.update(
            "UPDATE dad_note SET audio_media_id = NULL, transcript = NULL, content_type = 'TEXT', updated_at = now() WHERE id = ?",
            row.get("id"));
      }
      auditService.recordSystem(String.valueOf(row.get("family_id")), "RETENTION_DAD_NOTE_AUDIO",
          "dad_note", String.valueOf(row.get("id")));
      count++;
    }
    return count;
  }

  private int expireMath(Instant now) {
    Instant cutoff = now.minus(180, ChronoUnit.DAYS);
    List<Map<String, Object>> sessions = jdbc.queryForList(
        "SELECT s.id, c.family_id FROM math_session s JOIN child_profile c ON c.id = s.child_id WHERE s.created_at <= ?",
        java.sql.Timestamp.from(cutoff));
    for (Map<String, Object> session : sessions) {
      String id = String.valueOf(session.get("id"));
      jdbc.update("DELETE FROM math_attempt WHERE variant_id IN (SELECT id FROM math_practice_variant WHERE source_session_id = ?)", id);
      jdbc.update("DELETE FROM math_variant_hint WHERE variant_id IN (SELECT id FROM math_practice_variant WHERE source_session_id = ?)", id);
      jdbc.update("UPDATE daily_challenge SET variant_id = NULL, first_attempt_id = NULL WHERE variant_id IN (SELECT id FROM math_practice_variant WHERE source_session_id = ?)", id);
      jdbc.update("DELETE FROM math_practice_variant WHERE source_session_id = ?", id);
      jdbc.update("DELETE FROM math_session_turn WHERE session_id = ?", id);
      jdbc.update("UPDATE math_session SET replaced_by_session_id = NULL WHERE replaced_by_session_id = ?", id);
      jdbc.update("DELETE FROM math_session WHERE id = ?", id);
      auditService.recordSystem(String.valueOf(session.get("family_id")), "RETENTION_MATH", "math_session", id);
    }
    jdbc.update("DELETE FROM math_attempt WHERE submitted_at <= ?", java.sql.Timestamp.from(cutoff));
    jdbc.update("DELETE FROM math_practice_variant WHERE created_at <= ?", java.sql.Timestamp.from(cutoff));
    return sessions.size();
  }

  private int expireEnglishLearning(Instant now) {
    Instant cutoff = now.minus(180, ChronoUnit.DAYS);
    List<Map<String, Object>> sessions = jdbc.queryForList(
        "SELECT s.id, c.family_id FROM english_practice_session s JOIN child_profile c ON c.id = s.child_id WHERE s.started_at <= ?",
        java.sql.Timestamp.from(cutoff));
    for (Map<String, Object> session : sessions) {
      String id = String.valueOf(session.get("id"));
      jdbc.update(
          "DELETE FROM english_word_feedback WHERE attempt_id IN (SELECT a.id FROM english_attempt a JOIN english_target t ON t.id = a.target_id WHERE t.session_id = ?)",
          id);
      jdbc.update("DELETE FROM english_attempt WHERE target_id IN (SELECT id FROM english_target WHERE session_id = ?)", id);
      jdbc.update("DELETE FROM english_target WHERE session_id = ?", id);
      jdbc.update("DELETE FROM english_practice_session WHERE id = ?", id);
      auditService.recordSystem(String.valueOf(session.get("family_id")), "RETENTION_ENGLISH", "english_session", id);
    }
    return sessions.size();
  }

  private int expireLongLived(Instant now) {
    LocalDate cutoff = Times.businessDate(clock.withZone(Times.SHANGHAI)).minusDays(365);
    // Use the provided now for determinism in tests.
    cutoff = now.atZone(Times.SHANGHAI).toLocalDate().minusDays(365);
    int n = 0;
    n += jdbc.update("DELETE FROM daily_report WHERE business_date <= ?", java.sql.Date.valueOf(cutoff));
    n += jdbc.update("DELETE FROM daily_check_in WHERE business_date <= ?", java.sql.Date.valueOf(cutoff));
    n += jdbc.update("DELETE FROM daily_optional_assignment WHERE business_date <= ?", java.sql.Date.valueOf(cutoff));
    n += jdbc.update("DELETE FROM weekly_plan_item WHERE business_date <= ?", java.sql.Date.valueOf(cutoff));
    n += jdbc.update(
        "DELETE FROM weekly_plan WHERE week_end <= ?", java.sql.Date.valueOf(cutoff));
    List<Map<String, Object>> notes = jdbc.queryForList(
        "SELECT n.id, c.family_id FROM dad_note n JOIN child_profile c ON c.id = n.child_id WHERE n.target_date <= ?",
        java.sql.Date.valueOf(cutoff));
    for (Map<String, Object> note : notes) {
      jdbc.update("DELETE FROM dad_note WHERE id = ?", note.get("id"));
      auditService.recordSystem(String.valueOf(note.get("family_id")), "RETENTION_DAD_NOTE_TEXT",
          "dad_note", String.valueOf(note.get("id")));
      n++;
    }
    List<Map<String, Object>> reasons = jdbc.queryForList(
        "SELECT r.id, c.family_id FROM incomplete_reason r JOIN child_profile c ON c.id = r.child_id WHERE r.business_date <= ?",
        java.sql.Date.valueOf(cutoff));
    for (Map<String, Object> reason : reasons) {
      jdbc.update("DELETE FROM incomplete_reason_item WHERE reason_id = ?", reason.get("id"));
      jdbc.update("DELETE FROM incomplete_reason WHERE id = ?", reason.get("id"));
      n++;
    }
    return n;
  }

  private int expireDiagnostic(Instant now) {
    Instant cutoff = now.minus(14, ChronoUnit.DAYS);
    int n = 0;
    n += jdbc.update("DELETE FROM audit_log WHERE occurred_at <= ?", java.sql.Timestamp.from(cutoff));
    n += jdbc.update("DELETE FROM idempotency_record WHERE expires_at <= ? OR created_at <= ?",
        java.sql.Timestamp.from(now), java.sql.Timestamp.from(cutoff));
    n += jdbc.update("DELETE FROM job WHERE finished_at IS NOT NULL AND finished_at <= ?", java.sql.Timestamp.from(cutoff));
    n += jdbc.update("DELETE FROM time_anomaly_token WHERE expires_at <= ?", java.sql.Timestamp.from(now));
    return n;
  }
}
