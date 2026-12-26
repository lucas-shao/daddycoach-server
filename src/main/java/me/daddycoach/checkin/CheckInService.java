package me.daddycoach.checkin;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import me.daddycoach.auth.AuthService;
import me.daddycoach.challenge.ChallengeService;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Jsons;
import me.daddycoach.common.Times;
import me.daddycoach.common.Ulids;
import me.daddycoach.common.ApiDataMap;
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
    data.put("plan", planView(principal.childId(), d));
    data.put("checkIn", view(principal.childId(), d));
    data.put("optionalAssignment", assignmentView(principal.childId(), d));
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
  public void ensureAssignment(String childId, LocalDate date) {
    List<Map<String, Object>> existing = jdbc.queryForList(
        "SELECT * FROM daily_optional_assignment WHERE child_id = ? AND business_date = ?",
        childId, java.sql.Date.valueOf(date));
    if (!existing.isEmpty()) {
      return;
    }
    List<Map<String, Object>> plans = jdbc.queryForList(
        "SELECT p.* FROM weekly_plan p WHERE p.child_id = ? AND p.week_start <= ? AND p.week_end >= ?",
        childId, java.sql.Date.valueOf(date), java.sql.Date.valueOf(date));
    if (plans.isEmpty()) {
      return;
    }
    List<String> assigned = pickAssignedIds(childId, date);
    if (!assigned.isEmpty()) {
      jdbc.update(
          "UPDATE weekly_plan_item SET status = 'pending', updated_at = now() WHERE id = ?",
          assigned.getFirst());
    }
    jdbc.update(
        """
        INSERT INTO daily_optional_assignment (id, child_id, business_date, plan_version, assigned_item_ids)
        VALUES (?,?,?,?,?::jsonb)
        """,
        Ulids.next(), childId, java.sql.Date.valueOf(date), plans.getFirst().get("version"), jsons.write(assigned));
  }

  @Transactional
  public Map<String, Object> recompute(String childId, LocalDate date) {
    ensureAssignment(childId, date);
    List<Map<String, Object>> plans = jdbc.queryForList(
        "SELECT * FROM weekly_plan WHERE child_id = ? AND week_start <= ? AND week_end >= ?",
        childId, java.sql.Date.valueOf(date), java.sql.Date.valueOf(date));
    List<String> planned = new ArrayList<>();
    String planId = null;
    if (!plans.isEmpty()) {
      planId = (String) plans.getFirst().get("id");
      planned.addAll(visibleMandatoryIds(childId, date));
      List<Map<String, Object>> assignment = jdbc.queryForList(
          "SELECT * FROM daily_optional_assignment WHERE child_id = ? AND business_date = ?",
          childId, java.sql.Date.valueOf(date));
      if (!assignment.isEmpty()) {
        planned.addAll(filterVisibleItemIds(jsons.stringList(String.valueOf(assignment.getFirst().get("assigned_item_ids")))));
      }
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
        jdbc.update("UPDATE weekly_plan_item SET status = CASE WHEN requirement_type = 'OPTIONAL_POOL' THEN 'pending' ELSE 'pending' END, completed_at = NULL, updated_at = now() WHERE id = ? AND status = 'completed'", itemId);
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
      jdbc.update("UPDATE daily_optional_assignment SET locked_at = COALESCE(locked_at, now()) WHERE child_id = ? AND business_date = ?",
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
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM daily_optional_assignment WHERE child_id = ? AND business_date = ?",
        childId, java.sql.Date.valueOf(date));
    if (rows.isEmpty()) {
      return computedAssignmentView(childId, date);
    }
    Map<String, Object> row = rows.getFirst();
    List<String> assigned = filterVisibleItemIds(jsons.stringList(String.valueOf(row.get("assigned_item_ids"))));
    List<String> started = jsons.stringList(String.valueOf(row.get("started_item_ids")));
    List<Map<String, Object>> items = new ArrayList<>();
    for (String id : assigned) {
      List<Map<String, Object>> found = jdbc.queryForList(
          "SELECT i.*, t.name, t.id AS type_id, t.code, t.category, t.metric_type, t.is_active FROM weekly_plan_item i JOIN activity_type t ON t.id = i.activity_type_id WHERE i.id = ?", id);
      if (found.isEmpty() || learningScope.isHiddenType(found.getFirst())) {
        continue;
      }
      Map<String, Object> item = found.getFirst();
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("planItemId", id);
      view.put("activityTypeId", item.get("activity_type_id"));
      view.put("name", item.get("name"));
      view.put("started", started.contains(id));
      view.put("completed", itemCompleted(childId, id, date));
      view.put("explained", false);
      items.add(view);
    }
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("id", row.get("id"));
    data.put("businessDate", date.toString());
    data.put("assignedItemIds", assigned);
    data.put("assignedItems", items);
    data.put("startedItemIds", started);
    data.put("swapRemaining", Boolean.TRUE.equals(row.get("swap_used")) ? 0 : 1);
    data.put("swapUsed", row.get("swap_used"));
    data.put("canSwap", !Boolean.TRUE.equals(row.get("swap_used")) && row.get("locked_at") == null);
    data.put("locked", row.get("locked_at") != null);
    data.put("version", row.get("version"));
    data.put("replacementHistory", jsons.mapper().convertValue(
        jsons.read(String.valueOf(row.get("replacement_history")), Object.class), List.class));
    return data;
  }

  @Transactional
  public Map<String, Object> startAssignment(AuthPrincipal principal, String id, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    Map<String, Object> row = assignment(principal.childId(), id);
    checkVersion(row, body);
    String persistedId = String.valueOf(row.get("id"));
    String itemId = String.valueOf(body.get("planItemId"));
    List<String> started = new ArrayList<>(jsons.stringList(String.valueOf(row.get("started_item_ids"))));
    if (!started.contains(itemId)) {
      started.add(itemId);
    }
    jdbc.update("UPDATE daily_optional_assignment SET started_item_ids = ?::jsonb, version = version + 1 WHERE id = ?",
        jsons.write(started), persistedId);
    return assignmentView(principal.childId(), ((java.sql.Date) row.get("business_date")).toLocalDate());
  }

  @Transactional
  public Map<String, Object> swapAssignment(AuthPrincipal principal, String id, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    Map<String, Object> row = assignment(principal.childId(), id);
    checkVersion(row, body);
    if (Boolean.TRUE.equals(row.get("swap_used")) || row.get("locked_at") != null) {
      throw ApiException.conflict("STATE_CONFLICT", "今天已经不能再换了", null);
    }
    String itemId = String.valueOf(body.get("planItemId"));
    List<String> started = jsons.stringList(String.valueOf(row.get("started_item_ids")));
    if (started.contains(itemId)) {
      throw ApiException.conflict("STATE_CONFLICT", "已经开始的项目不能换", null);
    }
    LocalDate date = ((java.sql.Date) row.get("business_date")).toLocalDate();
    List<String> assigned = new ArrayList<>(jsons.stringList(String.valueOf(row.get("assigned_item_ids"))));
    List<String> pool = jdbc.query(
        """
        SELECT i.id FROM weekly_plan_item i
        JOIN activity_type t ON t.id = i.activity_type_id
        WHERE i.child_id = ? AND i.business_date = ? AND i.requirement_type = 'OPTIONAL_POOL' AND i.status <> 'removed'
          AND t.is_active = true AND """ + " " + learningScope.visibleTypeSql("t") + """

        """,
        (rs, i) -> rs.getString(1), principal.childId(), java.sql.Date.valueOf(date));
    List<String> candidates = pool.stream().filter(p -> !assigned.contains(p)).toList();
    Map<String, Object> result = new LinkedHashMap<>();
    if (candidates.isEmpty()) {
      result.putAll(assignmentView(principal.childId(), date));
      result.put("noCandidateReason", "没有其他可换的项目");
      result.put("checkIn", view(principal.childId(), date));
      return result;
    }
    String next = candidates.getFirst();
    assigned.remove(itemId);
    assigned.add(next);
    jdbc.update("UPDATE weekly_plan_item SET status = 'candidate' WHERE id = ?", itemId);
    jdbc.update("UPDATE weekly_plan_item SET status = 'pending' WHERE id = ?", next);
    List<Object> history = new ArrayList<>();
    history.add(Map.of("fromItemId", itemId, "toItemId", next, "at", Times.format(clock.instant())));
    jdbc.update(
        "UPDATE daily_optional_assignment SET assigned_item_ids=?::jsonb, swap_used=true, replacement_history=?::jsonb, version=version+1 WHERE id=?",
        jsons.write(assigned), jsons.write(history), row.get("id"));
    recompute(principal.childId(), date);
    result.putAll(assignmentView(principal.childId(), date));
    result.put("checkIn", view(principal.childId(), date));
    return result;
  }

  public Map<String, Object> getAssignment(AuthPrincipal principal, LocalDate date) {
    AuthService.requireDadOrDevice(principal);
    LocalDate d = date == null ? Times.businessDate(clock) : date;
    Map<String, Object> view = assignmentView(principal.childId(), d);
    return view == null ? Map.of("businessDate", d.toString(), "assignedItems", List.of()) : view;
  }

  public List<String> remainingItemIds(String childId, LocalDate date) {
    DaySnapshot snapshot = computeDay(childId, date);
    return snapshot.planned().stream().filter(id -> !snapshot.completed().contains(id)).toList();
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
      plan.put("mandatory", List.of());
      plan.put("optional", List.of());
      return plan;
    }
    List<Map<String, Object>> items = jdbc.query(
        """
        SELECT i.*, t.code, t.name FROM weekly_plan_item i JOIN activity_type t ON t.id = i.activity_type_id
        WHERE i.child_id = ? AND i.business_date = ? AND """ + " " + learningScope.visiblePlanItemSql("i", "t") + """
         ORDER BY i.display_order
        """,
        (rs, i) -> {
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("planItemId", rs.getString("id"));
          m.put("activityTypeId", rs.getString("activity_type_id"));
          m.put("code", rs.getString("code"));
          m.put("name", rs.getString("name"));
          String itemId = rs.getString("id");
          m.put("status", displayItemStatus(childId, itemId, date, rs.getString("status")));
          m.put("requirementType", rs.getString("requirement_type"));
          m.put("explained", false);
          m.put("completedLater", false);
          return m;
        },
        childId, java.sql.Date.valueOf(date));
    List<String> assigned = resolvedAssignedIds(childId, date);
    List<String> assignedFinal = assigned;
    List<Map<String, Object>> mandatory = items.stream().filter(i -> "MANDATORY".equals(i.get("requirementType"))).toList();
    List<Map<String, Object>> optional = items.stream().filter(i -> assignedFinal.contains(i.get("planItemId"))).toList();
    plan.put("state", items.isEmpty() ? "rest" : "planned");
    plan.put("mandatory", mandatory);
    plan.put("optional", optional);
    return plan;
  }

  private Map<String, Object> greetingFor(String familyId, LocalDate date) {
    return greetingService.greetingFor(familyId, date);
  }

  private List<Map<String, Object>> reasons(String childId, LocalDate date) {
    return jdbc.query(
        "SELECT id, target_item_ids, status, version FROM incomplete_reason WHERE child_id = ? AND business_date = ? AND status = 'active'",
        (rs, i) -> {
          Map<String, Object> item = new LinkedHashMap<>();
          item.put("id", rs.getString("id"));
          item.put("targetItemIds", filterVisibleItemIds(jsons.stringList(rs.getString("target_item_ids"))));
          item.put("status", rs.getString("status"));
          item.put("version", rs.getInt("version"));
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
      planned.addAll(visibleMandatoryIds(childId, date));
      planned.addAll(filterVisibleItemIds(resolvedAssignedIds(childId, date)));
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

  private List<String> resolvedAssignedIds(String childId, LocalDate date) {
    List<Map<String, Object>> assignment = jdbc.queryForList(
        "SELECT assigned_item_ids FROM daily_optional_assignment WHERE child_id = ? AND business_date = ?",
        childId, java.sql.Date.valueOf(date));
    if (!assignment.isEmpty()) {
      return jsons.stringList(String.valueOf(assignment.getFirst().get("assigned_item_ids")));
    }
    return pickAssignedIds(childId, date);
  }

  private List<String> pickAssignedIds(String childId, LocalDate date) {
    List<Map<String, Object>> plans = jdbc.queryForList(
        "SELECT p.id FROM weekly_plan p WHERE p.child_id = ? AND p.week_start <= ? AND p.week_end >= ?",
        childId, java.sql.Date.valueOf(date), java.sql.Date.valueOf(date));
    if (plans.isEmpty()) {
      return List.of();
    }
    List<String> pool = jdbc.query(
        """
        SELECT i.id FROM weekly_plan_item i
        JOIN activity_type t ON t.id = i.activity_type_id
        WHERE i.child_id = ? AND i.business_date = ? AND i.requirement_type = 'OPTIONAL_POOL'
          AND i.status <> 'removed' AND t.is_active = true
          AND """ + " " + learningScope.visibleTypeSql("t") + """

        """,
        (rs, i) -> rs.getString(1), childId, java.sql.Date.valueOf(date));
    if (pool.isEmpty()) {
      return List.of();
    }
    return List.of(pool.get(new Random(date.toEpochDay() + childId.hashCode()).nextInt(pool.size())));
  }

  private Map<String, Object> computedAssignmentView(String childId, LocalDate date) {
    List<Map<String, Object>> plans = jdbc.queryForList(
        "SELECT p.id FROM weekly_plan p WHERE p.child_id = ? AND p.week_start <= ? AND p.week_end >= ?",
        childId, java.sql.Date.valueOf(date), java.sql.Date.valueOf(date));
    if (plans.isEmpty()) {
      return null;
    }
    List<String> assigned = pickAssignedIds(childId, date);
    List<Map<String, Object>> items = new ArrayList<>();
    for (String id : assigned) {
      List<Map<String, Object>> found = jdbc.queryForList(
          "SELECT i.*, t.name, t.id AS type_id FROM weekly_plan_item i JOIN activity_type t ON t.id = i.activity_type_id WHERE i.id = ?", id);
      if (found.isEmpty()) {
        continue;
      }
      Map<String, Object> item = found.getFirst();
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("planItemId", id);
      view.put("activityTypeId", item.get("activity_type_id"));
      view.put("name", item.get("name"));
      view.put("started", false);
      view.put("completed", itemCompleted(childId, id, date));
      view.put("explained", false);
      items.add(view);
    }
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("id", computedAssignmentId(childId, date));
    data.put("businessDate", date.toString());
    data.put("assignedItemIds", assigned);
    data.put("assignedItems", items);
    data.put("startedItemIds", List.of());
    data.put("swapRemaining", 1);
    data.put("swapUsed", false);
    data.put("canSwap", true);
    data.put("locked", false);
    data.put("version", 1);
    data.put("replacementHistory", List.of());
    return data;
  }

  static String computedAssignmentId(String childId, LocalDate date) {
    return Hashes.sha256Hex(childId + "|" + date).substring(0, 26);
  }

  private String displayItemStatus(String childId, String itemId, LocalDate date, String storedStatus) {
    if (itemCompleted(childId, itemId, date)) {
      return "completed";
    }
    if ("completed".equals(storedStatus)) {
      return "pending";
    }
    return storedStatus;
  }

  private record DaySnapshot(List<String> planned, List<String> completed, List<String> explained, String status, int streak) {}

  private Map<String, Object> assignment(String childId, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM daily_optional_assignment WHERE id = ? AND child_id = ?", id, childId);
    if (!rows.isEmpty()) {
      return rows.getFirst();
    }
    LocalDate computedDate = dateForComputedAssignmentId(childId, id);
    if (computedDate == null) {
      throw ApiException.notFound();
    }
    List<Map<String, Object>> existing = jdbc.queryForList(
        "SELECT * FROM daily_optional_assignment WHERE child_id = ? AND business_date = ?",
        childId, java.sql.Date.valueOf(computedDate));
    if (!existing.isEmpty()) {
      return existing.getFirst();
    }
    ensureAssignment(childId, computedDate);
    existing = jdbc.queryForList(
        "SELECT * FROM daily_optional_assignment WHERE child_id = ? AND business_date = ?",
        childId, java.sql.Date.valueOf(computedDate));
    if (existing.isEmpty()) {
      throw ApiException.notFound();
    }
    return existing.getFirst();
  }

  private LocalDate dateForComputedAssignmentId(String childId, String id) {
    if (id == null || id.isBlank()) {
      return null;
    }
    List<LocalDate> dates = jdbc.query(
        """
        SELECT DISTINCT d FROM (
          SELECT generate_series(week_start, week_end, interval '1 day')::date AS d
          FROM weekly_plan WHERE child_id = ?
        ) days
        """,
        (rs, i) -> rs.getDate(1).toLocalDate(), childId);
    for (LocalDate date : dates) {
      if (id.equals(computedAssignmentId(childId, date))) {
        return date;
      }
    }
    return null;
  }

  private List<String> visibleMandatoryIds(String childId, LocalDate date) {
    return jdbc.query(
        """
        SELECT i.id FROM weekly_plan_item i
        JOIN activity_type t ON t.id = i.activity_type_id
        WHERE i.child_id = ? AND i.business_date = ? AND i.requirement_type = 'MANDATORY' AND """
            + " " + learningScope.visiblePlanItemSql("i", "t"),
        (rs, i) -> rs.getString(1), childId, java.sql.Date.valueOf(date));
  }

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
      if (!found.isEmpty() && !learningScope.isHiddenType(found.getFirst()) && !learningScope.isInactive(found.getFirst())) {
        visible.add(itemId);
      }
    }
    return visible;
  }

  private List<Map<String, Object>> visibleActivities(String childId, LocalDate date) {
    if (learningScope.enabled()) {
      return jdbc.queryForList(
          "SELECT id, activity_type_id, value, unit, completed_at, is_breakthrough, version FROM activity_record WHERE child_id = ? AND business_date = ? AND deleted_at IS NULL ORDER BY completed_at, server_seq",
          childId, java.sql.Date.valueOf(date));
    }
    return jdbc.queryForList(
        """
        SELECT r.id, r.activity_type_id, r.value, r.unit, r.completed_at, r.is_breakthrough, r.version
        FROM activity_record r
        JOIN activity_type t ON t.id = r.activity_type_id
        WHERE r.child_id = ? AND r.business_date = ? AND r.deleted_at IS NULL
          AND t.category <> 'learning' AND t.code NOT IN ('math','english')
        ORDER BY r.completed_at, r.server_seq
        """,
        childId, java.sql.Date.valueOf(date));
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

  private void checkVersion(Map<String, Object> row, Map<String, Object> body) {
    int current = ((Number) row.get("version")).intValue();
    int version = body.get("version") == null ? -1 : ((Number) body.get("version")).intValue();
    if (version != current) {
      throw ApiException.versionConflict(current, Times.businessDate(clock).toString(), row);
    }
  }
}
