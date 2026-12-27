package me.daddycoach.family;

import java.util.ArrayList;
import java.util.List;
import me.daddycoach.auth.AuthService;
import me.daddycoach.common.Ulids;
import me.daddycoach.config.DaddyCoachProperties;
import me.daddycoach.learning.LearningScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class FamilyInitializer implements ApplicationRunner {
  private static final Logger log = LoggerFactory.getLogger(FamilyInitializer.class);
  private final JdbcTemplate jdbc;
  private final DaddyCoachProperties props;
  private final AuthService authService;
  private final LearningScope learningScope;

  public FamilyInitializer(JdbcTemplate jdbc, DaddyCoachProperties props, AuthService authService,
                           LearningScope learningScope) {
    this.jdbc = jdbc;
    this.props = props;
    this.authService = authService;
    this.learningScope = learningScope;
  }

  @Override
  @Transactional
  public void run(ApplicationArguments args) {
    Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM family", Integer.class);
    if (count != null && count > 0) {
      seedActivityTypes(authService.familyId());
      return;
    }
    String passphrase = props.getFamilyPassphrase();
    if (passphrase == null || passphrase.isBlank()) {
      throw new IllegalStateException("DADDYCOACH_FAMILY_PASSPHRASE must be set before first boot");
    }
    String familyId = Ulids.next();
    String childId = Ulids.next();
    jdbc.update(
        "INSERT INTO family (id, name, timezone, passphrase_hash) VALUES (?,?, 'Asia/Shanghai', ?)",
        familyId, props.getFamilyName(), authService.encoder().encode(passphrase));
    jdbc.update(
        "INSERT INTO child_profile (id, family_id, nickname, grade, english_accent, math_scope) VALUES (?,?,?,4,'en-US','grade4_basic')",
        childId, familyId, props.getChildNickname());
    jdbc.update("INSERT INTO reminder_setting (child_id) VALUES (?)", childId);
    seedActivityTypes(familyId);
    log.info("Initialized family {}", familyId);
  }

  private void seedActivityTypes(String familyId) {
    List<Preset> presets = new ArrayList<>(List.of(
        new Preset("piano", "钢琴", "interest", "piano", "minutes", "分钟", true, 120, 1440),
        new Preset("dance", "舞蹈", "interest", "dance", "minutes", "分钟", true, 120, 1440),
        new Preset("rope", "跳绳", "sport", "rope", "count", "个", true, 1000, 99999),
        new Preset("juggling", "颠球", "sport", "juggling", "count", "个", true, 500, 99999),
        new Preset("english_daily", "英语", "interest", "english_daily", "minutes", "分钟", true, 120, 1440),
        new Preset("reading", "阅读", "interest", "reading", "minutes", "分钟", true, 120, 1440)
    ));
    if (learningScope.enabled()) {
      presets.add(new Preset("math", "数学", "learning", "math", "learning", null, false, null, null));
      presets.add(new Preset("english", "英文", "learning", "english", "learning", null, false, null, null));
    }
    int order = 0;
    for (Preset p : presets) {
      Integer exists = jdbc.queryForObject(
          "SELECT COUNT(*) FROM activity_type WHERE family_id = ? AND code = ? AND is_preset = true",
          Integer.class, familyId, p.code);
      if (exists != null && exists > 0) {
        order++;
        continue;
      }
      Integer sameName = jdbc.queryForObject(
          "SELECT COUNT(*) FROM activity_type WHERE family_id = ? AND is_active = true AND lower(name) = lower(?)",
          Integer.class, familyId, p.name);
      if (sameName != null && sameName > 0) {
        order++;
        continue;
      }
      jdbc.update(
          """
          INSERT INTO activity_type
            (id, family_id, code, name, category, icon_key, metric_type, unit, pb_enabled, soft_limit, hard_limit, is_preset, is_active, sort_order)
          VALUES (?,?,?,?,?,?,?,?,?,?,?, true, true, ?)
          """,
          Ulids.next(), familyId, p.code, p.name, p.category, p.icon, p.metric, p.unit, p.pb, p.soft, p.hard, order++);
    }
  }

  private record Preset(String code, String name, String category, String icon, String metric, String unit,
                        boolean pb, Integer soft, Integer hard) {}
}
