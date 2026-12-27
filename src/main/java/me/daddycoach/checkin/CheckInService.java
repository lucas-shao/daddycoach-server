package me.daddycoach.checkin;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import me.daddycoach.auth.AuthService;
import me.daddycoach.challenge.ChallengeService;
import me.daddycoach.checkin.CheckInIndex.CheckInRow;
import me.daddycoach.checkin.CheckInIndex.DaySnapshot;
import me.daddycoach.checkin.CheckInIndex.PlanItem;
import me.daddycoach.checkin.CheckInIndex.PlanSpan;
import me.daddycoach.common.ApiDataMap;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Jsons;
import me.daddycoach.common.Times;
import me.daddycoach.common.Ulids;
import me.daddycoach.learning.LearningScope;
import me.daddycoach.note.DadNoteService;
import me.daddycoach.security.AuthPrincipal;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CheckInService {
  private final JdbcTemplate jdbc;
  private final Jsons jsons;
  private final Clock clock;
  private final DadNoteService dadNoteService;
  private final ChallengeService challengeService;
  private final LearningScope learningScope;
  private final GreetingService greetingService;

  public CheckInService(JdbcTemplate jdbc, Jsons jsons, Clock clock, @Lazy DadNoteService dadNoteService,
                        @Lazy ChallengeService challengeService, LearningScope learningScope,
                        GreetingService greetingService) {
    this.jdbc = jdbc;
    this.jsons = jsons;
    this.clock = clock;
    this.dadNoteService = dadNoteService;
    this.challengeService = challengeService;
    this.learningScope = learningScope;
    this.greetingService = greetingService;
  }

  public Map<String, Object> home(AuthPrincipal principal, LocalDate date) {
    AuthService.requireDevice(principal);
    LocalDate d = date == null ? Times.businessDate(clock) : date;
    Map<String, Object> data = new ApiDataMap();
    data.put("businessDate", d.toString());
    data.put("greeting", greetingFor(principal.familyId(), d));
    data.put("dadNote", dadNoteService.deviceVisibleNote(principal, d));
    data.put("latestDadTextNote", dadNoteService.latestDeviceVisibleTextNote(principal));
    data.put("plan", planView(principal.childId(), d));
    data.put("checkIn", view(principal.childId(), d));
    data.put("optionalAssignment", null);
    data.put("incompleteReasons", reasons(principal.childId(), d));
    if (learningScope.enabled()) {
      data.put("challenge", challengeService.homeSummary(principal.childId(), d));
      data.put("resume", resume(principal.childId(), d));
    } else {
      data.put("challenge", null);
      data.put("resume", null);
      data.put("mathSummary", null);
      data.put("englishSummary", null);
    }
    return data;
  }

  public Map<String, Object> greetingsToday(AuthPrincipal principal) {
    AuthService.requireDevice(principal);
    LocalDate today = Times.businessDate(clock);
    List<Map<String, Object>> upcoming = new ArrayList<>();
    for (int i = 1; i <= 7; i++) {
      upcoming.add(greetingFor(principal.familyId(), today.plusDays(i)));
    }
    return Map.of("today", greetingFor(principal.familyId(), today), "upcoming", upcoming);
  }

  public Map<String, Object> month(AuthPrincipal principal, String month) {
    AuthService.requireDadOrDevice(principal);
    YearMonth ym = YearMonth.parse(month);
    LocalDate today = Times.businessDate(clock);
    LocalDate from = ym.atDay(1).isBefore(today) ? ym.atDay(1) : today;
    LocalDate to = ym.atEndOfMonth().isAfter(today) ? ym.atEndOfMonth() : today;
    CheckInIndex index = loadIndex(principal.childId(), from.minusDays(400), to);
    List<Map<String, Object>> days = new ArrayList<>();
    for (int i = 1; i <= ym.lengthOfMonth(); i++) {
      LocalDate d = ym.atDay(i);
      DaySnapshot snapshot = index.computeDay(d, false);
      Map<String, Object> day = new LinkedHashMap<>();
      day.put("businessDate", d.toString());
      day.put("status", snapshot.status());
      day.put("plannedCount", snapshot.planned().size());
      day.put("completedCount", snapshot.completed().size());
      days.add(day);
    }
    DaySnapshot todaySnapshot = index.computeDay(today, true);
    long completed = days.stream().filter(d -> "completed".equals(d.get("status"))).count();
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("month", month);
    data.put("streakDays", todaySnapshot.streak());
    data.put("monthCompletedDays", completed);
    data.put("days", days);
    return data;
  }

  public Map<String, Object> dayDetail(AuthPrincipal principal, LocalDate date) {
    AuthService.requireDadOrDevice(principal);
    CheckInIndex index = loadIndex(principal.childId(), date.minusDays(400), date);
    Map<String, Object> plan = planView(index, principal.childId(), date);
    Map<String, Object> data = new ApiDataMap();
    data.put("businessDate", date.toString());
    data.put("checkIn", view(index, principal.childId(), date));
    data.put("items", plan.get("items"));
    data.put("mandatory", plan.get("mandatory"));
    data.put("optional", plan.get("optional"));
    data.put("activities", visibleActivities(principal.childId(), date));
    data.put("incompleteReasons", reasons(principal.childId(), date));
    if (learningScope.enabled()) {
      data.put("challenge", challengeService.homeSummary(principal.childId(), date));
    } else {
      data.put("challenge", null);
      data.put("mathSummary", null);
      data.put("englishSummary", null);
    }
    data.put("dadNote", principal.isDevice()
        ? dadNoteService.deviceVisibleNote(principal, date)
        : dadNoteService.dadVisibleNote(principal, date));
    return data;
  }

  @Transactional
  public Map<String, Object> recompute(String childId, LocalDate date) {
    CheckInIndex index = loadIndex(childId, date.minusDays(400), date);
    DaySnapshot snapshot = index.computeDay(date, true);
    String planId = index.planId(date);
    List<String> planned = snapshot.planned();
    List<String> completed = snapshot.completed();
    List<String> explained = snapshot.explained();
    String status = snapshot.status();
    int streak = snapshot.streak();
    List<Map<String, Object>> existing = jdbc.queryForList(
        "SELECT * FROM daily_check_in WHERE child_id = ? AND business_date = ?",
        childId, java.sql.Date.valueOf(date));
    if (!existing.isEmpty() && sameCheckIn(existing.getFirst(), planId, planned, completed, explained, status, streak)) {
      return view(index, childId, date);
    }
    for (String itemId : planned) {
      if (completed.contains(itemId)) {
        jdbc.update("UPDATE weekly_plan_item SET status = 'completed', completed_at = COALESCE(completed_at, now()), updated_at = now() WHERE id = ? AND status <> 'removed'", itemId);
      } else {
        jdbc.update("UPDATE weekly_plan_item SET status = 'pending', completed_at = NULL, updated_at = now() WHERE id = ? AND status = 'completed'", itemId);
      }
    }
    if (existing.isEmpty()) {
      jdbc.update(
          """
          INSERT INTO daily_check_in (id, child_id, business_date, weekly_plan_id, planned_item_ids, completed_item_ids, explained_item_ids,
            planned_count, completed_count, status, checked_in_at, streak_days)
          VALUES (?,?,?,?,?::jsonb,?::jsonb,?::jsonb,?,?,?,?,?)
          """,
          Ulids.next(), childId, java.sql.Date.valueOf(date), planId, jsons.write(planned), jsons.write(completed), jsons.write(explained),
          planned.size(), completed.size(), status,
          "completed".equals(status) ? java.sql.Timestamp.from(clock.instant()) : null,
          streak);
    } else {
      Object checked = existing.getFirst().get("checked_in_at");
      if ("completed".equals(status) && checked == null) {
        checked = java.sql.Timestamp.from(clock.instant());
      }
      if (!"completed".equals(status)) {
        checked = null;
      }
      jdbc.update(
          """
          UPDATE daily_check_in SET weekly_plan_id=?, planned_item_ids=?::jsonb, completed_item_ids=?::jsonb, explained_item_ids=?::jsonb,
            planned_count=?, completed_count=?, status=?, checked_in_at=?, streak_days=?, version=version+1, updated_at=now()
          WHERE child_id=? AND business_date=?
          """,
          planId, jsons.write(planned), jsons.write(completed), jsons.write(explained),
          planned.size(), completed.size(), status, checked, streak, childId, java.sql.Date.valueOf(date));
    }
    if ("completed".equals(status)) {
      jdbc.update("UPDATE weekly_plan_item SET locked_at = COALESCE(locked_at, now()) WHERE child_id = ? AND business_date = ?",
          childId, java.sql.Date.valueOf(date));
    }
    return view(childId, date);
  }

  public Map<String, Object> view(String childId, LocalDate date) {
    return view(loadIndex(childId, date.minusDays(400), date), childId, date);
  }

  public Map<String, Object> assignmentView(String childId, LocalDate date) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("id", computedAssignmentId(childId, date));
    data.put("businessDate", date.toString());
    data.put("assignedItemIds", List.of());
    data.put("assignedItems", List.of());
    data.put("startedItemIds", List.of());
    data.put("swapRemaining", 0);
    data.put("swapUsed", false);
    data.put("canSwap", false);
    data.put("locked", true);
    data.put("version", 1);
    data.put("replacementHistory", List.of());
    return data;
  }

  public Map<String, Object> startAssignment(AuthPrincipal principal, String id, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    throw ApiException.conflict("STATE_CONFLICT", "计划已更新，请刷新今日计划", null);
  }

  public Map<String, Object> swapAssignment(AuthPrincipal principal, String id, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    throw ApiException.conflict("STATE_CONFLICT", "计划已更新，请刷新今日计划", null);
  }

  public Map<String, Object> getAssignment(AuthPrincipal principal, LocalDate date) {
    AuthService.requireDadOrDevice(principal);
    LocalDate d = date == null ? Times.businessDate(clock) : date;
    return assignmentView(principal.childId(), d);
  }

  public List<String> remainingItemIds(String childId, LocalDate date) {
    DaySnapshot snapshot = loadIndex(childId, date, date).computeDay(date, false);
    return snapshot.planned().stream().filter(id -> !snapshot.completed().contains(id)).toList();
  }

  public String displayItemStatus(String childId, String itemId, LocalDate date, String storedStatus) {
    if (itemCompleted(childId, itemId, date)) {
      return "completed";
    }
    return "pending";
  }

  public List<String> completedItemIds(String childId, LocalDate date) {
    return loadIndex(childId, date, date).computeDay(date, false).completed();
  }

  public List<String> visiblePlanItemIds(String childId, LocalDate date) {
    return loadIndex(childId, date, date).visibleItemIds(date);
  }

  private Map<String, Object> view(CheckInIndex index, String childId, LocalDate date) {
    DaySnapshot snapshot = index.computeDay(date, true);
    CheckInRow row = index.checkIn(date);
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("status", snapshot.status());
    view.put("plannedCount", snapshot.planned().size());
    view.put("completedCount", snapshot.completed().size());
    Object checkedInAt = null;
    int version = 1;
    if (row != null) {
      version = row.version();
      if ("completed".equals(snapshot.status()) && row.checkedInAt() != null) {
        checkedInAt = Times.format(row.checkedInAt().toInstant());
      }
    }
    view.put("checkedInAt", checkedInAt);
    view.put("streakDays", snapshot.streak());
    view.put("version", version);
    return view;
  }

  private boolean itemCompleted(String childId, String itemId, LocalDate date) {
    CheckInIndex index = loadIndex(childId, date, date);
    PlanItem item = index.item(itemId);
    if (item != null) {
      return index.itemCompleted(item, date);
    }
    Map<String, Object> row = jdbc.queryForMap("SELECT * FROM weekly_plan_item WHERE id = ?", itemId);
    String typeId = (String) row.get("activity_type_id");
    Map<String, Object> type = jdbc.queryForMap("SELECT * FROM activity_type WHERE id = ?", typeId);
    String metric = (String) type.get("metric_type");
    if (learningScope.disabled() && learningScope.isLearningType(type)) {
      return false;
    }
    if ("learning".equals(metric)) {
      String code = String.valueOf(type.get("code"));
      if ("math".equals(code)) {
        Integer attempts = jdbc.queryForObject(
            """
            SELECT COUNT(*) FROM math_attempt
            WHERE child_id = ? AND business_date = ? AND verdict IN ('correct','incorrect')
            """,
            Integer.class, childId, java.sql.Date.valueOf(date));
        return attempts != null && attempts > 0;
      }
      if ("english".equals(code)) {
        Integer attempts = jdbc.queryForObject(
            """
            SELECT COUNT(*) FROM english_attempt a
            JOIN english_target t ON t.id = a.target_id
            WHERE a.child_id = ? AND a.business_date = ? AND a.validity = 'valid' AND t.target_type = 'sentence'
            """,
            Integer.class, childId, java.sql.Date.valueOf(date));
        return attempts != null && attempts > 0;
      }
      return false;
    }
    Integer n = jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_record WHERE child_id = ? AND activity_type_id = ? AND business_date = ? AND deleted_at IS NULL AND time_unconfirmed = false",
        Integer.class, childId, typeId, java.sql.Date.valueOf(date));
    return n != null && n > 0;
  }

  private Map<String, Object> planView(String childId, LocalDate date) {
    return planView(loadIndex(childId, date, date), childId, date);
  }

  private Map<String, Object> planView(CheckInIndex index, String childId, LocalDate date) {
    Map<String, Object> plan = new LinkedHashMap<>();
    if (!index.hasPlan(date)) {
      plan.put("state", "unplanned");
      plan.put("items", List.of());
      plan.put("mandatory", List.of());
      plan.put("optional", List.of());
      return plan;
    }
    List<Map<String, Object>> items = new ArrayList<>();
    LinkedHashSet<String> seen = new LinkedHashSet<>();
    for (PlanItem item : index.visibleItems(date)) {
      if (!seen.add(item.id())) {
        continue;
      }
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("planItemId", item.id());
      m.put("activityTypeId", item.activityTypeId());
      m.put("code", item.code());
      m.put("name", item.name());
      m.put("iconKey", item.iconKey());
      m.put("unit", item.unit());
      m.put("status", index.itemCompleted(item, date) ? "completed" : "pending");
      m.put("requirementType", item.requirementType());
      m.put("explained", false);
      m.put("completedLater", false);
      items.add(m);
    }
    plan.put("state", items.isEmpty() ? "rest" : "planned");
    plan.put("items", items);
    plan.put("mandatory", items);
    plan.put("optional", List.of());
    return plan;
  }

  private Map<String, Object> greetingFor(String familyId, LocalDate date) {
    return greetingService.greetingFor(familyId, date);
  }

  private List<Map<String, Object>> reasons(String childId, LocalDate date) {
    List<Map<String, Object>> rows = jdbc.query(
        """
        SELECT id, target_item_ids, status, version, transcript, reason_tag, voice_asset_id, duration_sec,
               content_deleted, content_deleted_at
        FROM incomplete_reason
        WHERE child_id = ? AND business_date = ? AND status = 'active'
        """,
        (rs, i) -> {
          boolean contentDeleted = rs.getBoolean("content_deleted") || rs.getTimestamp("content_deleted_at") != null;
          Map<String, Object> item = new ApiDataMap();
          item.put("id", rs.getString("id"));
          item.put("targetItemIds", jsons.stringList(rs.getString("target_item_ids")));
          item.put("status", rs.getString("status"));
          item.put("version", rs.getInt("version"));
          item.put("contentDeleted", contentDeleted);
          if (contentDeleted) {
            item.put("transcript", null);
            item.put("reasonTag", null);
            item.put("hasVoice", false);
            item.put("durationSec", null);
          } else {
            item.put("transcript", rs.getString("transcript"));
            item.put("reasonTag", rs.getString("reason_tag"));
            boolean hasVoice = rs.getString("voice_asset_id") != null;
            item.put("hasVoice", hasVoice);
            Integer durationSec = null;
            if (hasVoice) {
              Object duration = rs.getObject("duration_sec");
              if (duration instanceof Number number) {
                durationSec = number.intValue();
              }
            }
            item.put("durationSec", durationSec);
          }
          return item;
        },
        childId, java.sql.Date.valueOf(date));
    Set<String> hidden = hiddenReasonItemIds(rows);
    for (Map<String, Object> item : rows) {
      @SuppressWarnings("unchecked")
      List<String> targetIds = (List<String>) item.get("targetItemIds");
      item.put("targetItemIds", filterVisibleItemIds(targetIds, hidden));
    }
    return rows;
  }

  private Set<String> hiddenReasonItemIds(List<Map<String, Object>> rows) {
    if (learningScope.enabled() || rows.isEmpty()) {
      return Set.of();
    }
    LinkedHashSet<String> ids = new LinkedHashSet<>();
    for (Map<String, Object> row : rows) {
      @SuppressWarnings("unchecked")
      List<String> targetIds = (List<String>) row.get("targetItemIds");
      if (targetIds != null) {
        ids.addAll(targetIds);
      }
    }
    if (ids.isEmpty()) {
      return Set.of();
    }
    String placeholders = String.join(",", ids.stream().map(id -> "?").toList());
    List<Object> args = new ArrayList<>(ids);
    List<Map<String, Object>> found = jdbc.queryForList(
        """
        SELECT i.id, t.code, t.name, t.category, t.metric_type
        FROM weekly_plan_item i
        JOIN activity_type t ON t.id = i.activity_type_id
        WHERE i.id IN (%s) AND i.status <> 'removed'
        """.formatted(placeholders),
        args.toArray());
    Set<String> visible = new HashSet<>();
    Set<String> hidden = new HashSet<>();
    for (Map<String, Object> row : found) {
      String id = String.valueOf(row.get("id"));
      if (learningScope.isHiddenType(row)) {
        hidden.add(id);
      } else {
        visible.add(id);
      }
    }
    for (String id : ids) {
      if (!visible.contains(id)) {
        hidden.add(id);
      }
    }
    return hidden;
  }

  private Map<String, Object> resume(String childId, LocalDate date) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT id, stage FROM math_session WHERE child_id = ? AND business_date = ? AND status = 'IN_PROGRESS' ORDER BY updated_at DESC LIMIT 1",
        childId, java.sql.Date.valueOf(date));
    if (rows.isEmpty()) {
      return null;
    }
    return Map.of("mathSessionId", rows.getFirst().get("id"), "stage", rows.getFirst().get("stage"));
  }

  private CheckInIndex loadIndex(String childId, LocalDate from, LocalDate to) {
    LocalDate today = Times.businessDate(clock);
    List<PlanSpan> plans = jdbc.query(
        """
        SELECT id, week_start, week_end FROM weekly_plan
        WHERE child_id = ? AND week_end >= ? AND week_start <= ?
        """,
        (rs, i) -> new PlanSpan(
            rs.getString("id"),
            rs.getDate("week_start").toLocalDate(),
            rs.getDate("week_end").toLocalDate()),
        childId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
    String itemSql = """
        SELECT i.id, i.business_date, i.activity_type_id, i.requirement_type, i.status, i.locked_at,
               t.code, t.name, t.icon_key, t.unit, t.category, t.metric_type, t.is_active
        FROM weekly_plan_item i
        JOIN activity_type t ON t.id = i.activity_type_id
        WHERE i.child_id = ? AND i.business_date BETWEEN ? AND ? AND i.status <> 'removed'
        """ + (learningScope.disabled()
            ? " AND t.category <> 'learning' AND t.code NOT IN ('math','english') "
            : "") + """
        ORDER BY i.business_date, i.display_order, i.id
        """;
    List<PlanItem> items = jdbc.query(itemSql, (rs, i) -> {
      Map<String, Object> type = new HashMap<>();
      type.put("code", rs.getString("code"));
      type.put("name", rs.getString("name"));
      type.put("category", rs.getString("category"));
      type.put("metric_type", rs.getString("metric_type"));
      return new PlanItem(
          rs.getString("id"),
          rs.getDate("business_date").toLocalDate(),
          rs.getString("activity_type_id"),
          rs.getString("code"),
          rs.getString("name"),
          rs.getString("icon_key"),
          rs.getString("unit"),
          rs.getString("category"),
          rs.getString("metric_type"),
          rs.getString("requirement_type"),
          rs.getString("status"),
          rs.getBoolean("is_active"),
          rs.getTimestamp("locked_at") != null,
          learningScope.isLearningType(type));
    }, childId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
    Set<String> completedTypeDates = new HashSet<>();
    jdbc.query(
        """
        SELECT DISTINCT activity_type_id, business_date FROM activity_record
        WHERE child_id = ? AND business_date BETWEEN ? AND ?
          AND deleted_at IS NULL AND time_unconfirmed = false
        """,
        rs -> {
          completedTypeDates.add(rs.getString("activity_type_id") + "|" + rs.getDate("business_date").toLocalDate());
        },
        childId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
    Set<LocalDate> mathDays = new HashSet<>();
    Set<LocalDate> englishDays = new HashSet<>();
    if (learningScope.enabled()) {
      jdbc.query(
          """
          SELECT DISTINCT business_date FROM math_attempt
          WHERE child_id = ? AND business_date BETWEEN ? AND ? AND verdict IN ('correct','incorrect')
          """,
          rs -> {
            mathDays.add(rs.getDate("business_date").toLocalDate());
          },
          childId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
      jdbc.query(
          """
          SELECT DISTINCT a.business_date FROM english_attempt a
          JOIN english_target t ON t.id = a.target_id
          WHERE a.child_id = ? AND a.business_date BETWEEN ? AND ?
            AND a.validity = 'valid' AND t.target_type = 'sentence'
          """,
          rs -> {
            englishDays.add(rs.getDate("business_date").toLocalDate());
          },
          childId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
    }
    Map<LocalDate, Set<String>> explainedByDate = new HashMap<>();
    jdbc.query(
        """
        SELECT r.business_date, ri.plan_item_id FROM incomplete_reason_item ri
        JOIN incomplete_reason r ON r.id = ri.reason_id
        WHERE r.child_id = ? AND r.business_date BETWEEN ? AND ? AND r.status = 'active' AND ri.active = true
        """,
        rs -> {
          LocalDate date = rs.getDate("business_date").toLocalDate();
          explainedByDate.computeIfAbsent(date, ignored -> new LinkedHashSet<>()).add(rs.getString("plan_item_id"));
        },
        childId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
    Map<LocalDate, CheckInRow> checkIns = new HashMap<>();
    jdbc.query(
        """
        SELECT business_date, version, checked_in_at FROM daily_check_in
        WHERE child_id = ? AND business_date BETWEEN ? AND ?
        """,
        rs -> {
          checkIns.put(
              rs.getDate("business_date").toLocalDate(),
              new CheckInRow(rs.getInt("version"), rs.getTimestamp("checked_in_at")));
        },
        childId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
    return new CheckInIndex(
        today, learningScope, plans, items, completedTypeDates, mathDays, englishDays, explainedByDate, checkIns);
  }

  public static String computedAssignmentId(String childId, LocalDate date) {
    return Hashes.sha256Hex(childId + "|" + date).substring(0, 26);
  }

  private List<String> filterVisibleItemIds(List<String> itemIds, Set<String> hidden) {
    if (itemIds == null || itemIds.isEmpty() || learningScope.enabled()) {
      return itemIds == null ? List.of() : itemIds;
    }
    List<String> visible = new ArrayList<>();
    for (String itemId : itemIds) {
      if (!hidden.contains(itemId)) {
        visible.add(itemId);
      }
    }
    return visible;
  }

  private List<Map<String, Object>> visibleActivities(String childId, LocalDate date) {
    String sql = """
        SELECT r.id, r.activity_type_id, r.value, r.unit, r.completed_at, r.is_breakthrough, r.version,
               r.source, r.plan_item_id, r.business_date, t.name, t.icon_key, t.unit AS type_unit, t.metric_type
        FROM activity_record r
        JOIN activity_type t ON t.id = r.activity_type_id
        WHERE r.child_id = ? AND r.business_date = ? AND r.deleted_at IS NULL
        """ + (learningScope.disabled()
            ? " AND t.category <> 'learning' AND t.code NOT IN ('math','english') "
            : "") + """
        ORDER BY r.completed_at, r.server_seq
        """;
    return jdbc.query(sql, (rs, i) -> {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", rs.getString("id"));
      m.put("activity_type_id", rs.getString("activity_type_id"));
      m.put("activityTypeId", rs.getString("activity_type_id"));
      m.put("name", rs.getString("name"));
      m.put("iconKey", rs.getString("icon_key"));
      m.put("value", rs.getObject("value"));
      String unit = rs.getString("unit");
      m.put("unit", unit == null ? rs.getString("type_unit") : unit);
      m.put("completed_at", rs.getTimestamp("completed_at"));
      m.put("is_breakthrough", rs.getBoolean("is_breakthrough"));
      m.put("version", rs.getInt("version"));
      m.put("source", rs.getString("source"));
      m.put("planItemId", rs.getString("plan_item_id"));
      m.put("businessDate", rs.getDate("business_date").toString());
      m.put("metricType", rs.getString("metric_type"));
      return m;
    }, childId, java.sql.Date.valueOf(date));
  }

  private boolean sameCheckIn(Map<String, Object> row, String planId, List<String> planned, List<String> completed,
                              List<String> explained, String status, int streak) {
    return status.equals(String.valueOf(row.get("status")))
        && planned.size() == ((Number) row.get("planned_count")).intValue()
        && completed.size() == ((Number) row.get("completed_count")).intValue()
        && streak == ((Number) row.get("streak_days")).intValue()
        && jsons.stringList(String.valueOf(row.get("planned_item_ids"))).equals(planned)
        && jsons.stringList(String.valueOf(row.get("completed_item_ids"))).equals(completed);
  }
}
