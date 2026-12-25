package me.daddycoach;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ActivityRecordsQueryIntegrationTest {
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
  void thirtyDayHistoryWorksWithoutFiltersAndWhenEmpty() throws Exception {
    Session dad = login();
    mvc.perform(get("/api/v1/activity-records").cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items", hasSize(0)));

    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    String ropeId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'rope'", String.class);
    String pianoId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'piano'", String.class);
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    insertRecord(childId, ropeId, today, 86, "个");
    insertRecord(childId, ropeId, today, 120, "个");
    insertRecord(childId, pianoId, today, 25, "分钟");

    mvc.perform(get("/api/v1/activity-records").cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items", hasSize(3)));

    mvc.perform(get("/api/v1/activity-records")
            .param("activityTypeId", ropeId)
            .param("from", today.minusDays(30).toString())
            .param("to", today.toString())
            .cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items", hasSize(2)))
        .andExpect(jsonPath("$.data.items[0].activityTypeId").value(ropeId));
  }

  private void insertRecord(String childId, String typeId, LocalDate date, int value, String unit) {
    jdbc.update(
        """
        INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source)
        VALUES (?,?,?,?, now(), ?, ?, 'extra')
        """,
        Ulids.next(), childId, typeId, java.sql.Date.valueOf(date), value, unit);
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
