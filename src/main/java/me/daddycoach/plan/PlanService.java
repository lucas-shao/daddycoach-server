package me.daddycoach.plan;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import me.daddycoach.auth.AuthService;
import me.daddycoach.checkin.CheckInService;
import me.daddycoach.common.ApiDataMap;
import me.daddycoach.common.ApiError;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.Graphemes;
import me.daddycoach.common.Times;
import me.daddycoach.common.Ulids;
import me.daddycoach.learning.LearningScope;
import me.daddycoach.security.AuthPrincipal;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PlanService {
  private final JdbcTemplate jdbc;
  private final Clock clock;
  private final CheckInService checkInService;
  private final LearningScope learningScope;

  public PlanService(JdbcTemplate jdbc, Clock clock, @Lazy CheckInService checkInService, LearningScope learningScope) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.checkInService = checkInService;
    this.learningScope = learningScope;
  }

  public Map<String, Object> listActivityTypes(AuthPrincipal principal) {
    AuthService.requireDadOrDevice(principal);
    return Map.of("items", activeActivityTypes(principal.familyId()));
  }

  public List<Map<String, Object>> activeActivityTypes(String familyId) {
    String sql = "SELECT * FROM activity_type WHERE family_id = ? AND " + learningScope.visibleTypeSql("activity_type")
        + " ORDER BY sort_order, created_at, id";
    return jdbc.query(sql, (rs, i) -> typeView(rs), familyId);
  }

  @Transactional
  public Map<String, Object> createActivityType(AuthPrincipal principal, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    String name = body.get("name") == null ? "" : String.valueOf(body.get("name")).trim();
    int n = Graphemes.count(name);
    if (n < 1 || n > 12) {
      throw ApiException.validation("项目名称需为 1–12 个字", List.of(new ApiError("name", "1-12")));
    }
    if (Set.of("数学", "英文").contains(name)) {
      throw ApiException.conflict("STATE_CONFLICT", "不能与数学或英文同名", null);
    }
    learningScope.rejectLearningMutation(
        name,
        body.get("code") == null ? null : String.valueOf(body.get("code")),
        body.get("category") == null ? null : String.valueOf(body.get("category")),
        body.get("metricType") == null ? null : String.valueOf(body.get("metricType")));
    Integer dup = jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_type WHERE family_id = ? AND is_active = true AND lower(name) = lower(?)",
        Integer.class, principal.familyId(), name);
    if (dup != null && dup > 0) {
      throw ApiException.conflict("STATE_CONFLICT", "已有同名项目，可以直接使用", null);
    }
    Integer custom = jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_type WHERE family_id = ? AND is_preset = false AND is_active = true",
        Integer.class, principal.familyId());
    if (custom != null && custom >= 12) {
      throw ApiException.conflict("STATE_CONFLICT", "自定义项目最多 12 个", null);
    }
    String metric = String.valueOf(body.getOrDefault("metricType", "completion"));
    String unit = body.get("unit") == null ? defaultUnit(metric) : String.valueOf(body.get("unit"));
    boolean pb = !"completion".equals(metric) && !"learning".equals(metric);
    Integer soft = "minutes".equals(metric) ? 120 : ("count".equals(metric) ? 1000 : null);
    Integer hard = "minutes".equals(metric) ? 1440 : ("count".equals(metric) ? 99999 : null);
    String id = Ulids.next();
    Integer nextOrder = jdbc.queryForObject(
        "SELECT COALESCE(MAX(sort_order), -1) + 1 FROM activity_type WHERE family_id = ?",
        Integer.class, principal.familyId());
    jdbc.update(
        """
        INSERT INTO activity_type (id, family_id, code, name, category, icon_key, metric_type, unit, pb_enabled, soft_limit, hard_limit, is_preset, is_active, sort_order)
        VALUES (?,?, 'custom', ?, 'custom', ?, ?, ?, ?, ?, ?, false, true, ?)
        """,
        id, principal.familyId(), name, String.valueOf(body.getOrDefault("iconKey", "star")), metric, unit, pb, soft, hard,
        nextOrder == null ? 0 : nextOrder);
    return typeById(id);
  }

  @Transactional
  public Map<String, Object> patchActivityType(AuthPrincipal principal, String id, Map<String, Object> body) {
    return updateActivityType(principal, id, body, true);
  }

  @Transactional
  public Map<String, Object> putActivityType(AuthPrincipal principal, String id, Map<String, Object> body) {
    return updateActivityType(principal, id, body, true);
  }

  @Transactional
  public Map<String, Object> deleteActivityType(AuthPrincipal principal, String id, Integer version) {
    AuthService.requireDevice(principal);
    Map<String, Object> row = requireType(principal.familyId(), id);
    if (learningScope.isHiddenType(row)) {
      throw new me.daddycoach.common.ApiException(
          org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "不能修改或重新启用学科学习项目");
    }
    int current = ((Number) row.get("version")).intValue();
    if (version != null && version != current) {
      throw ApiException.versionConflict(current, Times.businessDate(clock).toString(), typeViewMap(row));
    }
    if (Boolean.FALSE.equals(row.get("is_active"))) {
      return typeViewMap(row);
    }
    removeFutureUnfinishedItems(id);
    jdbc.update("UPDATE activity_type SET is_active=false, version=version+1, updated_at=now() WHERE id=?", id);
    checkInService.recompute(principal.childId(), Times.businessDate(clock));
    return typeById(id);
  }

  private Map<String, Object> updateActivityType(AuthPrincipal principal, String id, Map<String, Object> body, boolean requireVersion) {
    AuthService.requireDevice(principal);
    Map<String, Object> row = requireType(principal.familyId(), id);
    if (learningScope.isHiddenType(row)) {
      throw new me.daddycoach.common.ApiException(
          org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "不能修改或重新启用学科学习项目");
    }
    int current = ((Number) row.get("version")).intValue();
    int version = body.get("version") == null ? -1 : ((Number) body.get("version")).intValue();
    if (requireVersion && version != current) {
      throw ApiException.versionConflict(current, Times.businessDate(clock).toString(), typeViewMap(row));
    }
    boolean metricChanged = body.get("metricType") != null && !String.valueOf(body.get("metricType")).equals(row.get("metric_type"));
    boolean unitChanged = body.get("unit") != null && !java.util.Objects.equals(
        String.valueOf(body.get("unit")), row.get("unit") == null ? null : String.valueOf(row.get("unit")));
    if (metricChanged || unitChanged) {
      Integer records = jdbc.queryForObject(
          "SELECT COUNT(*) FROM activity_record WHERE activity_type_id = ? AND deleted_at IS NULL", Integer.class, id);
      if (records != null && records > 0) {
        throw ApiException.conflict("STATE_CONFLICT", "已有记录的项目不能修改记录方式或单位", null);
      }
    }
    String name = body.get("name") == null ? (String) row.get("name") : String.valueOf(body.get("name")).trim();
    int nameLen = Graphemes.count(name);
    if (nameLen < 1 || nameLen > 12) {
      throw ApiException.validation("项目名称需为 1–12 个字", List.of(new ApiError("name", "1-12")));
    }
    learningScope.rejectLearningMutation(name, (String) row.get("code"), (String) row.get("category"),
        body.get("metricType") == null ? (String) row.get("metric_type") : String.valueOf(body.get("metricType")));
    if (learningScope.disabled() && LearningScope.LEARNING_NAMES.contains(name)) {
      throw new me.daddycoach.common.ApiException(
          org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "不能与数学或英文同名");
    }
    Integer dup = jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_type WHERE family_id = ? AND is_active = true AND lower(name) = lower(?) AND id <> ?",
        Integer.class, principal.familyId(), name, id);
    if (dup != null && dup > 0) {
      throw ApiException.conflict("STATE_CONFLICT", "已有同名项目，可以直接使用", null);
    }
    String icon = body.get("iconKey") == null ? (String) row.get("icon_key") : String.valueOf(body.get("iconKey"));
    String metric = body.get("metricType") == null ? (String) row.get("metric_type") : String.valueOf(body.get("metricType"));
    if (!Set.of("count", "minutes", "completion").contains(metric) && !(learningScope.enabled() && "learning".equals(metric))) {
      throw ApiException.validation("记录方式无效", List.of(new ApiError("metricType", metric)));
    }
    String unit = body.get("unit") == null
        ? (metricChanged ? defaultUnit(metric) : (String) row.get("unit"))
        : String.valueOf(body.get("unit"));
    int sortOrder;
    if (body.get("sortOrder") == null) {
      sortOrder = ((Number) row.get("sort_order")).intValue();
    } else if (body.get("sortOrder") instanceof Number number) {
      sortOrder = number.intValue();
    } else {
      throw ApiException.validation("排序值无效", List.of(new ApiError("sortOrder", "integer")));
    }
    boolean active = body.get("isActive") == null ? (Boolean) row.get("is_active") : Boolean.TRUE.equals(body.get("isActive"));
    if (learningScope.disabled() && active && learningScope.isLearningType(row)) {
      throw new me.daddycoach.common.ApiException(
          org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "不能重新启用学科学习项目");
    }
    if (!active && Boolean.TRUE.equals(row.get("is_active"))) {
      boolean remove = Boolean.TRUE.equals(body.get("removeFutureItems"));
      if (!remove) {
        throw ApiException.conflict("STATE_CONFLICT", "停用前请确认移除未来未完成安排", Map.of("requiresConfirm", true));
      }
      removeFutureUnfinishedItems(id);
    }
    boolean pb = !"completion".equals(metric) && !"learning".equals(metric);
    Integer soft = metricChanged ? ("minutes".equals(metric) ? 120 : ("count".equals(metric) ? 1000 : null))
        : (row.get("soft_limit") == null ? null : ((Number) row.get("soft_limit")).intValue());
    Integer hard = metricChanged ? ("minutes".equals(metric) ? 1440 : ("count".equals(metric) ? 99999 : null))
        : (row.get("hard_limit") == null ? null : ((Number) row.get("hard_limit")).intValue());
    jdbc.update(
        """
        UPDATE activity_type
        SET name=?, icon_key=?, metric_type=?, unit=?, pb_enabled=?, soft_limit=?, hard_limit=?, sort_order=?, is_active=?, version=version+1, updated_at=now()
        WHERE id=?
        """,
        name, icon, metric, unit, metricChanged ? pb : row.get("pb_enabled"), soft, hard, sortOrder, active, id);
    if (!active && Boolean.TRUE.equals(row.get("is_active"))) {
      checkInService.recompute(principal.childId(), Times.businessDate(clock));
    }
    return typeById(id);
  }

  private void removeFutureUnfinishedItems(String typeId) {
    jdbc.update(
        "UPDATE weekly_plan_item SET status = 'removed', updated_at = now() WHERE activity_type_id = ? AND business_date >= ? AND status IN ('pending','candidate')",
        typeId, java.sql.Date.valueOf(Times.businessDate(clock)));
  }

  public Map<String, Object> getWeek(AuthPrincipal principal, LocalDate weekStart) {
    AuthService.requireDadOrDevice(principal);
    requireMonday(weekStart);
    List<Map<String, Object>> plans = jdbc.queryForList(
        "SELECT * FROM weekly_plan WHERE child_id = ? AND week_start = ?",
        principal.childId(), java.sql.Date.valueOf(weekStart));
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("weekStart", weekStart.toString());
    data.put("weekEnd", weekStart.plusDays(6).toString());
    if (plans.isEmpty()) {
      data.put("status", null);
      data.put("version", 0);
      data.put("editable", true);
      data.put("days", emptyDays(weekStart));
      return data;
    }
    Map<String, Object> plan = plans.getFirst();
    data.put("status", plan.get("status"));
    data.put("version", plan.get("version"));
    data.put("editable", true);
    data.put("days", daysOf(principal.childId(), weekStart, (String) plan.get("id")));
    return data;
  }

  @Transactional
  public Map<String, Object> saveWeek(AuthPrincipal principal, LocalDate weekStart, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    requireMonday(weekStart);
    LocalDate today = Times.businessDate(clock);
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> incomingDays = (List<Map<String, Object>>) body.getOrDefault("days", List.of());
    validateWeekItems(principal.familyId(), weekStart, today, incomingDays);
    List<Map<String, Object>> existing = jdbc.queryForList(
        "SELECT * FROM weekly_plan WHERE child_id = ? AND week_start = ?",
        principal.childId(), java.sql.Date.valueOf(weekStart));
    int incomingVersion = body.get("version") == null ? 0 : ((Number) body.get("version")).intValue();
    String planId;
    if (existing.isEmpty()) {
      if (incomingVersion != 0) {
        throw ApiException.versionConflict(0, today.toString(), getWeek(principal, weekStart));
      }
      planId = Ulids.next();
      String copied = null;
      if (body.get("copiedFromWeekStart") != null) {
        LocalDate src = LocalDate.parse(String.valueOf(body.get("copiedFromWeekStart")));
        List<String> ids = jdbc.query(
            "SELECT id FROM weekly_plan WHERE child_id = ? AND week_start = ?",
            (rs, i) -> rs.getString(1), principal.childId(), java.sql.Date.valueOf(src));
        copied = ids.isEmpty() ? null : ids.getFirst();
      }
      jdbc.update(
          "INSERT INTO weekly_plan (id, family_id, child_id, week_start, week_end, copied_from_plan_id) VALUES (?,?,?,?,?,?)",
          planId, principal.familyId(), principal.childId(), java.sql.Date.valueOf(weekStart),
          java.sql.Date.valueOf(weekStart.plusDays(6)), copied);
    } else {
      Map<String, Object> plan = existing.getFirst();
      int current = ((Number) plan.get("version")).intValue();
      if (incomingVersion != current) {
        throw ApiException.versionConflict(current, today.toString(), getWeek(principal, weekStart));
      }
      planId = (String) plan.get("id");
      jdbc.update("UPDATE weekly_plan SET version = version + 1, saved_at = now(), updated_at = now() WHERE id = ?", planId);
    }
    List<Map<String, Object>> days = incomingDays;
    for (Map<String, Object> day : days) {
      LocalDate date = LocalDate.parse(String.valueOf(day.get("businessDate")));
      if (date.isBefore(weekStart) || date.isAfter(weekStart.plusDays(6))) {
        throw ApiException.badRequest("日期不在本周范围内");
      }
      if (date.isBefore(today)) {
        continue;
      }
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> items = (List<Map<String, Object>>) day.getOrDefault("items", List.of());
      if (items.size() > 8) {
        throw ApiException.validation("每天最多 8 项", List.of(new ApiError("items", "max 8")));
      }
      replaceDay(principal, planId, date, items);
    }
    boolean involvesToday = days.stream().anyMatch(day -> today.equals(LocalDate.parse(String.valueOf(day.get("businessDate")))));
    if (involvesToday) {
      checkInService.recompute(principal.childId(), today);
    }
    Map<String, Object> result = new ApiDataMap(getWeek(principal, weekStart));
    result.put("checkIn", checkInService.view(principal.childId(), today));
    result.put("optionalAssignment", null);
    return result;
  }

  public Map<String, Object> copyPreview(AuthPrincipal principal, LocalDate weekStart, String mode) {
    AuthService.requireDevice(principal);
    requireMonday(weekStart);
    LocalDate source = weekStart.minusDays(7);
    List<Map<String, Object>> sourcePlans = jdbc.queryForList(
        "SELECT * FROM weekly_plan WHERE child_id = ? AND week_start = ?",
        principal.childId(), java.sql.Date.valueOf(source));
    int skipped = 0;
    List<Map<String, Object>> days = new ArrayList<>();
    for (int i = 0; i < 7; i++) {
      LocalDate targetDate = weekStart.plusDays(i);
      LocalDate sourceDate = source.plusDays(i);
      List<Map<String, Object>> items = new ArrayList<>();
      if (!sourcePlans.isEmpty()) {
        List<Map<String, Object>> srcItems = jdbc.queryForList(
            """
            SELECT i.*, t.is_active, t.code, t.category, t.metric_type, t.name FROM weekly_plan_item i
            JOIN activity_type t ON t.id = i.activity_type_id
            WHERE i.weekly_plan_id = ? AND i.business_date = ? AND i.status <> 'removed'
            ORDER BY i.display_order, i.id
            """,
            sourcePlans.getFirst().get("id"), java.sql.Date.valueOf(sourceDate));
        Set<String> targetTypes = new HashSet<>(jdbc.query(
            "SELECT activity_type_id FROM weekly_plan_item WHERE child_id = ? AND business_date = ? AND status <> 'removed'",
            (rs, n) -> rs.getString(1), principal.childId(), java.sql.Date.valueOf(targetDate)));
        for (Map<String, Object> item : srcItems) {
          if (!Boolean.TRUE.equals(item.get("is_active")) || learningScope.isHiddenType(item)) {
            skipped++;
            continue;
          }
          Map<String, Object> view = new LinkedHashMap<>();
          view.put("activityTypeId", item.get("activity_type_id"));
          view.put("requirementType", "MANDATORY");
          view.put("conflict", targetTypes.contains(item.get("activity_type_id")) ? "kept_target_type" : null);
          items.add(view);
        }
      }
      days.add(Map.of("businessDate", targetDate.toString(), "items", items));
    }
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("sourceWeekStart", source.toString());
    data.put("skippedInactiveCount", skipped);
    data.put("mode", mode == null ? "merge" : mode);
    data.put("days", days);
    return data;
  }

  private void replaceDay(AuthPrincipal principal, String planId, LocalDate date, List<Map<String, Object>> items) {
    List<Map<String, Object>> current = jdbc.queryForList(
        """
        SELECT i.*, t.code, t.category, t.metric_type, t.name, t.is_active
        FROM weekly_plan_item i
        JOIN activity_type t ON t.id = i.activity_type_id
        WHERE i.weekly_plan_id = ? AND i.business_date = ? AND i.status <> 'removed'
        """,
        planId, java.sql.Date.valueOf(date));
    Set<String> incomingTypes = new HashSet<>();
    int order = 0;
    for (Map<String, Object> item : items) {
      String typeId = String.valueOf(item.get("activityTypeId"));
      incomingTypes.add(typeId);
      Map<String, Object> found = current.stream().filter(c -> typeId.equals(c.get("activity_type_id"))).findFirst().orElse(null);
      if (found == null) {
        jdbc.update(
            """
            INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, display_order, status)
            VALUES (?,?,?,?,?,?,?,?)
            """,
            Ulids.next(), planId, principal.childId(), java.sql.Date.valueOf(date), typeId, "MANDATORY", order++, "pending");
      } else if (isProtected(found)) {
        jdbc.update("UPDATE weekly_plan_item SET display_order=?, updated_at=now() WHERE id=?",
            order++, found.get("id"));
      } else {
        jdbc.update(
            """
            UPDATE weekly_plan_item
            SET requirement_type='MANDATORY', display_order=?,
                status=CASE WHEN status='candidate' THEN 'pending' ELSE status END,
                updated_at=now()
            WHERE id=?
            """,
            order++, found.get("id"));
      }
    }
    for (Map<String, Object> old : current) {
      if (!incomingTypes.contains(old.get("activity_type_id"))) {
        if (!isVisiblePlanItem(old)) {
          continue;
        }
        if (isProtected(old)) {
          throw ApiException.conflict("STATE_CONFLICT", "已完成或已锁定的项目不能移除", null);
        }
        jdbc.update("UPDATE weekly_plan_item SET status='removed', updated_at=now() WHERE id=?", old.get("id"));
      }
    }
  }

  private boolean isProtected(Map<String, Object> item) {
    return "completed".equals(item.get("status")) || item.get("locked_at") != null;
  }

  private boolean isVisiblePlanItem(Map<String, Object> item) {
    if (learningScope.enabled()) {
      return true;
    }
    return !learningScope.isHiddenType(item) && !learningScope.isInactive(item);
  }

  private List<Map<String, Object>> daysOf(String childId, LocalDate weekStart, String planId) {
    List<Map<String, Object>> days = new ArrayList<>();
    LocalDate today = Times.businessDate(clock);
    for (int i = 0; i < 7; i++) {
      LocalDate date = weekStart.plusDays(i);
      boolean historicalDate = date.isBefore(today);
      Set<String> completedIds = new HashSet<>(checkInService.completedItemIds(childId, date));
      List<Map<String, Object>> items = jdbc.query(
          """
          SELECT i.*, t.code, t.name FROM weekly_plan_item i
          JOIN activity_type t ON t.id = i.activity_type_id
          WHERE i.weekly_plan_id = ? AND i.business_date = ? AND """ + " " + learningScope.planItemSqlForDate("i", "t", historicalDate) + """
          ORDER BY i.display_order, i.id
          """,
          (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            String itemId = rs.getString("id");
            m.put("id", itemId);
            m.put("activityTypeId", rs.getString("activity_type_id"));
            m.put("code", rs.getString("code"));
            m.put("name", rs.getString("name"));
            m.put("requirementType", "MANDATORY");
            m.put("displayOrder", rs.getInt("display_order"));
            m.put("status", completedIds.contains(itemId) ? "completed" : "pending");
            m.put("locked", rs.getTimestamp("locked_at") != null);
            return m;
          },
          planId, java.sql.Date.valueOf(date));
      List<Map<String, Object>> deduped = new ArrayList<>();
      Set<String> seen = new HashSet<>();
      for (Map<String, Object> item : items) {
        if (seen.add(String.valueOf(item.get("id")))) {
          deduped.add(item);
        }
      }
      Map<String, Object> day = new LinkedHashMap<>();
      day.put("businessDate", date.toString());
      day.put("editable", !date.isBefore(today));
      day.put("isRestDay", deduped.isEmpty());
      day.put("items", deduped);
      day.put("mandatoryCount", deduped.size());
      day.put("poolCount", 0);
      day.put("expectedDrawCount", 0);
      days.add(day);
    }
    return days;
  }

  private List<Map<String, Object>> emptyDays(LocalDate weekStart) {
    List<Map<String, Object>> days = new ArrayList<>();
    for (int i = 0; i < 7; i++) {
      LocalDate date = weekStart.plusDays(i);
      Map<String, Object> day = new LinkedHashMap<>();
      day.put("businessDate", date.toString());
      day.put("editable", true);
      day.put("isRestDay", false);
      day.put("items", List.of());
      day.put("mandatoryCount", 0);
      day.put("poolCount", 0);
      day.put("expectedDrawCount", 0);
      days.add(day);
    }
    return days;
  }

  private void validateWeekItems(String familyId, LocalDate weekStart, LocalDate today, List<Map<String, Object>> days) {
    if (days == null) {
      return;
    }
    for (Map<String, Object> day : days) {
      LocalDate date = LocalDate.parse(String.valueOf(day.get("businessDate")));
      if (date.isBefore(weekStart) || date.isAfter(weekStart.plusDays(6)) || date.isBefore(today)) {
        continue;
      }
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> items = (List<Map<String, Object>>) day.getOrDefault("items", List.of());
      Set<String> seenTypes = new HashSet<>();
      for (Map<String, Object> item : items) {
        String typeId = String.valueOf(item.get("activityTypeId"));
        if (!seenTypes.add(typeId)) {
          throw ApiException.validation("同一天不能重复安排同一项目", List.of(new ApiError("activityTypeId", typeId)));
        }
        if (item.get("requirementType") != null) {
          String req = String.valueOf(item.get("requirementType"));
          if (!"MANDATORY".equals(req) && !"OPTIONAL_POOL".equals(req)) {
            throw ApiException.validation("项目类型无效", List.of(new ApiError("requirementType", req)));
          }
        }
        if (learningScope.disabled()) {
          Map<String, Object> type = learningScope.findType(familyId, typeId);
          if (learningScope.isPlanRejected(type)) {
            throw ApiException.validation("计划包含当前不可用的项目", List.of(new ApiError("activityTypeId", typeId)));
          }
        }
      }
    }
  }

  private void requireMonday(LocalDate weekStart) {
    if (weekStart.getDayOfWeek() != DayOfWeek.MONDAY) {
      throw ApiException.badRequest("weekStart 必须是周一");
    }
  }

  private Map<String, Object> requireType(String familyId, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM activity_type WHERE id = ? AND family_id = ?", id, familyId);
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    return rows.getFirst();
  }

  private Map<String, Object> typeById(String id) {
    return typeViewMap(jdbc.queryForMap("SELECT * FROM activity_type WHERE id = ?", id));
  }

  private Map<String, Object> typeView(java.sql.ResultSet rs) throws java.sql.SQLException {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", rs.getString("id"));
    m.put("code", rs.getString("code"));
    m.put("name", rs.getString("name"));
    m.put("category", rs.getString("category"));
    m.put("iconKey", rs.getString("icon_key"));
    m.put("metricType", rs.getString("metric_type"));
    m.put("unit", rs.getString("unit"));
    m.put("pbEnabled", rs.getBoolean("pb_enabled"));
    m.put("softLimit", rs.getObject("soft_limit"));
    m.put("hardLimit", rs.getObject("hard_limit"));
    m.put("isPreset", rs.getBoolean("is_preset"));
    m.put("isActive", rs.getBoolean("is_active"));
    m.put("sortOrder", rs.getInt("sort_order"));
    m.put("version", rs.getInt("version"));
    return m;
  }

  private Map<String, Object> typeViewMap(Map<String, Object> row) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", row.get("id"));
    m.put("code", row.get("code"));
    m.put("name", row.get("name"));
    m.put("category", row.get("category"));
    m.put("iconKey", row.get("icon_key"));
    m.put("metricType", row.get("metric_type"));
    m.put("unit", row.get("unit"));
    m.put("pbEnabled", row.get("pb_enabled"));
    m.put("softLimit", row.get("soft_limit"));
    m.put("hardLimit", row.get("hard_limit"));
    m.put("isPreset", row.get("is_preset"));
    m.put("isActive", row.get("is_active"));
    m.put("sortOrder", row.get("sort_order"));
    m.put("version", row.get("version"));
    return m;
  }

  private String defaultUnit(String metric) {
    return switch (metric) {
      case "minutes" -> "分钟";
      case "count" -> "个";
      default -> null;
    };
  }
}
