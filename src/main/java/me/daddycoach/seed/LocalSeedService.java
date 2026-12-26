package me.daddycoach.seed;

import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import me.daddycoach.auth.AuthService;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Times;
import me.daddycoach.common.Ulids;
import me.daddycoach.config.DaddyCoachProperties;
import me.daddycoach.learning.LearningScope;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name = "daddycoach.seed-enabled", havingValue = "true")
public class LocalSeedService {
  private final JdbcTemplate jdbc;
  private final Clock clock;
  private final AuthService authService;
  private final DaddyCoachProperties props;
  private final LearningScope learningScope;

  public LocalSeedService(JdbcTemplate jdbc, Clock clock, AuthService authService, DaddyCoachProperties props,
                          LearningScope learningScope) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.authService = authService;
    this.props = props;
    this.learningScope = learningScope;
  }

  @Transactional
  public Map<String, Object> seed() {
    String familyId = authService.familyId();
    String childId = authService.childId();
    LocalDate today = Times.businessDate(clock);
    LocalDate yesterday = today.minusDays(1);
    String pairingCode = "483920";
    jdbc.update("DELETE FROM pairing_code WHERE family_id = ?", familyId);
    jdbc.update(
        "INSERT INTO pairing_code (id, family_id, code_digest, expires_at) VALUES (?,?,?, now() + interval '10 minutes')",
        Ulids.next(), familyId, Hashes.sha256Hex(pairingCode));

    String deviceToken = "local-dev-device-token";
    Integer devices = jdbc.queryForObject(
        "SELECT COUNT(*) FROM device_binding WHERE family_id = ? AND revoked_at IS NULL", Integer.class, familyId);
    String bindingId;
    if (devices == null || devices == 0) {
      bindingId = Ulids.next();
      jdbc.update(
          "INSERT INTO device_binding (id, family_id, device_id, token_digest, device_name) VALUES (?,?,?,?,?)",
          bindingId, familyId, "local-ipad", Hashes.sha256Hex(deviceToken), "Local iPad");
    } else {
      bindingId = jdbc.queryForObject(
          "SELECT id FROM device_binding WHERE family_id = ? AND revoked_at IS NULL", String.class, familyId);
      jdbc.update("UPDATE device_binding SET token_digest = ? WHERE id = ?", Hashes.sha256Hex(deviceToken), bindingId);
    }

    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    List<Map<String, Object>> plans = jdbc.queryForList(
        "SELECT id FROM weekly_plan WHERE child_id = ? AND week_start = ?", childId, java.sql.Date.valueOf(weekStart));
    String planId;
    if (plans.isEmpty()) {
      planId = Ulids.next();
      jdbc.update(
          "INSERT INTO weekly_plan (id, family_id, child_id, week_start, week_end, status) VALUES (?,?,?,?,?,'saved')",
          planId, familyId, childId, java.sql.Date.valueOf(weekStart), java.sql.Date.valueOf(weekStart.plusDays(6)));
    } else {
      planId = String.valueOf(plans.getFirst().get("id"));
    }
    String ropeType = jdbc.queryForObject(
        "SELECT id FROM activity_type WHERE family_id = ? AND code = 'rope'", String.class, familyId);
    if (learningScope.enabled()) {
      String mathType = jdbc.queryForObject(
          "SELECT id FROM activity_type WHERE family_id = ? AND code = 'math'", String.class, familyId);
      String englishType = jdbc.queryForObject(
          "SELECT id FROM activity_type WHERE family_id = ? AND code = 'english'", String.class, familyId);
      insertPlanItem(planId, childId, today, mathType, "MANDATORY");
      insertPlanItem(planId, childId, today, englishType, "MANDATORY");
    }
    insertPlanItemIfPresent(planId, familyId, childId, today, "english_daily", "MANDATORY");
    insertPlanItemIfPresent(planId, familyId, childId, today, "reading", "MANDATORY");
    insertPlanItem(planId, childId, today, ropeType, "OPTIONAL_POOL");

    Integer activities = jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_record WHERE child_id = ? AND business_date = ?",
        Integer.class, childId, java.sql.Date.valueOf(today));
    if (activities == null || activities == 0) {
      jdbc.update(
          """
          INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source)
          VALUES (?,?,?,?, now(), 86, '个', 'extra')
          """,
          Ulids.next(), childId, ropeType, java.sql.Date.valueOf(today));
    }

    jdbc.update("UPDATE dad_note SET revoked_at = now() WHERE child_id = ? AND target_date = ? AND revoked_at IS NULL",
        childId, java.sql.Date.valueOf(today));
    jdbc.update(
        """
        INSERT INTO dad_note (id, child_id, target_date, content_type, content, transcribe, transcript_status)
        VALUES (?,?,?,'TEXT','今天也按自己的节奏来，爸爸为你加油。', false, 'none')
        """,
        Ulids.next(), childId, java.sql.Date.valueOf(today));

    if (learningScope.enabled()) {
      String mistakeId = Ulids.next();
      Integer mistakes = jdbc.queryForObject("SELECT COUNT(*) FROM mistake_entry WHERE child_id = ?", Integer.class, childId);
      if (mistakes == null || mistakes == 0) {
        jdbc.update(
            """
            INSERT INTO mistake_entry (id, child_id, source_question_id, source_kind, summary, tags, difficulty_point, mastery, archived_date)
            VALUES (?,?,?,?,?,?::jsonb,?, 'review', ?)
            """,
            mistakeId, childId, Ulids.next(), "math_session", "彩笔平均分给小组",
            "[\"乘除混合\",\"平均分\"]", "先求总量再平均分", java.sql.Date.valueOf(yesterday));
      }
    }

    Map<String, Object> data = new LinkedHashMap<>();
    data.put("familyId", familyId);
    data.put("childId", childId);
    data.put("pairingCode", pairingCode);
    data.put("deviceToken", deviceToken);
    data.put("passphraseHint", "use DADDYCOACH_FAMILY_PASSPHRASE");
    data.put("businessDate", today.toString());
    data.put("nickname", props.getChildNickname());
    return data;
  }

  private void insertPlanItemIfPresent(String planId, String familyId, String childId, LocalDate date, String code,
                                       String requirement) {
    List<String> ids = jdbc.query(
        "SELECT id FROM activity_type WHERE family_id = ? AND code = ? AND is_active = true",
        (rs, i) -> rs.getString(1), familyId, code);
    if (ids.isEmpty()) {
      return;
    }
    insertPlanItem(planId, childId, date, ids.getFirst(), requirement);
  }

  private void insertPlanItem(String planId, String childId, LocalDate date, String typeId, String requirement) {
    Integer exists = jdbc.queryForObject(
        "SELECT COUNT(*) FROM weekly_plan_item WHERE child_id = ? AND business_date = ? AND activity_type_id = ? AND status <> 'removed'",
        Integer.class, childId, java.sql.Date.valueOf(date), typeId);
    if (exists != null && exists > 0) {
      return;
    }
    jdbc.update(
        """
        INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, status)
        VALUES (?,?,?,?,?,?, 'pending')
        """,
        Ulids.next(), planId, childId, java.sql.Date.valueOf(date), typeId, requirement);
  }
}
