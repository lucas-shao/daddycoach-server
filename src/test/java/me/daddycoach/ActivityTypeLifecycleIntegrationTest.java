package me.daddycoach;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneId;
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
class ActivityTypeLifecycleIntegrationTest {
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
  void presetActivityTypeCanBeEditedIncludingNameIconAndSortOrder() throws Exception {
    Device device = bindDirect();
    String pianoId = typeId("piano");
    int version = versionOf(pianoId);

    mvc.perform(patch("/api/v1/activity-types/" + pianoId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"name\":\"钢琴课\",\"iconKey\":\"piano-gold\",\"sortOrder\":9}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.id").value(pianoId))
        .andExpect(jsonPath("$.data.name").value("钢琴课"))
        .andExpect(jsonPath("$.data.iconKey").value("piano-gold"))
        .andExpect(jsonPath("$.data.sortOrder").value(9))
        .andExpect(jsonPath("$.data.isPreset").value(true))
        .andExpect(jsonPath("$.data.isActive").value(true));

    int nextVersion = versionOf(pianoId);
    mvc.perform(put("/api/v1/activity-types/" + pianoId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + nextVersion + ",\"name\":\"钢琴\",\"iconKey\":\"piano\",\"sortOrder\":0}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.name").value("钢琴"))
        .andExpect(jsonPath("$.data.iconKey").value("piano"))
        .andExpect(jsonPath("$.data.sortOrder").value(0));
  }

  @Test
  void historicalRecordsLockMetricTypeAndUnit() throws Exception {
    Device device = bindDirect();
    String ropeId = typeId("rope");
    createRecord(device, ropeId, 80);
    int version = versionOf(ropeId);

    mvc.perform(patch("/api/v1/activity-types/" + ropeId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"metricType\":\"minutes\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("STATE_CONFLICT"))
        .andExpect(jsonPath("$.message").value("已有记录的项目不能修改记录方式或单位"));

    mvc.perform(patch("/api/v1/activity-types/" + ropeId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"unit\":\"下\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("STATE_CONFLICT"))
        .andExpect(jsonPath("$.message").value("已有记录的项目不能修改记录方式或单位"));

    assertEquals("count", jdbc.queryForObject("SELECT metric_type FROM activity_type WHERE id = ?", String.class, ropeId));
    assertEquals("个", jdbc.queryForObject("SELECT unit FROM activity_type WHERE id = ?", String.class, ropeId));
  }

  @Test
  void deletePresetIsSoftIdempotentAndHiddenFromActiveLists() throws Exception {
    Session dad = login();
    Device device = bindDirect();
    String pianoId = typeId("piano");
    String ropeId = typeId("rope");
    LocalDate today = LocalDate.now(SHANGHAI);
    LocalDate tomorrow = today.plusDays(1);
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    savePlan(device, weekStart, today, pianoId, ropeId);
    if (!tomorrow.isBefore(weekStart.plusDays(7))) {
      weekStart = tomorrow.with(java.time.DayOfWeek.MONDAY);
    }
    savePlan(device, tomorrow.with(java.time.DayOfWeek.MONDAY), tomorrow, pianoId, ropeId);

    mvc.perform(delete("/api/v1/activity-types/" + pianoId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.id").value(pianoId))
        .andExpect(jsonPath("$.data.isActive").value(false))
        .andExpect(jsonPath("$.data.name").value("钢琴"));

    assertEquals(Boolean.FALSE, jdbc.queryForObject("SELECT is_active FROM activity_type WHERE id = ?", Boolean.class, pianoId));
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM activity_type WHERE id = ?", Integer.class, pianoId));

    mvc.perform(delete("/api/v1/activity-types/" + pianoId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.isActive").value(false));

    mvc.perform(get("/api/v1/activity-types").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.id=='" + pianoId + "')]").isEmpty())
        .andExpect(jsonPath("$.data.items[?(@.code=='rope')]").isNotEmpty());

    mvc.perform(get("/api/v1/family/bootstrap").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.activityTypes[?(@.id=='" + pianoId + "')]").isEmpty())
        .andExpect(jsonPath("$.data.activityTypes[?(@.code=='rope')]").isNotEmpty());

    mvc.perform(get("/api/v1/weekly-plans/" + tomorrow.with(java.time.DayOfWeek.MONDAY))
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + tomorrow + "')].items[*].activityTypeId", not(hasItem(pianoId))))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + tomorrow + "')].items[*].activityTypeId", hasItem(ropeId)));

    mvc.perform(get("/api/v1/activity-types").cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.id=='" + pianoId + "')]").isEmpty());
  }

  @Test
  void deletedPresetRemainsReadableOnHistoricalSurfaces() throws Exception {
    Session dad = login();
    Device device = bindDirect();
    LocalDate today = LocalDate.now(SHANGHAI);
    LocalDate yesterday = today.minusDays(1);
    String pianoId = typeId("piano");
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    insertHistoricalPlanAndRecord(childId, pianoId, yesterday, 25, "分钟");
    createRecord(device, pianoId, 30);

    mvc.perform(delete("/api/v1/activity-types/" + pianoId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk());

    mvc.perform(get("/api/v1/check-ins/" + yesterday).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].name").value("钢琴"))
        .andExpect(jsonPath("$.data.items[0].iconKey").value("piano"))
        .andExpect(jsonPath("$.data.items[0].unit").value("分钟"))
        .andExpect(jsonPath("$.data.activities[0].name").value("钢琴"))
        .andExpect(jsonPath("$.data.activities[0].iconKey").value("piano"))
        .andExpect(jsonPath("$.data.activities[0].unit").value("分钟"));

    mvc.perform(get("/api/v1/activity-records").param("activityTypeId", pianoId).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].name").value("钢琴"))
        .andExpect(jsonPath("$.data.items[0].iconKey").value("piano"))
        .andExpect(jsonPath("$.data.items[0].unit").value("分钟"));

    mvc.perform(get("/api/v1/personal-bests").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.activityTypeId=='" + pianoId + "')].name", hasItem("钢琴")))
        .andExpect(jsonPath("$.data.items[?(@.activityTypeId=='" + pianoId + "')].iconKey", hasItem("piano")))
        .andExpect(jsonPath("$.data.items[?(@.activityTypeId=='" + pianoId + "')].unit", hasItem("分钟")));

    mvc.perform(get("/api/v1/home").param("date", yesterday.toString()).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.plan.items[0].name").value("钢琴"))
        .andExpect(jsonPath("$.data.plan.items[0].iconKey").value("piano"))
        .andExpect(jsonPath("$.data.plan.items[0].unit").value("分钟"));

    mvc.perform(get("/api/v1/reports/" + yesterday).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.activitySummary[0].name").value("钢琴"))
        .andExpect(jsonPath("$.data.activitySummary[0].iconKey").value("piano"))
        .andExpect(jsonPath("$.data.activitySummary[0].unit").value("分钟"));
  }

  @Test
  void weeklyPlanDropsDeletedTypeOnFutureDatesWithoutRewritingHistory() throws Exception {
    Device device = bindDirect();
    LocalDate today = LocalDate.now(SHANGHAI);
    LocalDate yesterday = today.minusDays(1);
    LocalDate tomorrow = today.plusDays(1);
    String pianoId = typeId("piano");
    String ropeId = typeId("rope");
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    insertHistoricalPlanAndRecord(childId, pianoId, yesterday, 20, "分钟");
    savePlan(device, today.with(java.time.DayOfWeek.MONDAY), today, pianoId, ropeId);
    savePlan(device, tomorrow.with(java.time.DayOfWeek.MONDAY), tomorrow, pianoId, ropeId);
    createRecord(device, pianoId, 25);

    Integer yesterdayItems = jdbc.queryForObject(
        "SELECT COUNT(*) FROM weekly_plan_item WHERE activity_type_id = ? AND business_date = ? AND status <> 'removed'",
        Integer.class, pianoId, java.sql.Date.valueOf(yesterday));
    assertEquals(1, yesterdayItems);

    mvc.perform(delete("/api/v1/activity-types/" + pianoId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk());

    assertEquals(1, jdbc.queryForObject(
        "SELECT COUNT(*) FROM weekly_plan_item WHERE activity_type_id = ? AND business_date = ? AND status <> 'removed'",
        Integer.class, pianoId, java.sql.Date.valueOf(yesterday)));
    assertEquals(0, jdbc.queryForObject(
        "SELECT COUNT(*) FROM weekly_plan_item WHERE activity_type_id = ? AND business_date = ? AND status IN ('pending','candidate')",
        Integer.class, pianoId, java.sql.Date.valueOf(tomorrow)));
    assertEquals(1, jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_record WHERE activity_type_id = ? AND business_date = ? AND deleted_at IS NULL",
        Integer.class, pianoId, java.sql.Date.valueOf(yesterday)));

    mvc.perform(get("/api/v1/weekly-plans/" + tomorrow.with(java.time.DayOfWeek.MONDAY))
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + tomorrow + "')].items[*].activityTypeId", not(hasItem(pianoId))));

    JsonNode yesterdayPlan = mapper.readTree(mvc.perform(get("/api/v1/check-ins/" + yesterday)
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString()).path("data");
    assertEquals("钢琴", yesterdayPlan.path("items").get(0).path("name").asText());
    assertFalse(yesterdayPlan.path("items").get(0).path("name").asText().isBlank());
    assertTrue(yesterdayPlan.path("items").get(0).path("name").asText().contains("钢琴"));
  }

  private void insertHistoricalPlanAndRecord(String childId, String typeId, LocalDate date, int value, String unit) {
    String familyId = jdbc.queryForObject("SELECT id FROM family", String.class);
    LocalDate weekStart = date.with(java.time.DayOfWeek.MONDAY);
    String planId = jdbc.query(
        "SELECT id FROM weekly_plan WHERE child_id = ? AND week_start = ?",
        (rs, i) -> rs.getString(1), childId, java.sql.Date.valueOf(weekStart)).stream().findFirst().orElse(null);
    if (planId == null) {
      planId = Ulids.next();
      jdbc.update(
          "INSERT INTO weekly_plan (id, family_id, child_id, week_start, week_end) VALUES (?,?,?,?,?)",
          planId, familyId, childId, java.sql.Date.valueOf(weekStart), java.sql.Date.valueOf(weekStart.plusDays(6)));
    }
    jdbc.update(
        """
        INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, display_order, status, completed_at)
        VALUES (?,?,?,?,?, 'MANDATORY', 0, 'completed', now())
        """,
        Ulids.next(), planId, childId, java.sql.Date.valueOf(date), typeId);
    jdbc.update(
        """
        INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source)
        VALUES (?,?,?,?, now(), ?, ?, 'plan')
        """,
        Ulids.next(), childId, typeId, java.sql.Date.valueOf(date), value, unit);
    jdbc.update(
        """
        INSERT INTO personal_best (id, child_id, activity_type_id, best_value, unit, achieved_at, record_id)
        SELECT ?, ?, ?, ?, ?, now(), id FROM activity_record
        WHERE child_id = ? AND activity_type_id = ? AND business_date = ?
        ORDER BY completed_at DESC LIMIT 1
        ON CONFLICT (child_id, activity_type_id) DO UPDATE SET best_value = EXCLUDED.best_value
        """,
        Ulids.next(), childId, typeId, value, unit, childId, typeId, java.sql.Date.valueOf(date));
  }

  private void savePlan(Device device, LocalDate weekStart, LocalDate date, String firstTypeId, String secondTypeId) throws Exception {
    int weekVersion = mapper.readTree(mvc.perform(get("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token))
        .andReturn().getResponse().getContentAsString()).path("data").path("version").asInt();
    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + weekVersion + ",\"days\":[{\"businessDate\":\"" + date
                + "\",\"items\":[{\"activityTypeId\":\"" + firstTypeId + "\",\"requirementType\":\"MANDATORY\"},"
                + "{\"activityTypeId\":\"" + secondTypeId + "\",\"requirementType\":\"MANDATORY\"}]}]}"))
        .andExpect(status().isOk());
  }

  private JsonNode createRecord(Device device, String typeId, int value) throws Exception {
    MvcResult created = mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + typeId + "\",\"value\":" + value + "}"))
        .andExpect(status().isOk())
        .andReturn();
    return mapper.readTree(created.getResponse().getContentAsString()).path("data");
  }

  private int versionOf(String id) {
    return jdbc.queryForObject("SELECT version FROM activity_type WHERE id = ?", Integer.class, id);
  }

  private String typeId(String code) {
    return jdbc.queryForObject("SELECT id FROM activity_type WHERE code = ?", String.class, code);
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
    assertNotNull(session);
    MvcResult sess = mvc.perform(get("/api/v1/auth/session").cookie(session)).andExpect(status().isOk()).andReturn();
    String latest = mapper.readTree(sess.getResponse().getContentAsString()).path("data").path("csrfToken").asText();
    return new Session(session, latest);
  }

  private Device bindDirect() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
    String token = "activity-type-" + UUID.randomUUID();
    String bindingId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO device_binding (id, family_id, device_id, token_digest, device_name, bound_at, last_seen_at)
        VALUES (?,?,?,?,?, now(), now())
        """,
        bindingId, jdbc.queryForObject("SELECT id FROM family", String.class), "install-activity-type-" + UUID.randomUUID(),
        Hashes.sha256Hex(token), "iPad");
    return new Device(token, bindingId);
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token, String bindingId) {}
}
