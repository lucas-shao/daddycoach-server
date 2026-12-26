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
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import me.daddycoach.checkin.GreetingCopy;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Ulids;
import me.daddycoach.family.FamilyInitializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.util.StreamUtils;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EnglishReadingCheckinIntegrationTest {
  private static final String ORIGIN = "http://localhost";
  private static final String PASSPHRASE = "test-family-passphrase";
  private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
  private static final Pattern ULID = Pattern.compile("^[0-9A-HJKMNP-TV-Z]{26}$");

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired DataSource dataSource;
  @Autowired FamilyInitializer familyInitializer;

  @BeforeEach
  void reset() {
    IntegrationTestCleanup.reset(jdbc);
    jdbc.update("DELETE FROM weekly_plan_item");
    jdbc.update("DELETE FROM weekly_plan");
    jdbc.update("DELETE FROM activity_type WHERE is_preset = false");
    restoreOrdinaryPresets();
    ensureLearningPresets();
    deactivateLearningPresets();
  }

  @AfterEach
  void cleanup() {
    IntegrationTestCleanup.reset(jdbc);
    jdbc.update("DELETE FROM activity_type WHERE is_preset = false");
    restoreOrdinaryPresets();
    deactivateLearningPresets();
  }

  @Test
  void flywayV13SqlUsesShanghaiBusinessDateAndKeepsLegacyCodes() throws Exception {
    String sql = StreamUtils.copyToString(
        new ClassPathResource("db/migration/V13__english_reading_checkin_presets.sql").getInputStream(),
        StandardCharsets.UTF_8);
    assertTrue(sql.contains("(now() AT TIME ZONE 'Asia/Shanghai')::date"));
    assertFalse(sql.lines().anyMatch(line -> !line.trim().startsWith("--") && line.contains("CURRENT_DATE")));
    assertTrue(sql.contains("'math', 'english', 'custom'"));
    assertTrue(sql.contains("'english_daily', 'reading'"));
    assertFalse(sql.contains("startsWith"));
    String check = jdbc.queryForObject(
        """
        SELECT pg_get_constraintdef(oid) FROM pg_constraint
        WHERE conrelid = 'activity_type'::regclass AND conname = 'activity_type_code_check'
        """,
        String.class);
    assertNotNull(check);
    assertTrue(check.contains("english_daily"));
    assertTrue(check.contains("reading"));
    assertTrue(check.contains("math"));
    assertTrue(check.contains("english"));
    assertTrue(check.contains("custom"));
  }

  @Test
  void familyInitializerCreatesSixOrdinaryPresetsWhenLearningDisabled() throws Exception {
    deletePreset("english_daily");
    deletePreset("reading");
    familyInitializer.run(emptyArgs());
    assertPreset("english_daily", "英语", "english_daily");
    assertPreset("reading", "阅读", "reading");
    assertEquals(6, jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM activity_type
        WHERE is_preset = true AND is_active = true
          AND code IN ('piano','dance','rope','juggling','english_daily','reading')
        """,
        Integer.class));
    Device device = bindDirect();
    mvc.perform(get("/api/v1/activity-types").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.code=='english_daily')]").isNotEmpty())
        .andExpect(jsonPath("$.data.items[?(@.code=='reading')]").isNotEmpty())
        .andExpect(jsonPath("$.data.items[?(@.code=='math')]").isEmpty())
        .andExpect(jsonPath("$.data.items[?(@.code=='english')]").isEmpty());
    Integer customActive = jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_type WHERE is_preset = false AND is_active = true", Integer.class);
    assertEquals(0, customActive);
  }

  @Test
  void familyInitializerSkipsPresetWhenActiveSameNameCustomExists() {
    deletePreset("english_daily");
    String customId = insertCustom("英语");
    familyInitializer.run(emptyArgs());
    assertEquals(0, jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_type WHERE code = 'english_daily'", Integer.class));
    assertEquals(customId, jdbc.queryForObject(
        "SELECT id FROM activity_type WHERE name = '英语' AND is_active = true", String.class));
    assertEquals(1, jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_type WHERE code = 'reading'", Integer.class));
  }

  @Test
  void v13MigrationIsIdempotentAndProtectsHistoryCapsRemovedAndSameName() throws Exception {
    LocalDate today = LocalDate.now(SHANGHAI);
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    LocalDate weekEnd = weekStart.plusDays(6);
    String familyId = familyId();
    String childId = childId();
    Map<String, Object> mathBefore = snapshotType("math");
    Map<String, Object> englishBefore = snapshotType("english");

    deletePresetPlanItems("english_daily");
    deletePresetPlanItems("reading");
    String planId = Ulids.next();
    jdbc.update(
        "INSERT INTO weekly_plan (id, family_id, child_id, week_start, week_end, status, version) VALUES (?,?,?,?,?,'saved',1)",
        planId, familyId, childId, java.sql.Date.valueOf(weekStart), java.sql.Date.valueOf(weekEnd));

    if (today.isAfter(weekStart)) {
      LocalDate past = today.minusDays(1);
      jdbc.update(
          """
          INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, display_order, status)
          VALUES (?,?,?,?,?,'MANDATORY',0,'removed')
          """,
          Ulids.next(), planId, childId, java.sql.Date.valueOf(past), typeId("math"));
    }

    String removedEnglish = Ulids.next();
    jdbc.update(
        """
        INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, display_order, status)
        VALUES (?,?,?,?,?,'MANDATORY',3,'removed')
        """,
        removedEnglish, planId, childId, java.sql.Date.valueOf(today), typeId("english_daily"));

    LocalDate nextWeekStart = weekStart.plusDays(7);
    String nextPlanId = Ulids.next();
    jdbc.update(
        "INSERT INTO weekly_plan (id, family_id, child_id, week_start, week_end, status, version) VALUES (?,?,?,?,?,'saved',1)",
        nextPlanId, familyId, childId, java.sql.Date.valueOf(nextWeekStart), java.sql.Date.valueOf(nextWeekStart.plusDays(6)));
    LocalDate sevenDay = nextWeekStart;
    LocalDate eightDay = nextWeekStart.plusDays(1);
    fillDay(nextPlanId, childId, sevenDay, 7, 0);
    fillDay(nextPlanId, childId, eightDay, 8, 0);

    Integer checkInsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM daily_check_in", Integer.class);
    Integer plansBefore = jdbc.queryForObject("SELECT COUNT(*) FROM weekly_plan", Integer.class);

    applyV13();

    assertEquals(mathBefore, snapshotType("math"));
    assertEquals(englishBefore, snapshotType("english"));
    assertEquals(checkInsBefore, jdbc.queryForObject("SELECT COUNT(*) FROM daily_check_in", Integer.class));
    assertEquals(plansBefore, jdbc.queryForObject("SELECT COUNT(*) FROM weekly_plan", Integer.class));
    assertEquals("removed", jdbc.queryForObject(
        "SELECT status FROM weekly_plan_item WHERE id = ?", String.class, removedEnglish));
    assertEquals(0, jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM weekly_plan_item
        WHERE child_id = ? AND business_date = ? AND activity_type_id = ? AND status <> 'removed'
        """,
        Integer.class, childId, java.sql.Date.valueOf(today), typeId("english_daily")));
    assertEquals(1, jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM weekly_plan_item
        WHERE child_id = ? AND business_date = ? AND activity_type_id = ? AND status = 'pending'
          AND requirement_type = 'MANDATORY'
        """,
        Integer.class, childId, java.sql.Date.valueOf(today), typeId("reading")));

    if (today.isAfter(weekStart)) {
      LocalDate past = today.minusDays(1);
      assertEquals(0, jdbc.queryForObject(
          """
          SELECT COUNT(*) FROM weekly_plan_item i
          JOIN activity_type a ON a.id = i.activity_type_id
          WHERE i.business_date = ? AND a.code IN ('english_daily','reading')
          """,
          Integer.class, java.sql.Date.valueOf(past)));
    }

    List<String> added = jdbc.query(
        """
        SELECT a.code FROM weekly_plan_item i
        JOIN activity_type a ON a.id = i.activity_type_id
        WHERE i.business_date = ? AND i.status <> 'removed' AND a.code IN ('english_daily','reading')
        ORDER BY a.code
        """,
        (rs, i) -> rs.getString(1), java.sql.Date.valueOf(sevenDay));
    assertEquals(List.of("english_daily"), added);
    assertEquals(8, activeCount(childId, sevenDay));
    assertEquals(8, activeCount(childId, eightDay));
    assertEquals(0, jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM weekly_plan_item i
        JOIN activity_type a ON a.id = i.activity_type_id
        WHERE i.business_date = ? AND a.code IN ('english_daily','reading')
        """,
        Integer.class, java.sql.Date.valueOf(eightDay)));

    Integer versionAfterFirst = jdbc.queryForObject("SELECT version FROM weekly_plan WHERE id = ?", Integer.class, planId);
    Integer nextVersionAfterFirst = jdbc.queryForObject("SELECT version FROM weekly_plan WHERE id = ?", Integer.class, nextPlanId);
    assertEquals(2, versionAfterFirst);
    assertEquals(2, nextVersionAfterFirst);
    List<Map<String, Object>> itemsAfterFirst = snapshotPlanItems(planId);
    List<Map<String, Object>> nextItemsAfterFirst = snapshotPlanItems(nextPlanId);
    List<Map<String, Object>> typesAfterFirst = snapshotPresetPair();

    applyV13();

    assertEquals(versionAfterFirst, jdbc.queryForObject("SELECT version FROM weekly_plan WHERE id = ?", Integer.class, planId));
    assertEquals(nextVersionAfterFirst, jdbc.queryForObject("SELECT version FROM weekly_plan WHERE id = ?", Integer.class, nextPlanId));
    assertEquals(itemsAfterFirst, snapshotPlanItems(planId));
    assertEquals(nextItemsAfterFirst, snapshotPlanItems(nextPlanId));
    assertEquals(typesAfterFirst, snapshotPresetPair());
    assertEquals(mathBefore, snapshotType("math"));
    assertEquals(englishBefore, snapshotType("english"));
    assertUlid(typeId("english_daily"));
    assertUlid(typeId("reading"));
  }

  @Test
  void v13SkipsPresetWhenActiveCustomHasSameName() throws Exception {
    deletePreset("english_daily");
    String customId = insertCustom("英语");
    applyV13();
    assertEquals(0, jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_type WHERE code = 'english_daily'", Integer.class));
    assertEquals(customId, jdbc.queryForObject("SELECT id FROM activity_type WHERE id = ?", String.class, customId));
    applyV13();
    assertEquals(0, jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_type WHERE code = 'english_daily'", Integer.class));
  }

  @Test
  void planCopyRecordPbAndSurfacesShowEnglishAndReading() throws Exception {
    Session dad = login();
    Device device = bindDirect();
    LocalDate today = LocalDate.now(SHANGHAI);
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    String englishId = typeId("english_daily");
    String readingId = typeId("reading");
    String mathId = typeId("math");
    String legacyEnglishId = typeId("english");

    mvc.perform(get("/api/v1/activity-types").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.code=='english_daily')].name").value(org.hamcrest.Matchers.hasItem("英语")))
        .andExpect(jsonPath("$.data.items[?(@.code=='reading')].metricType").value(org.hamcrest.Matchers.hasItem("minutes")));

    int weekVersion = mapper.readTree(mvc.perform(get("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token))
        .andReturn().getResponse().getContentAsString()).path("data").path("version").asInt();

    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + weekVersion + ",\"days\":[{\"businessDate\":\"" + today
                + "\",\"items\":[{\"activityTypeId\":\"" + englishId + "\",\"requirementType\":\"MANDATORY\"},"
                + "{\"activityTypeId\":\"" + mathId + "\",\"requirementType\":\"MANDATORY\"}]}]}"))
        .andExpect(status().isUnprocessableEntity());
    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + weekVersion + ",\"days\":[{\"businessDate\":\"" + today
                + "\",\"items\":[{\"activityTypeId\":\"" + legacyEnglishId + "\",\"requirementType\":\"MANDATORY\"}]}]}"))
        .andExpect(status().isUnprocessableEntity());

    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + weekVersion + ",\"days\":[{\"businessDate\":\"" + today
                + "\",\"items\":[{\"activityTypeId\":\"" + englishId + "\",\"requirementType\":\"MANDATORY\"},"
                + "{\"activityTypeId\":\"" + readingId + "\",\"requirementType\":\"MANDATORY\"}]}]}"))
        .andExpect(status().isOk());

    mvc.perform(post("/api/v1/weekly-plans/" + weekStart.plusDays(7) + "/copy-preview")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"mode\":\"merge\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[*].items[*].activityTypeId").value(
            org.hamcrest.Matchers.hasItems(englishId, readingId)));

    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + mathId + "\",\"value\":1}"))
        .andExpect(status().isUnprocessableEntity());
    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + legacyEnglishId + "\",\"value\":1}"))
        .andExpect(status().isUnprocessableEntity());

    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + englishId + "\",\"value\":121}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.code").value("OUTLIER_CONFIRM_REQUIRED"));
    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + englishId + "\",\"value\":1441}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.code").value("VALUE_EXCEEDS_HARD_LIMIT"));

    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + englishId + "\",\"value\":20}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.pbOutcome").value("baseline"));
    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + englishId + "\",\"value\":20}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.pbOutcome").value("tied"));
    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + englishId + "\",\"value\":25}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.pbOutcome").value("breakthrough"));
    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + readingId + "\",\"value\":30}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.pbOutcome").value("baseline"));

    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.plan.items[?(@.code=='english_daily')]").isNotEmpty())
        .andExpect(jsonPath("$.data.plan.items[?(@.code=='reading')]").isNotEmpty())
        .andExpect(jsonPath("$.data.plan.mandatory[?(@.code=='english_daily')]").isNotEmpty())
        .andExpect(jsonPath("$.data.plan.mandatory[?(@.code=='reading')]").isNotEmpty())
        .andExpect(jsonPath("$.data.plan.optional.length()").value(0))
        .andExpect(jsonPath("$.data.checkIn.plannedCount").value(2))
        .andExpect(jsonPath("$.data.checkIn.completedCount").value(2));

    mvc.perform(get("/api/v1/check-ins/" + today).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.code=='english_daily')]").isNotEmpty())
        .andExpect(jsonPath("$.data.mandatory[?(@.code=='english_daily')]").isNotEmpty())
        .andExpect(jsonPath("$.data.optional.length()").value(0))
        .andExpect(jsonPath("$.data.activities[?(@.activity_type_id=='" + englishId + "')]").isNotEmpty())
        .andExpect(jsonPath("$.data.activities[?(@.activity_type_id=='" + readingId + "')]").isNotEmpty());

    mvc.perform(get("/api/v1/check-ins").param("month", YearMonth.from(today).toString())
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + today + "')].plannedCount")
            .value(org.hamcrest.Matchers.hasItem(2)));

    mvc.perform(get("/api/v1/activity-records").param("from", today.minusDays(30).toString()).param("to", today.toString())
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.activityTypeId=='" + englishId + "')]").isNotEmpty())
        .andExpect(jsonPath("$.data.items[?(@.activityTypeId=='" + readingId + "')]").isNotEmpty());

    mvc.perform(get("/api/v1/personal-bests").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.activityTypeId=='" + englishId + "')].bestValue")
            .value(org.hamcrest.Matchers.hasItem(25)))
        .andExpect(jsonPath("$.data.items[?(@.activityTypeId=='" + readingId + "')].bestValue")
            .value(org.hamcrest.Matchers.hasItem(30)));

    MvcResult report = mvc.perform(get("/api/v1/reports/" + today).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mathSummary").value((Object) null))
        .andExpect(jsonPath("$.data.englishSummary").value((Object) null))
        .andExpect(jsonPath("$.data.challengeSummary").value((Object) null))
        .andReturn();
    JsonNode data = mapper.readTree(report.getResponse().getContentAsString()).path("data");
    String summary = data.path("summary").asText();
    assertTrue(summary.contains("英语") || data.path("activitySummary").toString().contains("英语"), summary);
    assertTrue(data.path("activitySummary").toString().contains("阅读"), data.path("activitySummary").toString());
    assertFalse(summary.contains("跟读"));
    assertFalse(summary.contains("数学"));
  }

  @Test
  void outboundReportAllowsOrdinaryEnglishWhileGreetingStillBlocksIt() throws Exception {
    Session dad = login();
    Device device = bindDirect();
    LocalDate today = LocalDate.now(SHANGHAI);
    String familyId = familyId();
    jdbc.update(
        """
        INSERT INTO daily_greeting (id, family_id, greeting_date, greeting_text, quote_text, quote_author, funny_twist, combo_hash, source)
        VALUES (?,?,?,?,?,?,?,?, 'CODEX')
        """,
        Ulids.next(), familyId, java.sql.Date.valueOf(today),
        "今天记得练英语", "学而不思则罔", "孔子", "慢慢来",
        Hashes.sha256Hex("unsafe-english-daily"));
    MvcResult greetings = mvc.perform(get("/api/v1/greetings/today").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode todayGreeting = mapper.readTree(greetings.getResponse().getContentAsString()).path("data").path("today");
    String blob = todayGreeting.path("greetingText").asText() + todayGreeting.path("quoteText").asText()
        + todayGreeting.path("funnyTwist").asText();
    assertFalse(GreetingCopy.containsForbidden(blob), blob);
    assertFalse(blob.contains("英语"));

    mvc.perform(put("/api/v1/dad-notes/" + today.plusDays(1))
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":0,\"content\":\"今天英语和阅读都完成了，继续加油。\",\"transcribe\":false}"))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/dad-notes/" + today.plusDays(1)).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.note.content").value("今天英语和阅读都完成了，继续加油。"));
  }

  @Test
  void learningEndpointsStayDisabled() throws Exception {
    Session dad = login();
    Device device = bindDirect();
    LocalDate today = LocalDate.now(SHANGHAI);
    mvc.perform(get("/api/v1/math").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
    mvc.perform(get("/api/v1/english").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
    mvc.perform(get("/api/v1/recognitions").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
    mvc.perform(get("/api/v1/daily-challenges").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
    mvc.perform(get("/api/v1/learning-records").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
    mvc.perform(get("/api/v1/learning-records/math/abc").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
    mvc.perform(get("/api/v1/reports/" + today + "/math").cookie(dad.cookie))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
    mvc.perform(get("/api/v1/reports/" + today + "/english").cookie(dad.cookie))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
  }

  private void applyV13() throws Exception {
    String sql = StreamUtils.copyToString(
        new ClassPathResource("db/migration/V13__english_reading_checkin_presets.sql").getInputStream(),
        StandardCharsets.UTF_8);
    try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }

  private void fillDay(String planId, String childId, LocalDate date, int count, int startOrder) {
    List<String> typeIds = new ArrayList<>();
    typeIds.add(typeId("piano"));
    typeIds.add(typeId("dance"));
    typeIds.add(typeId("rope"));
    typeIds.add(typeId("juggling"));
    while (typeIds.size() < count) {
      typeIds.add(insertCustom("填充" + typeIds.size() + date.getDayOfMonth()));
    }
    for (int i = 0; i < count; i++) {
      jdbc.update(
          """
          INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, display_order, status)
          VALUES (?,?,?,?,?,'MANDATORY',?,'pending')
          """,
          Ulids.next(), planId, childId, java.sql.Date.valueOf(date), typeIds.get(i), startOrder + i);
    }
  }

  private int activeCount(String childId, LocalDate date) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM weekly_plan_item WHERE child_id = ? AND business_date = ? AND status <> 'removed'",
        Integer.class, childId, java.sql.Date.valueOf(date));
  }

  private void restoreOrdinaryPresets() {
    familyInitializer.run(emptyArgs());
    jdbc.update(
        """
        UPDATE activity_type SET is_active = true
        WHERE code IN ('piano','dance','rope','juggling','english_daily','reading') AND is_preset = true
        """);
  }

  private void ensureLearningPresets() {
    String familyId = familyId();
    insertLearningPreset(familyId, "math", "数学", "math");
    insertLearningPreset(familyId, "english", "英文", "english");
  }

  private void deactivateLearningPresets() {
    jdbc.update("UPDATE activity_type SET is_active = false WHERE code IN ('math','english')");
  }

  private void insertLearningPreset(String familyId, String code, String name, String icon) {
    Integer exists = jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_type WHERE family_id = ? AND code = ?", Integer.class, familyId, code);
    if (exists != null && exists > 0) {
      return;
    }
    jdbc.update(
        """
        INSERT INTO activity_type
          (id, family_id, code, name, category, icon_key, metric_type, unit, pb_enabled, is_preset, is_active)
        VALUES (?,?,?,?, 'learning', ?, 'learning', null, false, true, false)
        """,
        Ulids.next(), familyId, code, name, icon);
  }

  private void deletePreset(String code) {
    List<String> ids = jdbc.query("SELECT id FROM activity_type WHERE code = ?", (rs, i) -> rs.getString(1), code);
    for (String id : ids) {
      jdbc.update("DELETE FROM personal_best_event WHERE record_id IN (SELECT id FROM activity_record WHERE activity_type_id = ?)", id);
      jdbc.update("DELETE FROM personal_best WHERE activity_type_id = ?", id);
      jdbc.update("DELETE FROM activity_record WHERE activity_type_id = ?", id);
      jdbc.update("DELETE FROM weekly_plan_item WHERE activity_type_id = ?", id);
      jdbc.update("DELETE FROM activity_type WHERE id = ?", id);
    }
  }

  private void deletePresetPlanItems(String code) {
    jdbc.update(
        "DELETE FROM weekly_plan_item WHERE activity_type_id IN (SELECT id FROM activity_type WHERE code = ?)",
        code);
  }

  private String insertCustom(String name) {
    String id = Ulids.next();
    jdbc.update(
        """
        INSERT INTO activity_type
          (id, family_id, code, name, category, icon_key, metric_type, unit, pb_enabled, soft_limit, hard_limit, is_preset, is_active)
        VALUES (?,?, 'custom', ?, 'custom', 'star', 'minutes', '分钟', true, 120, 1440, false, true)
        """,
        id, familyId(), name);
    return id;
  }

  private void assertPreset(String code, String name, String icon) {
    Map<String, Object> row = jdbc.queryForMap("SELECT * FROM activity_type WHERE code = ?", code);
    assertEquals(name, row.get("name"));
    assertEquals("interest", row.get("category"));
    assertEquals(icon, row.get("icon_key"));
    assertEquals("minutes", row.get("metric_type"));
    assertEquals("分钟", row.get("unit"));
    assertEquals(true, row.get("pb_enabled"));
    assertEquals(120, ((Number) row.get("soft_limit")).intValue());
    assertEquals(1440, ((Number) row.get("hard_limit")).intValue());
    assertEquals(true, row.get("is_preset"));
    assertEquals(true, row.get("is_active"));
    assertUlid(String.valueOf(row.get("id")));
  }

  private Map<String, Object> snapshotType(String code) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        """
        SELECT id, family_id, code, name, category, icon_key, metric_type, unit, pb_enabled,
               soft_limit, hard_limit, is_preset, is_active, version
        FROM activity_type WHERE code = ?
        """,
        code);
    return rows.isEmpty() ? Map.of() : rows.getFirst();
  }

  private List<Map<String, Object>> snapshotPresetPair() {
    return jdbc.queryForList(
        """
        SELECT id, code, name, version, is_active FROM activity_type
        WHERE code IN ('english_daily','reading') ORDER BY code
        """);
  }

  private List<Map<String, Object>> snapshotPlanItems(String planId) {
    return jdbc.queryForList(
        """
        SELECT id, business_date, activity_type_id, requirement_type, display_order, status
        FROM weekly_plan_item WHERE weekly_plan_id = ? ORDER BY business_date, display_order, id
        """,
        planId);
  }

  private void assertUlid(String id) {
    assertTrue(ULID.matcher(id).matches(), id);
    assertEquals(26, id.length());
  }

  private String typeId(String code) {
    return jdbc.queryForObject("SELECT id FROM activity_type WHERE code = ?", String.class, code);
  }

  private String familyId() {
    return jdbc.queryForObject("SELECT id FROM family", String.class);
  }

  private String childId() {
    return jdbc.queryForObject("SELECT id FROM child_profile", String.class);
  }

  private ApplicationArguments emptyArgs() {
    return new ApplicationArguments() {
      @Override public String[] getSourceArgs() { return new String[0]; }
      @Override public java.util.Set<String> getOptionNames() { return java.util.Set.of(); }
      @Override public boolean containsOption(String name) { return false; }
      @Override public List<String> getOptionValues(String name) { return null; }
      @Override public List<String> getNonOptionArgs() { return List.of(); }
    };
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
    String token = "er-device-" + UUID.randomUUID();
    String bindingId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO device_binding (id, family_id, device_id, token_digest, device_name, bound_at, last_seen_at)
        VALUES (?,?,?,?,?, now(), now())
        """,
        bindingId, familyId(), "er-" + UUID.randomUUID(), Hashes.sha256Hex(token), "iPad");
    return new Device(token, bindingId);
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token, String bindingId) {}
}
