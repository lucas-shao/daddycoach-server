package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import me.daddycoach.activity.ActivityService;
import me.daddycoach.checkin.CheckInService;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Ulids;
import me.daddycoach.security.AuthPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(QueryCountTestConfig.class)
class CheckInAndPersonalBestPerfIntegrationTest {
  private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired CheckInService checkInService;
  @Autowired ActivityService activityService;

  @BeforeEach
  void reset() {
    IntegrationTestCleanup.reset(jdbc);
  }

  @AfterEach
  void cleanupDevices() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
    QueryCountingDataSource.disable();
  }

  @Test
  void dayDetailIncludesHomeReasonsAndActivityRecordFields() throws Exception {
    Device device = bindDirect();
    LocalDate today = LocalDate.now(SHANGHAI);
    String pianoId = typeId("piano");
    String ropeId = typeId("rope");
    String pianoItem = insertPlanDay(today, pianoId, 0);
    insertPlanItem(today, ropeId, 1);
    String recordId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source, plan_item_id)
        VALUES (?,?,?,?, now(), 25, '分钟', 'plan', ?)
        """,
        recordId, childId(), pianoId, java.sql.Date.valueOf(today), pianoItem);
    String extraId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source)
        VALUES (?,?,?,?, now(), 80, '个', 'extra')
        """,
        extraId, childId(), typeId("dance"), java.sql.Date.valueOf(today));
    jdbc.update("UPDATE activity_record SET unit = '分钟' WHERE id = ?", extraId);
    mvc.perform(post("/api/v1/incomplete-reasons")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"businessDate\":\"" + today + "\",\"targetType\":\"all_remaining\",\"reasonTag\":\"tired\"}"))
        .andExpect(status().isOk());

    JsonNode home = read(mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andReturn()).path("data");
    JsonNode day = read(mvc.perform(get("/api/v1/check-ins/" + today).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.incompleteReasons").isArray())
        .andReturn()).path("data");
    JsonNode records = read(mvc.perform(get("/api/v1/activity-records")
            .param("from", today.toString())
            .param("to", today.toString())
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andReturn()).path("data").path("items");

    assertEquals(home.path("incompleteReasons"), day.path("incompleteReasons"));
    assertEquals(1, day.path("incompleteReasons").size());
    JsonNode reason = day.path("incompleteReasons").get(0);
    assertTrue(reason.path("id").isTextual());
    assertTrue(reason.path("targetItemIds").isArray());
    assertEquals("active", reason.path("status").asText());
    assertTrue(reason.path("version").isNumber());
    assertTrue(reason.path("contentDeleted").isBoolean());
    assertTrue(reason.path("hasVoice").isBoolean());
    assertEquals("tired", reason.path("reasonTag").asText());

    JsonNode pianoActivity = findById(day.path("activities"), recordId);
    JsonNode extraActivity = findById(day.path("activities"), extraId);
    JsonNode pianoRecord = findById(records, recordId);
    JsonNode extraRecord = findById(records, extraId);
    assertActivityAligned(pianoActivity, pianoRecord, "plan", pianoItem, today.toString(), "minutes");
    assertActivityAligned(extraActivity, extraRecord, "extra", null, today.toString(), "minutes");
    assertTrue(day.path("activities").get(0).path("id").isTextual());
    assertTrue(day.path("checkIn").path("status").isTextual());
    assertTrue(day.path("items").isArray());
  }

  @Test
  void monthDayDetailAndStreakStayConsistentAcrossBoundaries() throws Exception {
    Device device = bindDirect();
    LocalDate today = LocalDate.now(SHANGHAI);
    String pianoId = typeId("piano");
    LocalDate completedYesterday = today.minusDays(1);
    LocalDate restDay = today.minusDays(2);
    LocalDate explainedDay = today.minusDays(3);
    LocalDate brokenDay = today.minusDays(4);
    LocalDate previousMonthCompleted = today.withDayOfMonth(1).minusDays(1);

    insertCompletedDay(previousMonthCompleted, pianoId);
    insertCompletedDay(brokenDay.minusDays(1), pianoId);
    insertPendingDay(brokenDay, pianoId);
    String explainedItem = insertPendingDay(explainedDay, pianoId);
    insertReason(explainedDay, explainedItem);
    insertRestDay(restDay);
    insertCompletedDay(completedYesterday, pianoId);
    insertPendingDay(today, pianoId);

    JsonNode month = read(mvc.perform(get("/api/v1/check-ins").param("month", YearMonth.from(today).toString())
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andReturn()).path("data");

    assertEquals(1, month.path("streakDays").asInt());
    assertDayStatus(device, today, today, "pending", 1, 0);
    assertDayStatus(device, today, completedYesterday, "completed", 1, 1);
    assertDayStatus(device, today, restDay, "rest", 0, 0);
    assertDayStatus(device, today, explainedDay, "explained", 1, 0);
    assertDayStatus(device, today, brokenDay, "pending", 1, 0);
    assertDayStatus(device, today, previousMonthCompleted, "completed", 1, 1);

    JsonNode todayDetail = read(mvc.perform(get("/api/v1/check-ins/" + today)
            .header("Authorization", "Bearer " + device.token))
        .andReturn()).path("data");
    assertEquals(1, todayDetail.path("checkIn").path("streakDays").asInt());
    JsonNode yesterdayDetail = read(mvc.perform(get("/api/v1/check-ins/" + completedYesterday)
            .header("Authorization", "Bearer " + device.token))
        .andReturn()).path("data");
    assertEquals(1, yesterdayDetail.path("checkIn").path("streakDays").asInt());
  }

  @Test
  void checkInReadsUseBoundedBatchQueries() {
    LocalDate today = LocalDate.now(SHANGHAI);
    String pianoId = typeId("piano");
    String ropeId = typeId("rope");
    seedCompletedMonth(today, pianoId, ropeId);
    AuthPrincipal principal = devicePrincipal();

    QueryCountingDataSource.enable();
    checkInService.month(principal, YearMonth.from(today).toString());
    int monthQueries = QueryCountingDataSource.count();
    QueryCountingDataSource.reset();
    checkInService.dayDetail(principal, today);
    int dayQueries = QueryCountingDataSource.count();
    QueryCountingDataSource.reset();
    checkInService.view(childId(), today);
    int viewQueries = QueryCountingDataSource.count();
    QueryCountingDataSource.disable();

    System.out.println("OPTIMIZED_QUERIES month=" + monthQueries + " dayDetail=" + dayQueries + " view=" + viewQueries);
    assertTrue(monthQueries <= 12, "month queries=" + monthQueries);
    assertTrue(dayQueries <= 20, "dayDetail queries=" + dayQueries);
    assertTrue(viewQueries <= 12, "view queries=" + viewQueries);
    assertTrue(monthQueries < 100, "month still looks like per-day SQL amplification");
  }

  @Test
  void personalBestsFilterEventsByTypeWithoutRepeatedQueries() throws Exception {
    Device device = bindDirect();
    LocalDate today = LocalDate.now(SHANGHAI);
    String pianoId = typeId("piano");
    String ropeId = typeId("rope");
    String pianoRecord = insertRecord(pianoId, today, 25, "分钟");
    String ropeRecord = insertRecord(ropeId, today, 90, "个");
    insertPb(pianoId, pianoRecord, 25, "分钟");
    insertPb(ropeId, ropeRecord, 90, "个");
    insertEvent(pianoRecord, 20, 25, 5, "2026-12-27 10:00:00+08");
    insertEvent(ropeRecord, 70, 80, 10, "2026-12-26 10:00:00+08");
    insertEvent(ropeRecord, 80, 90, 10, "2026-12-27 11:00:00+08");

    JsonNode items = read(mvc.perform(get("/api/v1/personal-bests")
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items").isArray())
        .andReturn()).path("data").path("items");

    JsonNode piano = findByType(items, pianoId);
    JsonNode rope = findByType(items, ropeId);
    JsonNode juggling = findByType(items, typeId("juggling"));
    assertEquals(25, piano.path("bestValue").asInt());
    assertEquals(pianoRecord, piano.path("recordId").asText());
    assertTrue(piano.path("achievedAt").asText().contains("+08:00"));
    assertEquals(1, piano.path("recentEvents").size());
    assertEquals(25, piano.path("recentEvents").get(0).path("newValue").asInt());
    assertEquals(20, piano.path("recentEvents").get(0).path("previousValue").asInt());
    assertEquals(5, piano.path("recentEvents").get(0).path("delta").asInt());
    assertTrue(piano.path("recentEvents").get(0).path("achievedAt").asText().contains("+08:00"));
    assertEquals(2, rope.path("recentEvents").size());
    assertEquals(90, rope.path("recentEvents").get(0).path("newValue").asInt());
    assertEquals(80, rope.path("recentEvents").get(1).path("newValue").asInt());
    assertTrue(juggling.path("bestValue").isNull() || juggling.path("bestValue").isMissingNode());
    assertTrue(juggling.path("recentEvents").isMissingNode());
    Set<Integer> pianoValues = new HashSet<>();
    piano.path("recentEvents").forEach(event -> pianoValues.add(event.path("newValue").asInt()));
    assertFalse(pianoValues.contains(90));
    assertFalse(pianoValues.contains(80));

    QueryCountingDataSource.enable();
    activityService.personalBests(devicePrincipal());
    int queries = QueryCountingDataSource.count();
    QueryCountingDataSource.disable();
    System.out.println("OPTIMIZED_QUERIES personalBests=" + queries);
    assertTrue(queries <= 6, "personalBests queries=" + queries);
  }

  private void assertActivityAligned(
      JsonNode activity, JsonNode record, String source, String planItemId, String businessDate, String metricType) {
    assertEquals(source, activity.path("source").asText());
    assertEquals(source, record.path("source").asText());
    assertEquals(businessDate, activity.path("businessDate").asText());
    assertEquals(businessDate, record.path("businessDate").asText());
    assertEquals(metricType, activity.path("metricType").asText());
    assertEquals(metricType, record.path("metricType").asText());
    if (planItemId == null) {
      assertTrue(activity.path("planItemId").isMissingNode() || activity.path("planItemId").isNull());
      assertTrue(record.path("planItemId").isMissingNode() || record.path("planItemId").isNull());
    } else {
      assertEquals(planItemId, activity.path("planItemId").asText());
      assertEquals(planItemId, record.path("planItemId").asText());
    }
    assertTrue(activity.path("source").isTextual());
    assertTrue(activity.path("businessDate").isTextual());
    assertTrue(activity.path("metricType").isTextual());
  }

  private void assertDayStatus(
      Device device, LocalDate today, LocalDate date, String status, int planned, int completed) throws Exception {
    JsonNode month = read(mvc.perform(get("/api/v1/check-ins").param("month", YearMonth.from(date).toString())
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andReturn()).path("data");
    JsonNode day = findDay(month, date);
    assertEquals(status, day.path("status").asText(), date.toString());
    assertEquals(planned, day.path("plannedCount").asInt(), date.toString());
    assertEquals(completed, day.path("completedCount").asInt(), date.toString());
    JsonNode detail = read(mvc.perform(get("/api/v1/check-ins/" + date)
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andReturn()).path("data");
    assertEquals(status, detail.path("checkIn").path("status").asText(), date.toString());
    assertEquals(planned, detail.path("checkIn").path("plannedCount").asInt(), date.toString());
    assertEquals(completed, detail.path("checkIn").path("completedCount").asInt(), date.toString());
    if (YearMonth.from(date).equals(YearMonth.from(today))) {
      assertEquals(1, month.path("streakDays").asInt());
    }
  }

  private JsonNode findDay(JsonNode month, LocalDate date) {
    for (JsonNode day : month.path("days")) {
      if (date.toString().equals(day.path("businessDate").asText())) {
        return day;
      }
    }
    throw new AssertionError("missing day " + date);
  }

  private JsonNode findById(JsonNode items, String id) {
    for (JsonNode item : items) {
      if (id.equals(item.path("id").asText())) {
        return item;
      }
    }
    throw new AssertionError("missing id " + id);
  }

  private JsonNode findByType(JsonNode items, String typeId) {
    for (JsonNode item : items) {
      if (typeId.equals(item.path("activityTypeId").asText())) {
        return item;
      }
    }
    throw new AssertionError("missing type " + typeId);
  }

  private JsonNode read(MvcResult result) throws Exception {
    return mapper.readTree(result.getResponse().getContentAsString());
  }

  private void seedCompletedMonth(LocalDate today, String pianoId, String ropeId) {
    YearMonth month = YearMonth.from(today);
    LocalDate cursor = month.atDay(1);
    while (!cursor.isAfter(today)) {
      String pianoItem = insertPlanDay(cursor, pianoId, 0);
      String ropeItem = insertPlanItem(cursor, ropeId, 1);
      jdbc.update(
          "INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source, plan_item_id) VALUES (?,?,?,?, now(), 20, '分钟', 'plan', ?)",
          Ulids.next(), childId(), pianoId, java.sql.Date.valueOf(cursor), pianoItem);
      jdbc.update(
          "INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source, plan_item_id) VALUES (?,?,?,?, now(), 80, '个', 'plan', ?)",
          Ulids.next(), childId(), ropeId, java.sql.Date.valueOf(cursor), ropeItem);
      cursor = cursor.plusDays(1);
    }
  }

  private void insertCompletedDay(LocalDate date, String pianoId) {
    String itemId = insertPlanDay(date, pianoId, 0);
    jdbc.update(
        "INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source, plan_item_id) VALUES (?,?,?,?, now(), 20, '分钟', 'plan', ?)",
        Ulids.next(), childId(), pianoId, java.sql.Date.valueOf(date), itemId);
  }

  private String insertPendingDay(LocalDate date, String pianoId) {
    return insertPlanDay(date, pianoId, 0);
  }

  private void insertRestDay(LocalDate date) {
    ensurePlan(date);
  }

  private String insertPlanDay(LocalDate date, String typeId, int order) {
    String planId = ensurePlan(date);
    String itemId = Ulids.next();
    jdbc.update(
        "INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, display_order, status) VALUES (?,?,?,?,?,'MANDATORY',?,'pending')",
        itemId, planId, childId(), java.sql.Date.valueOf(date), typeId, order);
    return itemId;
  }

  private String insertPlanItem(LocalDate date, String typeId, int order) {
    return insertPlanDay(date, typeId, order);
  }

  private String ensurePlan(LocalDate date) {
    LocalDate weekStart = date.with(java.time.DayOfWeek.MONDAY);
    String existing = jdbc.query(
        "SELECT id FROM weekly_plan WHERE child_id = ? AND week_start = ?",
        rs -> rs.next() ? rs.getString(1) : null, childId(), java.sql.Date.valueOf(weekStart));
    if (existing != null) {
      return existing;
    }
    String planId = Ulids.next();
    jdbc.update(
        "INSERT INTO weekly_plan (id, family_id, child_id, week_start, week_end, status) VALUES (?,?,?,?,?,'saved')",
        planId, familyId(), childId(), java.sql.Date.valueOf(weekStart), java.sql.Date.valueOf(weekStart.plusDays(6)));
    return planId;
  }

  private void insertReason(LocalDate date, String itemId) {
    String reasonId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO incomplete_reason (id, child_id, business_date, target_type, target_item_ids, reason_tag, status, expires_at)
        VALUES (?,?,?,'single',?::jsonb,'tired','active', now() + interval '2 days')
        """,
        reasonId, childId(), java.sql.Date.valueOf(date), "[\"" + itemId + "\"]");
    jdbc.update(
        "INSERT INTO incomplete_reason_item (reason_id, plan_item_id, active) VALUES (?,?, true)",
        reasonId, itemId);
  }

  private String insertRecord(String typeId, LocalDate date, int value, String unit) {
    String id = Ulids.next();
    jdbc.update(
        "INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source) VALUES (?,?,?,?, now(), ?, ?, 'extra')",
        id, childId(), typeId, java.sql.Date.valueOf(date), value, unit);
    return id;
  }

  private void insertPb(String typeId, String recordId, int value, String unit) {
    jdbc.update(
        "INSERT INTO personal_best (id, child_id, activity_type_id, best_value, unit, achieved_at, record_id) VALUES (?,?,?,?,?, now(), ?)",
        Ulids.next(), childId(), typeId, value, unit, recordId);
  }

  private void insertEvent(String recordId, int previous, int next, int delta, String achievedAt) {
    jdbc.update(
        "INSERT INTO personal_best_event (id, child_id, record_id, previous_value, new_value, delta, achieved_at) VALUES (?,?,?,?,?,?, ?::timestamptz)",
        Ulids.next(), childId(), recordId, previous, next, delta, achievedAt);
  }

  private AuthPrincipal devicePrincipal() {
    return new AuthPrincipal(AuthPrincipal.Kind.DEVICE, familyId(), childId(), "perf", "perf", null);
  }

  private Device bindDirect() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
    String token = "perf-device-" + UUID.randomUUID();
    String bindingId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO device_binding (id, family_id, device_id, token_digest, device_name, bound_at, last_seen_at)
        VALUES (?,?,?,?,?, now(), now())
        """,
        bindingId, familyId(), "perf-" + UUID.randomUUID(), Hashes.sha256Hex(token), "iPad");
    return new Device(token);
  }

  private String typeId(String code) {
    return jdbc.queryForObject("SELECT id FROM activity_type WHERE code = ?", String.class, code);
  }

  private String childId() {
    return jdbc.queryForObject("SELECT id FROM child_profile", String.class);
  }

  private String familyId() {
    return jdbc.queryForObject("SELECT id FROM family", String.class);
  }

  private record Device(String token) {}
}
