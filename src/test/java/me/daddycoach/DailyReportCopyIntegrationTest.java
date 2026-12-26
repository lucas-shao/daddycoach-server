package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "daddycoach.features.learning.enabled=true")
class DailyReportCopyIntegrationTest {
  private static final String ORIGIN = "http://localhost";
  private static final String PASSPHRASE = "test-family-passphrase";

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
  void restDayReportDoesNotFabricatePracticeOrMathStuckPoints() throws Exception {
    Session dad = login();
    MvcResult report = mvc.perform(get("/api/v1/reports/2026-12-26").cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mathSummary.sessions").value(0))
        .andReturn();
    assertNoFabricatedCopy(report, true);
  }

  @Test
  void activeDayWithoutMathDoesNotFabricateMathStuckPoints() throws Exception {
    Session dad = login();
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    String pianoId = pianoId();
    savePlan(childId, today, pianoId);
    jdbc.update(
        """
        INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source)
        VALUES (?,?,?,?, now(), 25, '分钟', 'plan')
        """,
        Ulids.next(), childId, pianoId, java.sql.Date.valueOf(today));

    MvcResult report = mvc.perform(get("/api/v1/reports/" + today).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mathSummary.sessions").value(0))
        .andReturn();
    assertNoFabricatedCopy(report, false);
  }

  @Test
  void activeDayWithMathReflectsActualSessions() throws Exception {
    Session dad = login();
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    savePlan(childId, today, pianoId());
    jdbc.update(
        """
        INSERT INTO math_session (id, child_id, business_date, question_text)
        VALUES (?,?,?,?)
        """,
        Ulids.next(), childId, java.sql.Date.valueOf(today),
        "学校买了 6 盒彩笔，每盒有 24 支，平均分给 8 个小组。每个小组能分到多少支？");

    MvcResult report = mvc.perform(get("/api/v1/reports/" + today).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mathSummary.sessions").value(1))
        .andReturn();
    JsonNode data = mapper.readTree(report.getResponse().getContentAsString()).path("data");
    String summary = data.path("summary").asText();
    assertTrue(summary.contains("数学练习了1次"), summary);
    assertFalse(summary.contains("数学卡点"), summary);
  }

  private void assertNoFabricatedCopy(MvcResult report, boolean restDay) throws Exception {
    JsonNode data = mapper.readTree(report.getResponse().getContentAsString()).path("data");
    String blob = data.path("summary").asText() + " " + data.path("attentionItems").toString();
    if (restDay) {
      assertFalse(blob.contains("按计划完成了练习"), blob);
    }
    assertFalse(blob.contains("平均分"), blob);
    assertFalse(blob.contains("数学卡点"), blob);
  }

  private void savePlan(String childId, LocalDate today, String activityTypeId) {
    String familyId = jdbc.queryForObject("SELECT family_id FROM child_profile", String.class);
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    String planId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO weekly_plan (id, family_id, child_id, week_start, week_end, status)
        VALUES (?,?,?,?,?,'saved')
        """,
        planId, familyId, childId, java.sql.Date.valueOf(weekStart), java.sql.Date.valueOf(weekStart.plusDays(6)));
    jdbc.update(
        """
        INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, status)
        VALUES (?,?,?,?,?,'MANDATORY','pending')
        """,
        Ulids.next(), planId, childId, java.sql.Date.valueOf(today), activityTypeId);
  }

  private String pianoId() {
    return jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'piano'", String.class);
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

  private record Session(Cookie cookie, String csrf) {}
}
