package me.daddycoach.activity;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import me.daddycoach.auth.AuthService;
import me.daddycoach.checkin.CheckInService;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.Times;
import me.daddycoach.common.Ulids;
import me.daddycoach.learning.LearningScope;
import me.daddycoach.security.AuthPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ActivityService {
  private final JdbcTemplate jdbc;
  private final Clock clock;
  private final CheckInService checkInService;
  private final TransactionTemplate requiresNew;
  private final Map<String, Confirm> confirms = new ConcurrentHashMap<>();
  private final LearningScope learningScope;

  public ActivityService(JdbcTemplate jdbc, Clock clock, CheckInService checkInService,
                         PlatformTransactionManager transactionManager, LearningScope learningScope) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.checkInService = checkInService;
    this.learningScope = learningScope;
    this.requiresNew = new TransactionTemplate(transactionManager);
    this.requiresNew.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  @Transactional
  public Map<String, Object> create(AuthPrincipal principal, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    String typeId = String.valueOf(body.get("activityTypeId"));
    Map<String, Object> type = type(principal.familyId(), typeId);
    learningScope.rejectInactiveWrite(type);
    Integer value = body.get("value") == null ? null : ((Number) body.get("value")).intValue();
    validateValue(type, value, body.get("outlierConfirmToken") == null ? null : String.valueOf(body.get("outlierConfirmToken")), principal.childId());
    boolean offline = Boolean.TRUE.equals(body.get("offline")) || "true".equalsIgnoreCase(String.valueOf(body.get("offline")));
    boolean useServerTime = Boolean.TRUE.equals(body.get("useServerTime")) || "true".equalsIgnoreCase(String.valueOf(body.get("useServerTime")));
    Instant clientCompletedAt = body.get("completedAt") == null
        ? clock.instant()
        : java.time.OffsetDateTime.parse(normalizeInstant(String.valueOf(body.get("completedAt")))).toInstant();
    Instant completedAt = clientCompletedAt;
    LocalDate today = Times.businessDate(clock);
    LocalDate businessDate = completedAt.atZone(Times.SHANGHAI).toLocalDate();
    if (offline) {
      TimeAnomaly anomaly = detectAnomaly(clientCompletedAt, today);
      if (anomaly != null) {
        String token = body.get("timeAnomalyConfirmToken") == null ? null : String.valueOf(body.get("timeAnomalyConfirmToken"));
        if (token == null || token.isBlank() || "null".equals(token) || !consumeTimeToken(token, principal.childId(), typeId, value)) {
          String issued = issueTimeToken(principal.childId(), typeId, value, clientCompletedAt, anomaly);
          throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "TIME_ANOMALY_CONFIRM_REQUIRED",
              "这条离线记录的时间看起来不太对，请确认后再保存",
              Map.of(
                  "confirmToken", issued,
                  "clientCompletedAt", Times.format(clientCompletedAt),
                  "serverNow", Times.format(clock.instant()),
                  "suggestedBusinessDate", anomaly.suggestedBusinessDate.toString(),
                  "reason", anomaly.reason,
                  "message", "这条离线记录的时间看起来不太对，请确认后再保存"));
        }
        if (useServerTime) {
          completedAt = clock.instant();
          businessDate = today;
        } else {
          businessDate = anomaly.suggestedBusinessDate;
        }
      }
    }
    if (!offline && businessDate.isBefore(today)) {
      throw ApiException.conflict("DATE_ROLLED_OVER", "本期不支持补录前一天成绩", null);
    }
    if (businessDate.isAfter(today)) {
      businessDate = today;
    }
    String planItemId = body.get("planItemId") == null ? null : String.valueOf(body.get("planItemId"));
    String source = resolveSource(principal.childId(), typeId, businessDate, planItemId);
    String id = Ulids.next();
    boolean outlier = body.get("outlierConfirmToken") != null;
    jdbc.update(
        """
        INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source, plan_item_id, outlier_confirmed)
        VALUES (?,?,?,?,?,?,?,?,?,?)
        """,
        id, principal.childId(), typeId, java.sql.Date.valueOf(businessDate), java.sql.Timestamp.from(completedAt),
        value, type.get("unit"), source, planItemId, outlier);
    Map<String, Object> pb = updatePb(principal.childId(), type, id, value, completedAt, true);
    checkInService.recompute(principal.childId(), businessDate);
    return response(principal, id, type, pb, businessDate);
  }

  public Map<String, Object> list(AuthPrincipal principal, String typeId, String from, String to, Integer limit) {
    AuthService.requireDadOrDevice(principal);
    LocalDate today = Times.businessDate(clock);
    LocalDate fromDate = from == null ? today.minusDays(30) : LocalDate.parse(from);
    LocalDate toDate = to == null ? today : LocalDate.parse(to);
    int lim = limit == null ? 20 : Math.min(limit, 100);
    StringBuilder sql = new StringBuilder("""
        SELECT r.*, t.name, t.icon_key, t.unit AS type_unit, t.metric_type FROM activity_record r
        JOIN activity_type t ON t.id = r.activity_type_id
        WHERE r.child_id = ? AND r.deleted_at IS NULL AND r.business_date BETWEEN ? AND ?
        """);
    if (learningScope.disabled()) {
      sql.append(" AND t.category <> 'learning' AND t.code NOT IN ('math','english')");
    }
    List<Object> args = new ArrayList<>();
    args.add(principal.childId());
    args.add(java.sql.Date.valueOf(fromDate));
    args.add(java.sql.Date.valueOf(toDate));
    if (typeId != null && !typeId.isBlank()) {
      sql.append(" AND r.activity_type_id = ?");
      args.add(typeId);
    }
    sql.append(" ORDER BY r.completed_at DESC, r.server_seq DESC LIMIT ?");
    args.add(lim);
    List<Map<String, Object>> items = jdbc.query(sql.toString(), (rs, i) -> recordView(rs), args.toArray());
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("items", items);
    data.put("nextCursor", null);
    return data;
  }

  @Transactional
  public Map<String, Object> patch(AuthPrincipal principal, String id, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    Map<String, Object> rec = record(principal.childId(), id);
    int current = ((Number) rec.get("version")).intValue();
    int version = body.get("version") == null ? -1 : ((Number) body.get("version")).intValue();
    if (version != current) {
      throw ApiException.versionConflict(current, Times.businessDate(clock).toString(), rec);
    }
    Map<String, Object> type = type(principal.familyId(), (String) rec.get("activity_type_id"));
    learningScope.rejectHiddenWrite(type);
    Integer value = body.get("value") == null ? (Integer) rec.get("value") : ((Number) body.get("value")).intValue();
    validateValue(type, value, body.get("outlierConfirmToken") == null ? null : String.valueOf(body.get("outlierConfirmToken")), principal.childId());
    jdbc.update("UPDATE activity_record SET value=?, version=version+1, outlier_confirmed=?, updated_at=now() WHERE id=?",
        value, body.get("outlierConfirmToken") != null, id);
    recalcPb(principal.childId(), type);
    LocalDate date = ((java.sql.Date) rec.get("business_date")).toLocalDate();
    checkInService.recompute(principal.childId(), date);
    Map<String, Object> patched = record(principal.childId(), id);
    return response(principal, id, type, pbAfterPatch(principal.childId(), type, patched), date);
  }

  @Transactional
  public void delete(AuthPrincipal principal, String id, Integer version) {
    AuthService.requireDadOrDevice(principal);
    Map<String, Object> rec = record(principal.childId(), id);
    int current = ((Number) rec.get("version")).intValue();
    if (version != null && version != current) {
      throw ApiException.versionConflict(current, Times.businessDate(clock).toString(), rec);
    }
    jdbc.update("UPDATE activity_record SET deleted_at = now(), version = version + 1, updated_at = now() WHERE id = ?", id);
    Map<String, Object> type = type(principal.familyId(), (String) rec.get("activity_type_id"));
    recalcPb(principal.childId(), type);
    checkInService.recompute(principal.childId(), ((java.sql.Date) rec.get("business_date")).toLocalDate());
  }

  public Map<String, Object> personalBests(AuthPrincipal principal) {
    AuthService.requireDadOrDevice(principal);
    List<Map<String, Object>> types = jdbc.queryForList(
        learningScope.disabled()
            ? """
              SELECT * FROM activity_type t
              WHERE t.family_id = ? AND t.pb_enabled = true
                AND t.category <> 'learning' AND t.code NOT IN ('math','english')
                AND (t.is_active = true OR EXISTS (
                  SELECT 1 FROM personal_best pb WHERE pb.child_id = ? AND pb.activity_type_id = t.id
                ))
              ORDER BY t.sort_order, t.created_at, t.id
              """
            : """
              SELECT * FROM activity_type t
              WHERE t.family_id = ? AND t.pb_enabled = true
                AND (t.is_active = true OR EXISTS (
                  SELECT 1 FROM personal_best pb WHERE pb.child_id = ? AND pb.activity_type_id = t.id
                ))
              ORDER BY t.sort_order, t.created_at, t.id
              """,
        principal.familyId(), principal.childId());
    Map<String, Map<String, Object>> pbByType = new LinkedHashMap<>();
    for (Map<String, Object> pb : jdbc.queryForList(
        "SELECT * FROM personal_best WHERE child_id = ?", principal.childId())) {
      pbByType.put(String.valueOf(pb.get("activity_type_id")), pb);
    }
    Map<String, List<Map<String, Object>>> eventsByType = new LinkedHashMap<>();
    jdbc.query(
        """
        SELECT r.activity_type_id, e.new_value, e.previous_value, e.delta, e.achieved_at
        FROM personal_best_event e
        JOIN activity_record r ON r.id = e.record_id
        WHERE e.child_id = ? AND e.valid = true
        ORDER BY e.achieved_at DESC, e.id DESC
        """,
        rs -> {
          String typeId = rs.getString("activity_type_id");
          List<Map<String, Object>> events = eventsByType.computeIfAbsent(typeId, ignored -> new ArrayList<>());
          if (events.size() >= 5) {
            return;
          }
          Map<String, Object> event = new LinkedHashMap<>();
          event.put("newValue", rs.getInt("new_value"));
          event.put("previousValue", rs.getInt("previous_value"));
          event.put("delta", rs.getInt("delta"));
          event.put("achievedAt", Times.format(rs.getTimestamp("achieved_at").toInstant()));
          events.add(event);
        },
        principal.childId());
    List<Map<String, Object>> items = new ArrayList<>();
    for (Map<String, Object> type : types) {
      Map<String, Object> pb = pbByType.get(String.valueOf(type.get("id")));
      Map<String, Object> item = new LinkedHashMap<>();
      item.put("activityTypeId", type.get("id"));
      item.put("name", type.get("name"));
      item.put("iconKey", type.get("icon_key"));
      item.put("unit", type.get("unit"));
      item.put("isActive", type.get("is_active"));
      if (pb == null) {
        item.put("bestValue", null);
      } else {
        item.put("bestValue", pb.get("best_value"));
        item.put("achievedAt", Times.format(((java.sql.Timestamp) pb.get("achieved_at")).toInstant()));
        item.put("recordId", pb.get("record_id"));
        item.put("recentEvents", eventsByType.getOrDefault(String.valueOf(type.get("id")), List.of()));
      }
      items.add(item);
    }
    return Map.of("items", items);
  }

  public Map<String, Object> events(AuthPrincipal principal, String typeId) {
    AuthService.requireDadOrDevice(principal);
    List<Map<String, Object>> items = jdbc.query(
        """
        SELECT e.* FROM personal_best_event e
        JOIN activity_record r ON r.id = e.record_id
        WHERE e.child_id = ? AND r.activity_type_id = ? AND e.valid = true
        ORDER BY e.achieved_at DESC
        """,
        (rs, i) -> {
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("id", rs.getString("id"));
          m.put("previousValue", rs.getInt("previous_value"));
          m.put("newValue", rs.getInt("new_value"));
          m.put("delta", rs.getInt("delta"));
          m.put("achievedAt", Times.format(rs.getTimestamp("achieved_at").toInstant()));
          return m;
        },
        principal.childId(), typeId);
    return Map.of("items", items);
  }

  @Transactional
  public Map<String, Object> receipt(AuthPrincipal principal, String eventId, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    List<Map<String, Object>> existing = jdbc.queryForList(
        "SELECT * FROM celebration_receipt WHERE event_id = ? AND device_id = ?",
        eventId, principal.deviceBindingId());
    if (existing.isEmpty()) {
      jdbc.update(
          "INSERT INTO celebration_receipt (id, event_id, device_id, presented_at, played_at, skipped_at) VALUES (?,?,?,?,?,?)",
          Ulids.next(), eventId, principal.deviceBindingId(),
          Boolean.TRUE.equals(body.get("presented")) ? java.sql.Timestamp.from(clock.instant()) : null,
          Boolean.TRUE.equals(body.get("played")) ? java.sql.Timestamp.from(clock.instant()) : null,
          Boolean.TRUE.equals(body.get("skipped")) ? java.sql.Timestamp.from(clock.instant()) : null);
    }
    return Map.of("eventId", eventId, "saved", true);
  }

  private Map<String, Object> updatePb(String childId, Map<String, Object> type, String recordId, Integer value, Instant at, boolean celebrate) {
    if (!Boolean.TRUE.equals(type.get("pb_enabled")) || value == null) {
      return Map.of("pbOutcome", "not_applicable");
    }
    List<Map<String, Object>> pb = jdbc.queryForList(
        "SELECT * FROM personal_best WHERE child_id = ? AND activity_type_id = ?", childId, type.get("id"));
    Map<String, Object> result = new LinkedHashMap<>();
    if (pb.isEmpty()) {
      jdbc.update(
          "INSERT INTO personal_best (id, child_id, activity_type_id, best_value, unit, achieved_at, record_id) VALUES (?,?,?,?,?,?,?)",
          Ulids.next(), childId, type.get("id"), value, type.get("unit"), java.sql.Timestamp.from(at), recordId);
      result.put("pbOutcome", "baseline");
      result.put("personalBest", Map.of("bestValue", value, "unit", type.get("unit"), "achievedAt", Times.format(at), "recordId", recordId));
      return result;
    }
    int best = ((Number) pb.getFirst().get("best_value")).intValue();
    if (value > best) {
      String eventId = Ulids.next();
      jdbc.update(
          "INSERT INTO personal_best_event (id, child_id, record_id, previous_value, new_value, delta, achieved_at) VALUES (?,?,?,?,?,?,?)",
          eventId, childId, recordId, best, value, value - best, java.sql.Timestamp.from(at));
      jdbc.update(
          "UPDATE personal_best SET best_value=?, achieved_at=?, record_id=?, version=version+1, updated_at=now() WHERE id=?",
          value, java.sql.Timestamp.from(at), recordId, pb.getFirst().get("id"));
      jdbc.update("UPDATE activity_record SET is_breakthrough = true WHERE id = ?", recordId);
      result.put("pbOutcome", "breakthrough");
      result.put("breakthroughEvent", Map.of("id", eventId, "previousValue", best, "newValue", value, "delta", value - best));
      result.put("personalBest", Map.of("bestValue", value, "unit", type.get("unit"), "achievedAt", Times.format(at), "recordId", recordId));
      if (celebrate) {
        result.put("celebration", Map.of("eventId", eventId, "alsoCheckedIn", false));
      }
      return result;
    }
    result.put("pbOutcome", value == best ? "tied" : "normal");
    result.put("personalBest", Map.of(
        "bestValue", best,
        "unit", pb.getFirst().get("unit"),
        "achievedAt", Times.format(((java.sql.Timestamp) pb.getFirst().get("achieved_at")).toInstant()),
        "recordId", pb.getFirst().get("record_id")));
    return result;
  }

  private void recalcPb(String childId, Map<String, Object> type) {
    if (!Boolean.TRUE.equals(type.get("pb_enabled"))) {
      return;
    }
    jdbc.update("UPDATE personal_best_event SET valid = false WHERE record_id IN (SELECT id FROM activity_record WHERE child_id = ? AND activity_type_id = ?)",
        childId, type.get("id"));
    jdbc.update("DELETE FROM personal_best WHERE child_id = ? AND activity_type_id = ?", childId, type.get("id"));
    jdbc.update("UPDATE activity_record SET is_breakthrough = false WHERE child_id = ? AND activity_type_id = ?", childId, type.get("id"));
    List<Map<String, Object>> records = jdbc.queryForList(
        "SELECT * FROM activity_record WHERE child_id = ? AND activity_type_id = ? AND deleted_at IS NULL AND value IS NOT NULL ORDER BY completed_at, server_seq, id",
        childId, type.get("id"));
    Integer best = null;
    String bestId = null;
    Instant bestAt = null;
    for (Map<String, Object> rec : records) {
      int value = ((Number) rec.get("value")).intValue();
      Instant at = ((java.sql.Timestamp) rec.get("completed_at")).toInstant();
      if (best == null) {
        best = value;
        bestId = (String) rec.get("id");
        bestAt = at;
      } else if (value > best) {
        jdbc.update(
            "INSERT INTO personal_best_event (id, child_id, record_id, previous_value, new_value, delta, achieved_at, valid) VALUES (?,?,?,?,?,?,?, true)",
            Ulids.next(), childId, rec.get("id"), best, value, value - best, java.sql.Timestamp.from(at));
        jdbc.update("UPDATE activity_record SET is_breakthrough = true WHERE id = ?", rec.get("id"));
        best = value;
        bestId = (String) rec.get("id");
        bestAt = at;
      }
    }
    if (best != null) {
      jdbc.update(
          "INSERT INTO personal_best (id, child_id, activity_type_id, best_value, unit, achieved_at, record_id) VALUES (?,?,?,?,?,?,?)",
          Ulids.next(), childId, type.get("id"), best, type.get("unit"), java.sql.Timestamp.from(bestAt), bestId);
    }
  }

  private void validateValue(Map<String, Object> type, Integer value, String confirmToken, String childId) {
    String metric = (String) type.get("metric_type");
    if ("completion".equals(metric) || "learning".equals(metric)) {
      return;
    }
    if (value == null || value <= 0) {
      throw ApiException.validation("成绩必须是正整数", List.of());
    }
    Integer hard = type.get("hard_limit") == null ? null : ((Number) type.get("hard_limit")).intValue();
    if (hard != null && value > hard) {
      throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALUE_EXCEEDS_HARD_LIMIT", "这个数字超过了上限，请改一下");
    }
    Integer soft = type.get("soft_limit") == null ? null : ((Number) type.get("soft_limit")).intValue();
    boolean outlier = soft != null && value > soft;
    List<Map<String, Object>> pb = jdbc.queryForList(
        "SELECT best_value FROM personal_best WHERE child_id = ? AND activity_type_id = ?", childId, type.get("id"));
    Integer count = jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_record WHERE child_id = ? AND activity_type_id = ? AND deleted_at IS NULL",
        Integer.class, childId, type.get("id"));
    if (!pb.isEmpty() && count != null && count >= 3) {
      int best = ((Number) pb.getFirst().get("best_value")).intValue();
      if (value > best * 3) {
        outlier = true;
      }
    }
    if (outlier) {
      if (confirmToken != null && confirms.containsKey(confirmToken) && confirms.get(confirmToken).matches(childId, (String) type.get("id"), value)) {
        confirms.remove(confirmToken);
        return;
      }
      String token = UUID.randomUUID().toString();
      confirms.put(token, new Confirm(childId, (String) type.get("id"), value));
      throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "OUTLIER_CONFIRM_REQUIRED",
          "你刚才填的是 " + value + "，看看有没有多写一个 0？",
          Map.of("confirmToken", token, "value", value));
    }
  }

  private Map<String, Object> response(AuthPrincipal principal, String recordId, Map<String, Object> type, Map<String, Object> pb, LocalDate date) {
    Map<String, Object> rec = jdbc.queryForMap("SELECT * FROM activity_record WHERE id = ?", recordId);
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("record", Map.of(
        "id", rec.get("id"),
        "activityTypeId", rec.get("activity_type_id"),
        "value", rec.get("value") == null ? 0 : rec.get("value"),
        "unit", rec.get("unit") == null ? "" : rec.get("unit"),
        "completedAt", Times.format(((java.sql.Timestamp) rec.get("completed_at")).toInstant()),
        "businessDate", rec.get("business_date").toString(),
        "source", rec.get("source"),
        "isBreakthrough", rec.get("is_breakthrough"),
        "version", rec.get("version")
    ));
    if (pb.get("personalBest") != null) {
      data.put("personalBest", pb.get("personalBest"));
    }
    data.put("pbOutcome", pb.getOrDefault("pbOutcome", "normal"));
    if (pb.get("breakthroughEvent") != null) {
      data.put("breakthroughEvent", pb.get("breakthroughEvent"));
    }
    if (pb.get("celebration") != null) {
      data.put("celebration", pb.get("celebration"));
    }
    data.put("checkIn", checkInService.view(principal.childId(), date));
    data.put("affectedTasks", List.of());
    return data;
  }

  private Map<String, Object> currentPb(String childId, String typeId) {
    List<Map<String, Object>> pb = jdbc.queryForList("SELECT * FROM personal_best WHERE child_id = ? AND activity_type_id = ?", childId, typeId);
    if (pb.isEmpty()) {
      return Map.of("pbOutcome", "not_applicable");
    }
    return Map.of("pbOutcome", "normal", "personalBest", Map.of(
        "bestValue", pb.getFirst().get("best_value"),
        "unit", pb.getFirst().get("unit"),
        "recordId", pb.getFirst().get("record_id"),
        "achievedAt", Times.format(((java.sql.Timestamp) pb.getFirst().get("achieved_at")).toInstant())
    ));
  }

  private Map<String, Object> pbAfterPatch(String childId, Map<String, Object> type, Map<String, Object> rec) {
    Map<String, Object> current = currentPb(childId, (String) type.get("id"));
    if (!Boolean.TRUE.equals(type.get("pb_enabled")) || Boolean.TRUE.equals(rec.get("time_unconfirmed"))) {
      return current;
    }
    if (!Boolean.TRUE.equals(rec.get("is_breakthrough"))) {
      return current;
    }
    List<Map<String, Object>> events = jdbc.queryForList(
        "SELECT * FROM personal_best_event WHERE record_id = ? AND valid = true ORDER BY created_at DESC LIMIT 1",
        rec.get("id"));
    if (events.isEmpty()) {
      return current;
    }
    Map<String, Object> event = events.getFirst();
    Map<String, Object> result = new LinkedHashMap<>(current);
    result.put("pbOutcome", "breakthrough");
    result.put("breakthroughEvent", Map.of(
        "id", event.get("id"),
        "previousValue", ((Number) event.get("previous_value")).intValue(),
        "newValue", ((Number) event.get("new_value")).intValue(),
        "delta", ((Number) event.get("delta")).intValue()));
    return result;
  }

  private String resolveSource(String childId, String typeId, LocalDate date, String planItemId) {
    if (planItemId != null) {
      return "plan";
    }
    Integer n = jdbc.queryForObject(
        "SELECT COUNT(*) FROM weekly_plan_item WHERE child_id = ? AND activity_type_id = ? AND business_date = ? AND status <> 'removed'",
        Integer.class, childId, typeId, java.sql.Date.valueOf(date));
    return n != null && n > 0 ? "plan" : "extra";
  }

  private Map<String, Object> type(String familyId, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM activity_type WHERE id = ? AND family_id = ?", id, familyId);
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    return rows.getFirst();
  }

  private Map<String, Object> record(String childId, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM activity_record WHERE id = ? AND child_id = ? AND deleted_at IS NULL", id, childId);
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    return rows.getFirst();
  }

  private Map<String, Object> recordView(java.sql.ResultSet rs) throws java.sql.SQLException {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", rs.getString("id"));
    m.put("activityTypeId", rs.getString("activity_type_id"));
    m.put("name", rs.getString("name"));
    m.put("iconKey", rs.getString("icon_key"));
    m.put("value", rs.getObject("value"));
    String unit = rs.getString("unit");
    m.put("unit", unit == null ? rs.getString("type_unit") : unit);
    m.put("completedAt", Times.format(rs.getTimestamp("completed_at").toInstant()));
    m.put("businessDate", rs.getDate("business_date").toString());
    m.put("isBreakthrough", rs.getBoolean("is_breakthrough"));
    m.put("version", rs.getInt("version"));
    m.put("source", rs.getString("source"));
    m.put("planItemId", rs.getString("plan_item_id"));
    m.put("metricType", rs.getString("metric_type"));
    return m;
  }

  private String normalizeInstant(String raw) {
    if (raw.endsWith("Z") || raw.contains("+") || raw.lastIndexOf('-') > 10) {
      return raw;
    }
    return raw + "+08:00";
  }

  private TimeAnomaly detectAnomaly(Instant clientCompletedAt, LocalDate serverBusinessDate) {
    Instant serverNow = clock.instant();
    if (clientCompletedAt.isAfter(serverNow.plus(10, java.time.temporal.ChronoUnit.MINUTES))) {
      return new TimeAnomaly("CLOCK_FUTURE", serverBusinessDate);
    }
    Instant tooOldBefore = Times.startOfDay(serverBusinessDate.minusDays(7));
    if (clientCompletedAt.isBefore(tooOldBefore)) {
      return new TimeAnomaly("CLOCK_TOO_OLD", serverBusinessDate);
    }
    LocalDate clientDate = clientCompletedAt.atZone(Times.SHANGHAI).toLocalDate();
    long skewMinutes = Math.abs(java.time.Duration.between(clientCompletedAt, serverNow).toMinutes());
    if (!clientDate.equals(serverBusinessDate) && skewMinutes > 15) {
      return new TimeAnomaly("CROSS_DAY_SKEW", serverBusinessDate);
    }
    return null;
  }

  private String issueTimeToken(String childId, String typeId, Integer value, Instant clientCompletedAt, TimeAnomaly anomaly) {
    String token = UUID.randomUUID().toString();
    requiresNew.executeWithoutResult(status -> jdbc.update(
        """
        INSERT INTO time_anomaly_token (token, child_id, activity_type_id, value, client_completed_at, suggested_business_date, reason, expires_at)
        VALUES (?,?,?,?,?,?,?,?)
        """,
        token, childId, typeId, value, java.sql.Timestamp.from(clientCompletedAt),
        java.sql.Date.valueOf(anomaly.suggestedBusinessDate), anomaly.reason,
        java.sql.Timestamp.from(clock.instant().plus(15, java.time.temporal.ChronoUnit.MINUTES))));
    return token;
  }

  private boolean consumeTimeToken(String token, String childId, String typeId, Integer value) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM time_anomaly_token WHERE token = ? AND consumed_at IS NULL AND expires_at > ?",
        token, java.sql.Timestamp.from(clock.instant()));
    if (rows.isEmpty()) {
      return false;
    }
    Map<String, Object> row = rows.getFirst();
    Integer storedValue = row.get("value") == null ? null : ((Number) row.get("value")).intValue();
    boolean valueMatch = (storedValue == null && value == null) || (storedValue != null && storedValue.equals(value));
    if (!childId.equals(row.get("child_id")) || !typeId.equals(row.get("activity_type_id")) || !valueMatch) {
      return false;
    }
    jdbc.update("UPDATE time_anomaly_token SET consumed_at = ? WHERE token = ?",
        java.sql.Timestamp.from(clock.instant()), token);
    return true;
  }

  private record Confirm(String childId, String typeId, int value) {
    boolean matches(String c, String t, int v) {
      return childId.equals(c) && typeId.equals(t) && value == v;
    }
  }

  private record TimeAnomaly(String reason, LocalDate suggestedBusinessDate) {}
}
