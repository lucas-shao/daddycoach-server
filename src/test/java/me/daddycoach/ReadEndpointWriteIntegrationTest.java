package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Ulids;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReadEndpointWriteIntegrationTest {
  private static final String ORIGIN = "http://localhost";
  private static final String PASSPHRASE = "test-family-passphrase";
  private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;

  @BeforeEach
  void reset() {
    IntegrationTestCleanup.reset(jdbc);
  }

  @AfterEach
  void cleanupDevices() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
  }

  @Test
  void calendarHomeAndReportReadsDoNotWriteBusinessRows() throws Exception {
    Session dad = login();
    Device device = seedDevice();
    LocalDate today = LocalDate.now(SHANGHAI);
    LocalDate tomorrow = today.plusDays(1);
    savePlanCovering(device, today, tomorrow);

    Integer versionBefore = jdbc.queryForObject(
        "SELECT version FROM daily_check_in WHERE business_date = ?", Integer.class, java.sql.Date.valueOf(today));
    assertNotNull(versionBefore);
    int checkInsBefore = count("daily_check_in");
    int assignmentsBefore = count("daily_optional_assignment");
    int reportsBefore = count("daily_report");
    int greetingsBefore = count("daily_greeting");
    Timestamp deviceSeenBefore = jdbc.queryForObject(
        "SELECT last_seen_at FROM device_binding WHERE id = ?", Timestamp.class, device.bindingId);
    List<Map<String, Object>> planItemsBefore = jdbc.queryForList(
        "SELECT id, status, updated_at FROM weekly_plan_item ORDER BY id");

    YearMonth current = YearMonth.from(today);
    YearMonth previous = current.minusMonths(1);
    mvc.perform(get("/api/v1/check-ins").param("month", previous.toString())
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days.length()").value(previous.lengthOfMonth()));
    mvc.perform(get("/api/v1/check-ins").param("month", current.toString())
            .cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days.length()").value(current.lengthOfMonth()));
    mvc.perform(get("/api/v1/check-ins/" + today).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.checkIn.status").isNotEmpty());
    mvc.perform(get("/api/v1/reports/" + today).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.checkInSummary.status").isNotEmpty());
    mvc.perform(get("/api/v1/daily-optional-assignments").param("date", tomorrow.toString())
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk());

    assertEquals(checkInsBefore, count("daily_check_in"));
    assertEquals(assignmentsBefore, count("daily_optional_assignment"));
    assertEquals(reportsBefore, count("daily_report"));
    assertEquals(greetingsBefore, count("daily_greeting"));
    assertEquals(versionBefore, jdbc.queryForObject(
        "SELECT version FROM daily_check_in WHERE business_date = ?", Integer.class, java.sql.Date.valueOf(today)));
    assertEquals(0, jdbc.queryForObject(
        "SELECT COUNT(*) FROM daily_check_in WHERE business_date > ?",
        Integer.class, java.sql.Date.valueOf(today)));
    assertEquals(0, jdbc.queryForObject(
        "SELECT COUNT(*) FROM daily_optional_assignment WHERE business_date > ?",
        Integer.class, java.sql.Date.valueOf(today)));
    assertEquals(deviceSeenBefore, jdbc.queryForObject(
        "SELECT last_seen_at FROM device_binding WHERE id = ?", Timestamp.class, device.bindingId));
    List<Map<String, Object>> planItemsAfter = jdbc.queryForList(
        "SELECT id, status, updated_at FROM weekly_plan_item ORDER BY id");
    assertEquals(planItemsBefore, planItemsAfter);
  }

  @Test
  void calendarReadsDoNotInsertUnplannedPlaceholdersForPastOrFutureDays() throws Exception {
    Session dad = login();
    Device device = seedDevice();
    LocalDate today = LocalDate.now(SHANGHAI);

    mvc.perform(get("/api/v1/check-ins").param("month", "2026-11").cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[0].status").value("unplanned"));
    mvc.perform(get("/api/v1/check-ins").param("month", "2026-12")
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[30].businessDate").value("2026-12-31"));
    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.checkIn.status").value("unplanned"));
    mvc.perform(get("/api/v1/reports/" + today).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.checkInSummary.status").value("unplanned"));

    assertEquals(0, count("daily_check_in"));
    assertEquals(0, count("daily_optional_assignment"));
    assertEquals(0, jdbc.queryForObject(
        "SELECT COUNT(*) FROM daily_check_in WHERE business_date >= DATE '2026-11-01' AND business_date <= DATE '2026-12-31'",
        Integer.class));
  }

  @Test
  void writeApiStillMaterializesTodayCheckIn() throws Exception {
    Session dad = login();
    Device device = seedDevice();
    LocalDate today = LocalDate.now(SHANGHAI);
    savePlanCovering(device, today, today.plusDays(1));
    String pianoId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'piano'", String.class);

    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk());
    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + pianoId + "\",\"value\":25}"))
        .andExpect(status().isOk());

    Integer rows = jdbc.queryForObject(
        "SELECT COUNT(*) FROM daily_check_in WHERE business_date = ?",
        Integer.class, java.sql.Date.valueOf(today));
    assertEquals(1, rows);
  }

  @Test
  void computedOptionalAssignmentExposesStableIdWithoutPersisting() throws Exception {
    Session dad = login();
    Device device = seedDevice();
    LocalDate today = LocalDate.now(SHANGHAI);
    insertPlanWithoutAssignment(today, true);

    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.optionalAssignment").value((Object) null))
        .andExpect(jsonPath("$.data.plan.items.length()").value(3))
        .andExpect(jsonPath("$.data.plan.mandatory.length()").value(3))
        .andExpect(jsonPath("$.data.plan.optional.length()").value(0));

    MvcResult assignment = mvc.perform(get("/api/v1/daily-optional-assignments")
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.id").isString())
        .andExpect(jsonPath("$.data.version").value(1))
        .andExpect(jsonPath("$.data.assignedItemIds.length()").value(0))
        .andExpect(jsonPath("$.data.assignedItems.length()").value(0))
        .andExpect(jsonPath("$.data.startedItemIds.length()").value(0))
        .andExpect(jsonPath("$.data.replacementHistory.length()").value(0))
        .andExpect(jsonPath("$.data.swapRemaining").value(0))
        .andExpect(jsonPath("$.data.swapUsed").value(false))
        .andExpect(jsonPath("$.data.canSwap").value(false))
        .andExpect(jsonPath("$.data.locked").value(true))
        .andReturn();
    String computedId = mapper.readTree(assignment.getResponse().getContentAsString()).path("data").path("id").asText();
    assertFalse(computedId.isBlank());
    assertTrue(computedId.length() <= 26);
    mvc.perform(get("/api/v1/daily-optional-assignments")
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.id").value(computedId));
    assertEquals(0, count("daily_optional_assignment"));
    assertEquals(0, count("daily_check_in"));
  }

  @Test
  void swapWithComputedAssignmentIdMaterializesOnWrite() throws Exception {
    Session dad = login();
    Device device = seedDevice();
    LocalDate today = LocalDate.now(SHANGHAI);
    insertPlanWithoutAssignment(today, true);

    MvcResult before = mvc.perform(get("/api/v1/daily-optional-assignments")
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.id").isString())
        .andExpect(jsonPath("$.data.version").value(1))
        .andReturn();
    JsonNode beforeData = mapper.readTree(before.getResponse().getContentAsString()).path("data");
    String computedId = beforeData.path("id").asText();
    assertEquals(0, count("daily_optional_assignment"));
    List<Map<String, Object>> itemsBefore = jdbc.queryForList(
        "SELECT id, status, requirement_type, updated_at FROM weekly_plan_item ORDER BY id");

    mvc.perform(post("/api/v1/daily-optional-assignments/" + computedId + "/swap")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":1,\"planItemId\":\"unused\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("STATE_CONFLICT"))
        .andExpect(jsonPath("$.message").value("计划已更新，请刷新今日计划"));
    mvc.perform(post("/api/v1/daily-optional-assignments/" + computedId + "/start")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":1,\"planItemId\":\"unused\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("STATE_CONFLICT"))
        .andExpect(jsonPath("$.message").value("计划已更新，请刷新今日计划"));

    assertEquals(0, count("daily_optional_assignment"));
    assertEquals(0, count("daily_check_in"));
    assertEquals(itemsBefore, jdbc.queryForList(
        "SELECT id, status, requirement_type, updated_at FROM weekly_plan_item ORDER BY id"));
    mvc.perform(get("/api/v1/daily-optional-assignments").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.id").value(computedId))
        .andExpect(jsonPath("$.data.assignedItemIds.length()").value(0));
    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.optionalAssignment").value((Object) null));
  }

  @Test
  void homePlanStatusFollowsCurrentCompletionWithoutWriting() throws Exception {
    Session dad = login();
    Device device = seedDevice();
    LocalDate today = LocalDate.now(SHANGHAI);
    String pianoItemId = insertPlanWithoutAssignment(today, false);
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    String pianoId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'piano'", String.class);
    String recordId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source)
        VALUES (?,?,?,?, now(), 25, '分钟', 'plan')
        """,
        recordId, childId, pianoId, java.sql.Date.valueOf(today));
    jdbc.update("UPDATE weekly_plan_item SET status = 'completed', completed_at = now() WHERE id = ?", pianoItemId);

    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.plan.mandatory[0].status").value("completed"));

    jdbc.update("UPDATE activity_record SET deleted_at = now() WHERE id = ?", recordId);
    Timestamp itemUpdated = jdbc.queryForObject(
        "SELECT updated_at FROM weekly_plan_item WHERE id = ?", Timestamp.class, pianoItemId);

    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.plan.mandatory[0].status").value("pending"))
        .andExpect(jsonPath("$.data.checkIn.status").value("pending"));
    mvc.perform(get("/api/v1/check-ins/" + today).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mandatory[0].status").value("pending"));

    assertEquals("completed", jdbc.queryForObject(
        "SELECT status FROM weekly_plan_item WHERE id = ?", String.class, pianoItemId));
    assertEquals(itemUpdated, jdbc.queryForObject(
        "SELECT updated_at FROM weekly_plan_item WHERE id = ?", Timestamp.class, pianoItemId));
    assertEquals(0, count("daily_check_in"));
  }

  private void savePlanCovering(Device device, LocalDate today, LocalDate extraDay) throws Exception {
    String pianoId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'piano'", String.class);
    String ropeId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'rope'", String.class);
    LocalDate todayWeek = today.with(java.time.DayOfWeek.MONDAY);
    LocalDate extraWeek = extraDay.with(java.time.DayOfWeek.MONDAY);
    if (todayWeek.equals(extraWeek)) {
      saveWeek(device, todayWeek, List.of(today, extraDay), pianoId, ropeId);
    } else {
      saveWeek(device, todayWeek, List.of(today), pianoId, ropeId);
      saveWeek(device, extraWeek, List.of(extraDay), pianoId, ropeId);
    }
  }

  private void saveWeek(Device device, LocalDate weekStart, List<LocalDate> days, String pianoId, String ropeId)
      throws Exception {
    int weekVersion = mapper.readTree(mvc.perform(get("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token))
        .andReturn().getResponse().getContentAsString()).path("data").path("version").asInt();
    StringBuilder dayJson = new StringBuilder();
    for (int i = 0; i < days.size(); i++) {
      if (i > 0) {
        dayJson.append(',');
      }
      dayJson.append("""
          {"businessDate":"%s","items":[
            {"activityTypeId":"%s","requirementType":"MANDATORY"},
            {"activityTypeId":"%s","requirementType":"OPTIONAL_POOL"}
          ]}
          """.formatted(days.get(i), pianoId, ropeId));
    }
    String body = "{\"version\":" + weekVersion + ",\"days\":[" + dayJson + "]}";
    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(body))
        .andExpect(status().isOk());
  }

  private String insertPlanWithoutAssignment(LocalDate today, boolean withOptionalPool) {
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    String familyId = jdbc.queryForObject("SELECT family_id FROM child_profile", String.class);
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    String planId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO weekly_plan (id, family_id, child_id, week_start, week_end, status)
        VALUES (?,?,?,?,?,'saved')
        """,
        planId, familyId, childId, java.sql.Date.valueOf(weekStart), java.sql.Date.valueOf(weekStart.plusDays(6)));
    String pianoId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'piano'", String.class);
    String pianoItemId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, status)
        VALUES (?,?,?,?,?,'MANDATORY','pending')
        """,
        pianoItemId, planId, childId, java.sql.Date.valueOf(today), pianoId);
    if (withOptionalPool) {
      String ropeId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'rope'", String.class);
      String danceId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'dance'", String.class);
      jdbc.update(
          """
          INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, status)
          VALUES (?,?,?,?,?,'OPTIONAL_POOL','candidate')
          """,
          Ulids.next(), planId, childId, java.sql.Date.valueOf(today), ropeId);
      jdbc.update(
          """
          INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, status)
          VALUES (?,?,?,?,?,'OPTIONAL_POOL','candidate')
          """,
          Ulids.next(), planId, childId, java.sql.Date.valueOf(today), danceId);
    }
    return pianoItemId;
  }

  private int count(String table) {
    Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    return n == null ? 0 : n;
  }

  private Session login() throws Exception {
    MvcResult csrfRes = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn();
    String csrf = mapper.readTree(csrfRes.getResponse().getContentAsString()).path("data").path("csrfToken").asText();
    Cookie csrfCookie = csrfRes.getResponse().getCookie("DC_CSRF");
    MvcResult login = mvc.perform(post("/api/v1/auth/login")
            .cookie(csrfCookie)
            .header("X-CSRF-Token", csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"passphrase\":\"" + PASSPHRASE + "\"}"))
        .andExpect(status().isOk())
        .andReturn();
    Cookie session = login.getResponse().getCookie("DC_SESSION");
    MvcResult sess = mvc.perform(get("/api/v1/auth/session").cookie(session)).andExpect(status().isOk()).andReturn();
    String latest = mapper.readTree(sess.getResponse().getContentAsString()).path("data").path("csrfToken").asText();
    return new Session(session, latest);
  }

  private Device seedDevice() {
    String familyId = jdbc.queryForObject("SELECT id FROM family ORDER BY created_at LIMIT 1", String.class);
    String bindingId = Ulids.next();
    String token = "read-writes-" + bindingId;
    jdbc.update(
        """
        INSERT INTO device_binding (id, family_id, device_id, token_digest, device_name, bound_at, last_seen_at)
        VALUES (?,?,?,?,?, now(), now())
        """,
        bindingId, familyId, "install-read-writes", Hashes.sha256Hex(token), "iPad");
    return new Device(token, bindingId);
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token, String bindingId) {}
}
