package me.daddycoach.checkin;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import me.daddycoach.auth.AuthService;
import me.daddycoach.challenge.ChallengeService;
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
    List<Map<String, Object>> days = new ArrayList<>();
    for (int i = 1; i <= ym.lengthOfMonth(); i++) {
      LocalDate d = ym.atDay(i);
      Map<String, Object> view = view(principal.childId(), d);
      Map<String, Object> day = new LinkedHashMap<>();
      day.put("businessDate", d.toString());
      day.put("status", view.get("status"));
      day.put("plannedCount", view.get("plannedCount"));
      day.put("completedCount", view.get("completedCount"));
      days.add(day);
    }
    Map<String, Object> today = view(principal.childId(), Times.businessDate(clock));
    long completed = days.stream().filter(d -> "completed".equals(d.get("status"))).count();
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("month", month);
    data.put("streakDays", today.get("streakDays"));
    data.put("monthCompletedDays", completed);
    data.put("days", days);
    return data;
  }

  public Map<String, Object> dayDetail(AuthPrincipal principal, LocalDate date) {
    AuthService.requireDadOrDevice(principal);
    Map<String, Object> plan = planView(principal.childId(), date);
    Map<String, Object> data = new ApiDataMap();
    data.put("businessDate", date.toString());
    data.put("checkIn", view(principal.childId(), date));
    data.put("items", plan.get("items"));
    data.put("mandatory", plan.get("mandatory"));
    data.put("optional", plan.get("optional"));
    data.put("activities", visibleActivities(principal.childId(), date));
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
    List<Map<String, Object>> plans = jdbc.queryForList(
        "SELECT * FROM weekly_plan WHERE child_id = ? AND week_start <= ? AND week_end >= ?",
        childId, java.sql.Date.valueOf(date), java.sql.Date.valueOf(date));
    List<String> planned = new ArrayList<>();
    String planId = null;
    if (!plans.isEmpty()) {
      planId = (String) plans.getFirst().get("id");
      planned.addAll(visiblePlanItemIds(childId, date));
    }
    List<String> completed = new ArrayList<>();
    for (String itemId : planned) {
      if (itemCompleted(childId, itemId, date)) {
        completed.add(itemId);
      }
    }
    List<String> explained = jdbc.query(
        """
        SELECT DISTINCT ri.plan_item_id FROM incomplete_reason_item ri
        JOIN incomplete_reason r ON r.id = ri.reason_id
        WHERE r.child_id = ? AND r.business_date = ? AND r.status = 'active' AND ri.active = true
        """,
        (rs, i) -> rs.getString(1), childId, java.sql.Date.valueOf(date));
    String status;
    if (plans.isEmpty()) {
      status = "unplanned";
    } else if (planned.isEmpty()) {
      status = "rest";
    } else if (completed.size() == planned.size()) {
      status = "completed";
    } else {
      List<String> remaining = planned.stream().filter(id -> !completed.contains(id)).toList();
      boolean allExplained = !remaining.isEmpty() && remaining.stream().allMatch(explained::contains);
      if (allExplained) {
        status = "explained";
      } else if (completed.isEmpty()) {
        status = "pending";
      } else {
        status = "partial";
      }
    }
    int streak = streak(childId, date, status);
    List<Map<String, Object>> existing = jdbc.queryForList(
        "SELECT * FROM daily_check_in WHERE child_id = ? AND business_date = ?",
        childId, java.sql.Date.valueOf(date));
    if (!existing.isEmpty() && sameCheckIn(existing.getFirst(), planId, planned, completed, explained, status, streak)) {
      return view(childId, date);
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
    DaySnapshot snapshot = computeDay(childId, date);
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM daily_check_in WHERE child_id = ? AND business_date = ?",
        childId, java.sql.Date.valueOf(date));
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("status", snapshot.status());
    view.put("plannedCount", snapshot.planned().size());
    view.put("completedCount", snapshot.completed().size());
    Object checkedInAt = null;
    int version = 1;
    if (!rows.isEmpty()) {
      Map<String, Object> row = rows.getFirst();
      version = ((Number) row.get("version")).intValue();
      if ("completed".equals(snapshot.status()) && row.get("checked_in_at") != null) {
        checkedInAt = Times.format(((java.sql.Timestamp) row.get("checked_in_at")).toInstant());
      }
    }
    view.put("checkedInAt", checkedInAt);
    view.put("streakDays", snapshot.streak());
    view.put("version", version);
    return view;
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
    DaySnapshot snapshot = computeDay(childId, date);
    return snapshot.planned().stream().filter(id -> !snapshot.completed().contains(id)).toList();
  }

  public String displayItemStatus(String childId, String itemId, LocalDate date, String storedStatus) {
    if (itemCompleted(childId, itemId, date)) {
      return "completed";
    }
    return "pending";
  }

  public List<String> visiblePlanItemIds(String childId, LocalDate date) {
    List<String> ids = jdbc.query(
        """
        SELECT i.id FROM weekly_plan_item i
        JOIN activity_type t ON t.id = i.activity_type_id
        WHERE i.child_id = ? AND i.business_date = ? AND """
            + " " + learningScope.planItemSqlForDate("i", "t", date.isBefore(Times.businessDate(clock))) + """
         ORDER BY i.display_order, i.id
        """,
        (rs, i) -> rs.getString(1), childId, java.sql.Date.valueOf(date));
    return new ArrayList<>(new LinkedHashSet<>(ids));
  }

  private boolean itemCompleted(String childId, String itemId, LocalDate date) {
    Map<String, Object> item = jdbc.queryForMap("SELECT * FROM weekly_plan_item WHERE id = ?", itemId);
    String typeId = (String) item.get("activity_type_id");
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

  private int streak(String childId, LocalDate date, String todayStatus) {
    int streak = 0;
    LocalDate cursor = date.minusDays(1);
    if ("completed".equals(todayStatus)) {
      streak = 1;
    }
    for (int i = 0; i < 400; i++) {
      String status = computeDay(childId, cursor, false).status();
      if ("completed".equals(status)) {
        streak++;
        cursor = cursor.minusDays(1);
        continue;
      }
      if ("rest".equals(status) || "explained".equals(status)) {
        cursor = cursor.minusDays(1);
        continue;
      }
      break;
    }
    return streak;
  }

  private Map<String, Object> planView(String childId, LocalDate date) {
    List<Map<String, Object>> plans = jdbc.queryForList(
        "SELECT * FROM weekly_plan WHERE child_id = ? AND week_start <= ? AND week_end >= ?",
        childId, java.sql.Date.valueOf(date), java.sql.Date.valueOf(date));
    Map<String, Object> plan = new LinkedHashMap<>();
    if (plans.isEmpty()) {
      plan.put("state", "unplanned");
      plan.put("items", List.of());
      plan.put("mandatory", List.of());
      plan.put("optional", List.of());
      return plan;
    }
    List<Map<String, Object>> items = jdbc.query(
        """
        SELECT i.*, t.code, t.name, t.icon_key, t.unit FROM weekly_plan_item i JOIN activity_type t ON t.id = i.activity_type_id
        WHERE i.child_id = ? AND i.business_date = ? AND """ + " " + learningScope.planItemSqlForDate("i", "t", date.isBefore(Times.businessDate(clock))) + """
         ORDER BY i.display_order, i.id
        """,
        (rs, i) -> {
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("planItemId", rs.getString("id"));
          m.put("activityTypeId", rs.getString("activity_type_id"));
          m.put("code", rs.getString("code"));
          m.put("name", rs.getString("name"));
          m.put("iconKey", rs.getString("icon_key"));
          m.put("unit", rs.getString("unit"));
          String itemId = rs.getString("id");
          m.put("status", displayItemStatus(childId, itemId, date, rs.getString("status")));
          m.put("requirementType", rs.getString("requirement_type"));
          m.put("explained", false);
          m.put("completedLater", false);
          return m;
        },
        childId, java.sql.Date.valueOf(date));
    List<Map<String, Object>> deduped = new ArrayList<>();
    LinkedHashSet<String> seen = new LinkedHashSet<>();
    for (Map<String, Object> item : items) {
      if (seen.add(String.valueOf(item.get("planItemId")))) {
        deduped.add(item);
      }
    }
    plan.put("state", deduped.isEmpty() ? "rest" : "planned");
    plan.put("items", deduped);
    plan.put("mandatory", deduped);
    plan.put("optional", List.of());
    return plan;
  }

  private Map<String, Object> greetingFor(String familyId, LocalDate date) {
    return greetingService.greetingFor(familyId, date);
  }

  private List<Map<String, Object>> reasons(String childId, LocalDate date) {
    return jdbc.query(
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
          item.put("targetItemIds", filterVisibleItemIds(jsons.stringList(rs.getString("target_item_ids"))));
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

  private DaySnapshot computeDay(String childId, LocalDate date) {
    return computeDay(childId, date, true);
  }

  private DaySnapshot computeDay(String childId, LocalDate date, boolean includeStreak) {
    List<Map<String, Object>> plans = jdbc.queryForList(
        "SELECT * FROM weekly_plan WHERE child_id = ? AND week_start <= ? AND week_end >= ?",
        childId, java.sql.Date.valueOf(date), java.sql.Date.valueOf(date));
    List<String> planned = new ArrayList<>();
    if (!plans.isEmpty()) {
      planned.addAll(visiblePlanItemIds(childId, date));
    }
    List<String> completed = new ArrayList<>();
    for (String itemId : planned) {
      if (itemCompleted(childId, itemId, date)) {
        completed.add(itemId);
      }
    }
    List<String> explained = jdbc.query(
        """
        SELECT DISTINCT ri.plan_item_id FROM incomplete_reason_item ri
        JOIN incomplete_reason r ON r.id = ri.reason_id
        WHERE r.child_id = ? AND r.business_date = ? AND r.status = 'active' AND ri.active = true
        """,
        (rs, i) -> rs.getString(1), childId, java.sql.Date.valueOf(date));
    String status;
    if (plans.isEmpty()) {
      status = "unplanned";
    } else if (planned.isEmpty()) {
      status = "rest";
    } else if (completed.size() == planned.size()) {
      status = "completed";
    } else {
      List<String> remaining = planned.stream().filter(id -> !completed.contains(id)).toList();
      boolean allExplained = !remaining.isEmpty() && remaining.stream().allMatch(explained::contains);
      if (allExplained) {
        status = "explained";
      } else if (completed.isEmpty()) {
        status = "pending";
      } else {
        status = "partial";
      }
    }
    int streakDays = includeStreak ? streak(childId, date, status) : 0;
    return new DaySnapshot(planned, completed, explained, status, streakDays);
  }

  public static String computedAssignmentId(String childId, LocalDate date) {
    return Hashes.sha256Hex(childId + "|" + date).substring(0, 26);
  }

  private record DaySnapshot(List<String> planned, List<String> completed, List<String> explained, String status, int streak) {}

  private List<String> filterVisibleItemIds(List<String> itemIds) {
    if (itemIds == null || itemIds.isEmpty() || learningScope.enabled()) {
      return itemIds == null ? List.of() : itemIds;
    }
    List<String> visible = new ArrayList<>();
    for (String itemId : itemIds) {
      List<Map<String, Object>> found = jdbc.queryForList(
          """
          SELECT t.* FROM weekly_plan_item i
          JOIN activity_type t ON t.id = i.activity_type_id
          WHERE i.id = ? AND i.status <> 'removed'
          """,
          itemId);
      if (!found.isEmpty() && !learningScope.isHiddenType(found.getFirst())) {
        visible.add(itemId);
      }
    }
    return visible;
  }

  private List<Map<String, Object>> visibleActivities(String childId, LocalDate date) {
    String sql = """
        SELECT r.id, r.activity_type_id, r.value, r.unit, r.completed_at, r.is_breakthrough, r.version,
               t.name, t.icon_key, t.unit AS type_unit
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
