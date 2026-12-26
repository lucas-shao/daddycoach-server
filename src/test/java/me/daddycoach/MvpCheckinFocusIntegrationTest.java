package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import me.daddycoach.checkin.CheckInService;
import me.daddycoach.checkin.GreetingCopy;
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
class MvpCheckinFocusIntegrationTest {
  private static final String ORIGIN = "http://localhost";
  private static final String PASSPHRASE = "test-family-passphrase";
  private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired CheckInService checkInService;

  @BeforeEach
  void reset() {
    IntegrationTestCleanup.reset(jdbc);
    jdbc.update("DELETE FROM activity_type WHERE is_preset = false");
    ensureLearningPresets();
  }

  @AfterEach
  void cleanupDevices() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
  }

  @Test
  void learningEndpointsReturnFeatureDisabledWithValidAuth() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    LocalDate today = LocalDate.now(SHANGHAI);
    List<String> devicePaths = List.of(
        "/api/v1/math",
        "/api/v1/math/sessions",
        "/api/v1/english",
        "/api/v1/english/phrases",
        "/api/v1/recognitions",
        "/api/v1/recognitions/abc",
        "/api/v1/daily-challenges",
        "/api/v1/daily-challenges/abc");
    for (String path : devicePaths) {
      mvc.perform(get(path).header("Authorization", "Bearer " + device.token))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
    }
    mvc.perform(post("/api/v1/math/sessions")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"questionText\":\"1+1\"}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
    mvc.perform(get("/api/v1/reports/" + today + "/math").cookie(dad.cookie))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
    mvc.perform(get("/api/v1/reports/" + today + "/math/abc").cookie(dad.cookie))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
    mvc.perform(get("/api/v1/reports/" + today + "/english").cookie(dad.cookie))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
    mvc.perform(get("/api/v1/reports/" + today + "/english/abc").cookie(dad.cookie))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/v1/learning-records/math/abc")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
    mvc.perform(get("/api/v1/math/sessions"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void activityTypesPlansRecordsAndReportsHideLearning() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    LocalDate today = LocalDate.now(SHANGHAI);
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    String pianoId = typeId("piano");
    String ropeId = typeId("rope");
    String mathId = typeId("math");
    String englishId = typeId("english");

    mvc.perform(get("/api/v1/activity-types").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.code=='math')]").isEmpty())
        .andExpect(jsonPath("$.data.items[?(@.code=='english')]").isEmpty())
        .andExpect(jsonPath("$.data.items[?(@.category=='learning')]").isEmpty())
        .andExpect(jsonPath("$.data.items[?(@.code=='english_daily')]").isNotEmpty())
        .andExpect(jsonPath("$.data.items[?(@.code=='reading')]").isNotEmpty());

    mvc.perform(post("/api/v1/activity-types")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"name\":\"数学\",\"metricType\":\"count\"}"))
        .andExpect(status().isConflict());
    mvc.perform(post("/api/v1/activity-types")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"name\":\"口算\",\"metricType\":\"learning\"}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    MvcResult created = mvc.perform(post("/api/v1/activity-types")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"name\":\"画画" + System.nanoTime() % 10000 + "\",\"metricType\":\"minutes\"}"))
        .andExpect(status().isOk())
        .andReturn();
    String customId = mapper.readTree(created.getResponse().getContentAsString()).path("data").path("id").asText();
    int customVersion = mapper.readTree(created.getResponse().getContentAsString()).path("data").path("version").asInt();
    mvc.perform(patch("/api/v1/activity-types/" + customId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + customVersion + ",\"name\":\"英文\"}"))
        .andExpect(status().isUnprocessableEntity());

    int mathVersion = jdbc.queryForObject("SELECT version FROM activity_type WHERE id = ?", Integer.class, mathId);
    mvc.perform(patch("/api/v1/activity-types/" + mathId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + mathVersion + ",\"isActive\":true}"))
        .andExpect(status().isUnprocessableEntity());

    int weekVersion = mapper.readTree(mvc.perform(get("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token))
        .andReturn().getResponse().getContentAsString()).path("data").path("version").asInt();
    Integer plansBefore = jdbc.queryForObject("SELECT COUNT(*) FROM weekly_plan", Integer.class);
    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + weekVersion + ",\"days\":[{\"businessDate\":\"" + today
                + "\",\"items\":[{\"activityTypeId\":\"" + pianoId + "\",\"requirementType\":\"MANDATORY\"},"
                + "{\"activityTypeId\":\"" + mathId + "\",\"requirementType\":\"MANDATORY\"}]}]}"))
        .andExpect(status().isUnprocessableEntity());
    assertEquals(plansBefore, jdbc.queryForObject("SELECT COUNT(*) FROM weekly_plan", Integer.class));
    assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM weekly_plan_item", Integer.class));

    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + weekVersion + ",\"days\":[{\"businessDate\":\"" + today
                + "\",\"items\":[{\"activityTypeId\":\"" + pianoId + "\",\"requirementType\":\"MANDATORY\"},"
                + "{\"activityTypeId\":\"" + ropeId + "\",\"requirementType\":\"OPTIONAL_POOL\"}]}]}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + today + "')].items[*].requirementType")
            .value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("MANDATORY"))))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + today + "')].mandatoryCount")
            .value(org.hamcrest.Matchers.hasItem(2)))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + today + "')].poolCount")
            .value(org.hamcrest.Matchers.hasItem(0)));

    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    String planId = jdbc.queryForObject("SELECT id FROM weekly_plan WHERE week_start = ?", String.class, java.sql.Date.valueOf(weekStart));
    jdbc.update(
        """
        INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, status)
        VALUES (?,?,?,?,?,'MANDATORY','pending')
        """,
        Ulids.next(), planId, childId, java.sql.Date.valueOf(today), mathId);
    jdbc.update(
        """
        INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, status)
        VALUES (?,?,?,?,?,'OPTIONAL_POOL','candidate')
        """,
        Ulids.next(), planId, childId, java.sql.Date.valueOf(today), englishId);

    mvc.perform(get("/api/v1/weekly-plans/" + weekStart).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + today + "')].items[*].code").value(
            org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.not(org.hamcrest.Matchers.isOneOf("math", "english")))));

    mvc.perform(post("/api/v1/weekly-plans/" + weekStart.plusDays(7) + "/copy-preview")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"mode\":\"merge\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[*].items[*].activityTypeId").value(
            org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem(mathId))));

    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + mathId + "\",\"value\":1}"))
        .andExpect(status().isUnprocessableEntity());

    jdbc.update(
        """
        INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source)
        VALUES (?,?,?,?, now(), 25, '分钟', 'plan')
        """,
        Ulids.next(), childId, pianoId, java.sql.Date.valueOf(today));
    jdbc.update(
        """
        INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source)
        VALUES (?,?,?,?, now(), 1, null, 'plan')
        """,
        Ulids.next(), childId, mathId, java.sql.Date.valueOf(today));

    mvc.perform(get("/api/v1/activity-records").param("from", today.toString()).param("to", today.toString())
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.activityTypeId=='" + mathId + "')]").isEmpty())
        .andExpect(jsonPath("$.data.items[?(@.activityTypeId=='" + pianoId + "')]").isNotEmpty());

    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.challenge").value((Object) null))
        .andExpect(jsonPath("$.data.resume").value((Object) null))
        .andExpect(jsonPath("$.data.greeting").isMap())
        .andExpect(jsonPath("$.data.plan").isMap())
        .andExpect(jsonPath("$.data.checkIn").isMap())
        .andExpect(jsonPath("$.data.plan.mandatory[?(@.code=='math')]").isEmpty())
        .andExpect(jsonPath("$.data.plan.items[?(@.code=='math')]").isEmpty())
        .andExpect(jsonPath("$.data.plan.items[?(@.code=='english')]").isEmpty())
        .andExpect(jsonPath("$.data.plan.optional.length()").value(0));

    mvc.perform(get("/api/v1/check-ins/" + today).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.challenge").value((Object) null))
        .andExpect(jsonPath("$.data.mandatory[?(@.code=='math')]").isEmpty())
        .andExpect(jsonPath("$.data.items[?(@.code=='math')]").isEmpty())
        .andExpect(jsonPath("$.data.optional.length()").value(0));

    mvc.perform(get("/api/v1/reports/" + today).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mathSummary").value((Object) null))
        .andExpect(jsonPath("$.data.englishSummary").value((Object) null))
        .andExpect(jsonPath("$.data.challengeSummary").value((Object) null))
        .andExpect(jsonPath("$.data.weeklyPlanSummary").isMap())
        .andExpect(jsonPath("$.data.checkInSummary").isMap());
    String reportBlob = mvc.perform(get("/api/v1/reports/" + today).cookie(dad.cookie))
        .andReturn().getResponse().getContentAsString();
    JsonNode report = mapper.readTree(reportBlob).path("data");
    String summaryBlob = report.path("summary").asText() + report.path("attentionItems").toString();
    assertFalse(summaryBlob.contains("数学"));
    assertFalse(summaryBlob.contains("英语"));
    assertFalse(summaryBlob.contains("英文"));
  }

  @Test
  void completedLearningHistoryDoesNotCountAndRecomputeIsIdempotent() throws Exception {
    Device device = bind(login());
    LocalDate today = LocalDate.now(SHANGHAI);
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    String familyId = jdbc.queryForObject("SELECT family_id FROM child_profile", String.class);
    String pianoId = typeId("piano");
    String mathId = typeId("math");
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    String planId = Ulids.next();
    jdbc.update(
        "INSERT INTO weekly_plan (id, family_id, child_id, week_start, week_end, status) VALUES (?,?,?,?,?,'saved')",
        planId, familyId, childId, java.sql.Date.valueOf(weekStart), java.sql.Date.valueOf(weekStart.plusDays(6)));
    String pianoItem = Ulids.next();
    String mathItem = Ulids.next();
    jdbc.update(
        "INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, status) VALUES (?,?,?,?,?,'MANDATORY','pending')",
        pianoItem, planId, childId, java.sql.Date.valueOf(today), pianoId);
    jdbc.update(
        "INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, status) VALUES (?,?,?,?,?,'MANDATORY','completed')",
        mathItem, planId, childId, java.sql.Date.valueOf(today), mathId);
    jdbc.update(
        "INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source) VALUES (?,?,?,?, now(), 25, '分钟', 'plan')",
        Ulids.next(), childId, pianoId, java.sql.Date.valueOf(today));

    checkInService.recompute(childId, today);
    Integer version = jdbc.queryForObject(
        "SELECT version FROM daily_check_in WHERE business_date = ?", Integer.class, java.sql.Date.valueOf(today));
    String status = jdbc.queryForObject(
        "SELECT status FROM daily_check_in WHERE business_date = ?", String.class, java.sql.Date.valueOf(today));
    Integer planned = jdbc.queryForObject(
        "SELECT planned_count FROM daily_check_in WHERE business_date = ?", Integer.class, java.sql.Date.valueOf(today));
    assertEquals("completed", status);
    assertEquals(1, planned);
    checkInService.recompute(childId, today);
    assertEquals(version, jdbc.queryForObject(
        "SELECT version FROM daily_check_in WHERE business_date = ?", Integer.class, java.sql.Date.valueOf(today)));
    assertEquals(1, jdbc.queryForObject(
        "SELECT COUNT(*) FROM weekly_plan_item WHERE id = ? AND status = 'completed'", Integer.class, mathItem));

    int checkInsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM daily_check_in", Integer.class);
    mvc.perform(get("/api/v1/check-ins").param("month", YearMonth.from(today).toString())
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + today + "')].plannedCount").value(org.hamcrest.Matchers.hasItem(1)));
    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token)).andExpect(status().isOk());
    mvc.perform(get("/api/v1/check-ins/" + today).header("Authorization", "Bearer " + device.token)).andExpect(status().isOk());
    assertEquals(checkInsBefore, jdbc.queryForObject("SELECT COUNT(*) FROM daily_check_in", Integer.class));
    assertEquals(version, jdbc.queryForObject(
        "SELECT version FROM daily_check_in WHERE business_date = ?", Integer.class, java.sql.Date.valueOf(today)));
  }

  @Test
  void hiddenItemsSurvivePlanSaveAndVersionConflictRollsBack() throws Exception {
    login();
    Device device = bindDirect();
    LocalDate today = LocalDate.now(SHANGHAI);
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    String pianoId = typeId("piano");
    String mathId = typeId("math");
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    String familyId = jdbc.queryForObject("SELECT family_id FROM child_profile", String.class);
    String planId = Ulids.next();
    jdbc.update(
        "INSERT INTO weekly_plan (id, family_id, child_id, week_start, week_end, status, version) VALUES (?,?,?,?,?,'saved',1)",
        planId, familyId, childId, java.sql.Date.valueOf(weekStart), java.sql.Date.valueOf(weekStart.plusDays(6)));
    String mathItem = Ulids.next();
    jdbc.update(
        """
        INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, status)
        VALUES (?,?,?,?,?,'MANDATORY','pending')
        """,
        mathItem, planId, childId, java.sql.Date.valueOf(today), mathId);

    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":1,\"days\":[{\"businessDate\":\"" + today
                + "\",\"items\":[{\"activityTypeId\":\"" + pianoId + "\"}]}]}"))
        .andExpect(status().isOk());
    assertEquals("pending", jdbc.queryForObject(
        "SELECT status FROM weekly_plan_item WHERE id = ?", String.class, mathItem));

    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":1,\"days\":[{\"businessDate\":\"" + today + "\",\"items\":[]}]}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
    assertEquals(2, jdbc.queryForObject("SELECT version FROM weekly_plan WHERE id = ?", Integer.class, planId));
    assertEquals("pending", jdbc.queryForObject(
        "SELECT status FROM weekly_plan_item WHERE id = ?", String.class, mathItem));
  }

  @Test
  void greetingMigrationAndForbiddenCachedGreetingFallsBack() throws Exception {
    Device device = bind(login());
    Integer rows = jdbc.queryForObject("SELECT COUNT(*) FROM greeting_fallback_bank", Integer.class);
    assertEquals(30, rows);
    assertEquals("弹错一个音也没关系，慢慢来", greetingSeq(11));
    assertEquals("累了就歇一歇", greetingSeq(12));
    assertEquals("今天想跟着音乐跳支舞吗？", greetingSeq(19));
    assertEquals("跳绳时试试自己的节奏", greetingSeq(20));
    assertEquals("每一次坚持都值得开心", greetingSeq(24));

    String familyId = jdbc.queryForObject("SELECT id FROM family", String.class);
    LocalDate today = LocalDate.now(SHANGHAI);
    jdbc.update(
        """
        INSERT INTO daily_greeting (id, family_id, greeting_date, greeting_text, quote_text, quote_author, funny_twist, combo_hash, source)
        VALUES (?,?,?,?,?,?,?,?, 'CODEX')
        """,
        Ulids.next(), familyId, java.sql.Date.valueOf(today),
        "今天去做数学题吧", "学而不思则罔", "孔子", "做题也要开心",
        Hashes.sha256Hex("unsafe"));
    MvcResult greetings = mvc.perform(get("/api/v1/greetings/today").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode todayGreeting = mapper.readTree(greetings.getResponse().getContentAsString()).path("data").path("today");
    String blob = todayGreeting.path("greetingText").asText() + todayGreeting.path("quoteText").asText()
        + todayGreeting.path("funnyTwist").asText();
    assertFalse(GreetingCopy.containsForbidden(blob), blob);
    assertEquals("FALLBACK_BANK", todayGreeting.path("source").asText());
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM daily_greeting WHERE greeting_text = '今天去做数学题吧'", Integer.class));

    MvcResult home = mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andReturn();
    String homeGreeting = mapper.readTree(home.getResponse().getContentAsString()).path("data").path("greeting").toString();
    assertFalse(GreetingCopy.containsForbidden(homeGreeting), homeGreeting);
  }

  private String greetingSeq(int seq) {
    return jdbc.queryForObject("SELECT greeting_text FROM greeting_fallback_bank WHERE seq = ?", String.class, seq);
  }

  private void ensureLearningPresets() {
    String familyId = jdbc.queryForObject("SELECT id FROM family", String.class);
    insertPreset(familyId, "math", "数学", "learning", "math");
    insertPreset(familyId, "english", "英文", "learning", "english");
  }

  private void insertPreset(String familyId, String code, String name, String category, String icon) {
    Integer exists = jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_type WHERE family_id = ? AND code = ?", Integer.class, familyId, code);
    if (exists != null && exists > 0) {
      jdbc.update("UPDATE activity_type SET is_active = true WHERE family_id = ? AND code = ?", familyId, code);
      return;
    }
    jdbc.update(
        """
        INSERT INTO activity_type
          (id, family_id, code, name, category, icon_key, metric_type, unit, pb_enabled, is_preset, is_active)
        VALUES (?,?,?,?,?,?, 'learning', null, false, true, true)
        """,
        Ulids.next(), familyId, code, name, category, icon);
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
    String token = "mvp-flat-" + UUID.randomUUID();
    String bindingId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO device_binding (id, family_id, device_id, token_digest, device_name, bound_at, last_seen_at)
        VALUES (?,?,?,?,?, now(), now())
        """,
        bindingId, jdbc.queryForObject("SELECT id FROM family", String.class), "mvp-flat-" + UUID.randomUUID(),
        Hashes.sha256Hex(token), "iPad");
    return new Device(token, bindingId);
  }

  private Device bind(Session dad) throws Exception {
    MvcResult pairing = mvc.perform(post("/api/v1/devices/pairing-codes")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andReturn();
    String code = mapper.readTree(pairing.getResponse().getContentAsString()).path("data").path("pairingCode").asText();
    MvcResult bound = mvc.perform(post("/api/v1/devices/bind")
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"pairingCode\":\"" + code + "\",\"deviceId\":\"mvp-" + UUID.randomUUID()
                + "\",\"deviceName\":\"iPad\"}"))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode data = mapper.readTree(bound.getResponse().getContentAsString()).path("data");
    return new Device(data.path("deviceToken").asText(), data.path("deviceBindingId").asText());
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token, String bindingId) {}
}
