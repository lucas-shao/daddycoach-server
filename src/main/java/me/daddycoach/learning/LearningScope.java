package me.daddycoach.learning;

import java.util.List;
import java.util.Map;
import java.util.Set;
import me.daddycoach.common.ApiException;
import me.daddycoach.config.DaddyCoachProperties;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class LearningScope {
  public static final Set<String> LEARNING_CODES = Set.of("math", "english");
  public static final Set<String> LEARNING_NAMES = Set.of("数学", "英文");
  public static final Set<String> LEARNING_JOB_TYPES = Set.of(
      "RECOGNITION_OCR", "MATH_GUIDE", "MATH_TURN", "VARIANT_GENERATE", "ENGLISH_EXTRACT", "ENGLISH_FEEDBACK");

  private final DaddyCoachProperties props;
  private final JdbcTemplate jdbc;

  public LearningScope(DaddyCoachProperties props, JdbcTemplate jdbc) {
    this.props = props;
    this.jdbc = jdbc;
  }

  public boolean enabled() {
    return props.learningEnabled();
  }

  public boolean disabled() {
    return !enabled();
  }

  public boolean isLearningType(Map<String, Object> type) {
    if (type == null) {
      return false;
    }
    String code = string(type.get("code"));
    String category = string(type.get("category"));
    String metric = string(type.get("metric_type"));
    String name = string(type.get("name"));
    return LEARNING_CODES.contains(code)
        || "learning".equals(category)
        || "learning".equals(metric)
        || LEARNING_NAMES.contains(name);
  }

  public boolean isHiddenType(Map<String, Object> type) {
    return disabled() && isLearningType(type);
  }

  public boolean isInactive(Map<String, Object> type) {
    return type != null && Boolean.FALSE.equals(type.get("is_active"));
  }

  public boolean isPlanRejected(Map<String, Object> type) {
    if (type == null) {
      return true;
    }
    if (isInactive(type)) {
      return true;
    }
    return isHiddenType(type);
  }

  public void rejectHiddenWrite(Map<String, Object> type) {
    if (disabled() && (isLearningType(type) || isInactive(type))) {
      throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "该项目当前不可用");
    }
  }

  public void rejectLearningMutation(String name, String code, String category, String metricType) {
    if (!disabled()) {
      return;
    }
    if ((name != null && LEARNING_NAMES.contains(name.trim()))
        || (code != null && LEARNING_CODES.contains(code.trim().toLowerCase()))
        || "learning".equals(category)
        || "learning".equals(metricType)) {
      throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "不能创建或恢复学科学习项目");
    }
  }

  public Map<String, Object> findType(String familyId, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM activity_type WHERE id = ? AND family_id = ?", id, familyId);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  public String visibleTypeSql(String alias) {
    if (enabled()) {
      return alias + ".is_active = true";
    }
    return alias + ".is_active = true AND " + alias + ".category <> 'learning' AND "
        + alias + ".code NOT IN ('math','english')";
  }

  public String historicalTypeSql(String alias) {
    if (enabled()) {
      return "true";
    }
    return alias + ".category <> 'learning' AND " + alias + ".code NOT IN ('math','english')";
  }

  public String visiblePlanItemSql(String itemAlias, String typeAlias) {
    if (enabled()) {
      return itemAlias + ".status <> 'removed'";
    }
    return itemAlias + ".status <> 'removed' AND " + historicalTypeSql(typeAlias);
  }

  public String currentPlanItemSql(String itemAlias, String typeAlias) {
    return visiblePlanItemSql(itemAlias, typeAlias)
        + " AND (" + typeAlias + ".is_active = true OR " + itemAlias + ".status = 'completed' OR "
        + itemAlias + ".locked_at IS NOT NULL)";
  }

  public String planItemSqlForDate(String itemAlias, String typeAlias, boolean historicalDate) {
    return historicalDate ? visiblePlanItemSql(itemAlias, typeAlias) : currentPlanItemSql(itemAlias, typeAlias);
  }

  public void rejectInactiveWrite(Map<String, Object> type) {
    if (isInactive(type)) {
      throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "该项目当前不可用");
    }
    rejectHiddenWrite(type);
  }

  public boolean isLearningJob(String jobType) {
    return jobType != null && LEARNING_JOB_TYPES.contains(jobType);
  }

  public static boolean matchesLearningPath(String path) {
    if (path == null) {
      return false;
    }
    if (path.equals("/api/v1/math") || path.startsWith("/api/v1/math/")
        || path.equals("/api/v1/english") || path.startsWith("/api/v1/english/")
        || path.equals("/api/v1/recognitions") || path.startsWith("/api/v1/recognitions/")
        || path.equals("/api/v1/daily-challenges") || path.startsWith("/api/v1/daily-challenges/")
        || path.equals("/api/v1/learning-records") || path.startsWith("/api/v1/learning-records/")) {
      return true;
    }
    return path.matches("^/api/v1/reports/[^/]+/math(/.*)?$")
        || path.matches("^/api/v1/reports/[^/]+/english(/.*)?$");
  }

  private static String string(Object raw) {
    return raw == null ? "" : String.valueOf(raw);
  }
}
