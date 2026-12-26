package me.daddycoach;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import me.daddycoach.reason.IncompleteReasonService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ApiIntegrationTest {
  private static final String ORIGIN = "http://localhost";
  private static final String PASSPHRASE = "test-family-passphrase";

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;

  @org.junit.jupiter.api.BeforeEach
  void resetBusinessData() {
    IntegrationTestCleanup.reset(jdbc);
  }

  @AfterEach
  void cleanupDevices() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
    jdbc.update("UPDATE child_profile SET nickname = '小朋友'");
  }

  @Test
  void healthAndFlywayOnPostgres() throws Exception {
    Integer tables = jdbc.queryForObject(
        "SELECT COUNT(*) FROM information_schema.tables WHERE table_name = 'dad_note'", Integer.class);
    assertEquals(1, tables);
    Integer notesIndex = jdbc.queryForObject(
        "SELECT COUNT(*) FROM pg_indexes WHERE indexname = 'ux_dad_note_active'", Integer.class);
    assertEquals(1, notesIndex);
    mvc.perform(get("/api/v1/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.status").value("UP"))
        .andExpect(jsonPath("$.data.db").value("UP"))
        .andExpect(header().exists("X-Request-Id"));
    Integer greetings = jdbc.queryForObject("SELECT COUNT(*) FROM greeting_fallback_bank", Integer.class);
    assertTrue(greetings != null && greetings >= 30);
    Integer ordinaryPresets = jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM activity_type
        WHERE is_preset = true AND is_active = true
          AND code IN ('piano','dance','rope','juggling','english_daily','reading')
        """,
        Integer.class);
    assertEquals(6, ordinaryPresets);
    Integer englishDaily = jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_type WHERE code = 'english_daily' AND name = '英语' AND category = 'interest'",
        Integer.class);
    Integer reading = jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_type WHERE code = 'reading' AND name = '阅读' AND category = 'interest'",
        Integer.class);
    assertEquals(1, englishDaily);
    assertEquals(1, reading);
  }

  @Test
  void h5CookieCsrfAndSession() throws Exception {
    Session session = login();
    MvcResult sessionRes = mvc.perform(get("/api/v1/auth/session").cookie(session.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.serverBusinessDate").isNotEmpty())
        .andExpect(jsonPath("$.data.tomorrow").isNotEmpty())
        .andExpect(jsonPath("$.data.csrfToken").isNotEmpty())
        .andReturn();
    String csrf = mapper.readTree(sessionRes.getResponse().getContentAsString()).path("data").path("csrfToken").asText();

    mvc.perform(post("/api/v1/auth/logout")
            .cookie(session.cookie)
            .header("X-CSRF-Token", "wrong-token")
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

    mvc.perform(put("/api/v1/family/privacy-confirmation")
            .cookie(session.cookie)
            .header("X-CSRF-Token", csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"confirmed\":true}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.privacyConfirmedAt").isNotEmpty());
  }

  @Test
  void pairingBearerAndFamilySettings() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    mvc.perform(get("/api/v1/family/bootstrap").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.child.nickname").value("小朋友"))
        .andExpect(jsonPath("$.data.features.whisperDeployed").value(false));

    mvc.perform(get("/api/v1/devices").cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].id").value(device.bindingId));

    mvc.perform(patch("/api/v1/family/settings")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":1,\"nickname\":\"小树\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("PARENT_VERIFICATION_REQUIRED"));

    MvcResult pv = mvc.perform(post("/api/v1/family/parent-verification")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"passphrase\":\"" + PASSPHRASE + "\"}"))
        .andExpect(status().isOk())
        .andReturn();
    String token = mapper.readTree(pv.getResponse().getContentAsString()).path("data").path("parentVerificationToken").asText();
    int version = mapper.readTree(mvc.perform(get("/api/v1/family/bootstrap").header("Authorization", "Bearer " + device.token))
        .andReturn().getResponse().getContentAsString()).path("data").path("family").path("settingsVersion").asInt();

    mvc.perform(patch("/api/v1/family/settings")
            .header("Authorization", "Bearer " + device.token)
            .header("X-Parent-Verification", token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"nickname\":\"小树\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.child.nickname").value("小树"));

    mvc.perform(get("/api/v1/family/bootstrap").cookie(dad.cookie))
        .andExpect(status().isForbidden());
  }

  @Test
  void planCheckInRecordPbReasonAndDadNote() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    String ropeId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'rope'", String.class);
    String pianoId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'piano'", String.class);

    mvc.perform(get("/api/v1/activity-types").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.code=='math')]").isEmpty())
        .andExpect(jsonPath("$.data.items[?(@.code=='english')]").isEmpty())
        .andExpect(jsonPath("$.data.items[?(@.code=='piano')]").isNotEmpty())
        .andExpect(jsonPath("$.data.items[?(@.code=='rope')]").isNotEmpty())
        .andExpect(jsonPath("$.data.items[?(@.code=='english_daily')]").isNotEmpty())
        .andExpect(jsonPath("$.data.items[?(@.code=='reading')]").isNotEmpty());

    int weekVersion = mapper.readTree(mvc.perform(get("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token))
        .andReturn().getResponse().getContentAsString()).path("data").path("version").asInt();
    String saveBody = """
        {"version":%d,"days":[{"businessDate":"%s","items":[
          {"activityTypeId":"%s","requirementType":"MANDATORY"},
          {"activityTypeId":"%s","requirementType":"OPTIONAL_POOL"}
        ]}]}
        """.formatted(weekVersion, today, pianoId, ropeId);
    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(saveBody))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("saved"))
        .andExpect(jsonPath("$.data.optionalAssignment").value((Object) null))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + today + "')].mandatoryCount")
            .value(org.hamcrest.Matchers.hasItem(2)))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + today + "')].poolCount")
            .value(org.hamcrest.Matchers.hasItem(0)))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + today + "')].expectedDrawCount")
            .value(org.hamcrest.Matchers.hasItem(0)));

    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.plan.state").value("planned"))
        .andExpect(jsonPath("$.data.plan.items.length()").value(2))
        .andExpect(jsonPath("$.data.plan.mandatory.length()").value(2))
        .andExpect(jsonPath("$.data.plan.optional.length()").value(0))
        .andExpect(jsonPath("$.data.optionalAssignment").value((Object) null))
        .andExpect(jsonPath("$.data.checkIn.plannedCount").value(2))
        .andExpect(jsonPath("$.data.greeting.source").value("FALLBACK_BANK"));

    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + pianoId + "\",\"value\":25}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.pbOutcome").value("baseline"));

    MvcResult rope = mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + ropeId + "\",\"value\":80}"))
        .andExpect(status().isOk())
        .andReturn();
    assertEquals("baseline", mapper.readTree(rope.getResponse().getContentAsString()).path("data").path("pbOutcome").asText());

    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + ropeId + "\",\"value\":90}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.pbOutcome").value("breakthrough"));

    mvc.perform(get("/api/v1/personal-bests").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items").isArray());

    mvc.perform(get("/api/v1/check-ins?month=" + today.toString().substring(0, 7))
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk());

    MvcResult reason = mvc.perform(post("/api/v1/incomplete-reasons")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"businessDate\":\"" + today + "\",\"targetType\":\"all_remaining\",\"reasonTag\":\"tired\"}"))
        .andReturn();
    if (reason.getResponse().getStatus() == 200) {
      assertEquals(IncompleteReasonService.SUCCESS_MESSAGE,
          mapper.readTree(reason.getResponse().getContentAsString()).path("data").path("successMessage").asText());
    }

    LocalDate tomorrow = today.plusDays(1);
    jdbc.update("UPDATE dad_note SET revoked_at = now() WHERE target_date = ?", java.sql.Date.valueOf(tomorrow));
    mvc.perform(put("/api/v1/dad-notes/" + tomorrow)
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":0,\"content\":\"爸爸看到你今天很努力。\",\"transcribe\":false}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.note.transcriptAvailable").value(false))
        .andExpect(jsonPath("$.data.note.contentType").value("TEXT"));

    mvc.perform(put("/api/v1/dad-notes/" + tomorrow)
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":0,\"content\":\"第二条不该覆盖\",\"transcribe\":false}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

    mvc.perform(get("/api/v1/dad-notes/" + tomorrow).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.note").doesNotExist());
  }

  @Test
  void weeklyPlanAcceptsOmittedTypeAndRejectsUnknownType() throws Exception {
    login();
    Device device = bindDirect();
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    String pianoId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'piano'", String.class);
    String ropeId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'rope'", String.class);

    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":0,\"days\":[{\"businessDate\":\"" + today
                + "\",\"items\":[{\"activityTypeId\":\"" + pianoId + "\"},{\"activityTypeId\":\"" + ropeId
                + "\",\"requirementType\":\"OPTIONAL_POOL\"}]}]}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + today + "')].items[*].requirementType")
            .value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("MANDATORY"))));
    assertEquals(2, jdbc.queryForObject(
        "SELECT COUNT(*) FROM weekly_plan_item WHERE business_date = ? AND requirement_type = 'MANDATORY' AND status = 'pending'",
        Integer.class, java.sql.Date.valueOf(today)));

    int version = mapper.readTree(mvc.perform(get("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token))
        .andReturn().getResponse().getContentAsString()).path("data").path("version").asInt();
    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"days\":[{\"businessDate\":\"" + today
                + "\",\"items\":[{\"activityTypeId\":\"" + pianoId + "\",\"requirementType\":\"CHOICE\"}]}]}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertEquals(version, mapper.readTree(mvc.perform(get("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token))
        .andReturn().getResponse().getContentAsString()).path("data").path("version").asInt());
  }

  @Test
  void mediaSignedPlaybackAndRevocation() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    byte[] jpeg = jpegBytes();
    MvcResult uploaded = mvc.perform(multipart("/api/v1/media/uploads")
            .file(new MockMultipartFile("file", "photo.jpg", "image/jpeg", jpeg))
            .param("purpose", "DAD_PHOTO")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mediaType").value("image/jpeg"))
        .andReturn();
    String mediaId = mapper.readTree(uploaded.getResponse().getContentAsString()).path("data").path("mediaId").asText();

    MvcResult playback = mvc.perform(post("/api/v1/media/" + mediaId + "/playback")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.url").value(containsString("/content?ticket=")))
        .andReturn();
    String url = mapper.readTree(playback.getResponse().getContentAsString()).path("data").path("url").asText();
    String ticket = url.substring(url.indexOf("ticket=") + 7);

    mvc.perform(get("/api/v1/media/" + mediaId + "/content").param("ticket", ticket).header("Range", "bytes=0-3"))
        .andExpect(status().isPartialContent());

    mvc.perform(delete("/api/v1/media/" + mediaId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk());

    mvc.perform(get("/api/v1/media/" + mediaId + "/content").param("ticket", ticket))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("MEDIA_NOT_ACCESSIBLE"));
  }

  @Test
  void revokedDeviceIsRejected() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    mvc.perform(delete("/api/v1/devices/" + device.bindingId)
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/family/bootstrap").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("DEVICE_REVOKED"));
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
    String rotated = mapper.readTree(login.getResponse().getContentAsString()).path("data").path("csrfToken").asText();
    MvcResult sess = mvc.perform(get("/api/v1/auth/session").cookie(session)).andExpect(status().isOk()).andReturn();
    String latest = mapper.readTree(sess.getResponse().getContentAsString()).path("data").path("csrfToken").asText();
    return new Session(session, latest);
  }

  private Device bindDirect() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
    String token = "api-flat-" + UUID.randomUUID();
    String bindingId = me.daddycoach.common.Ulids.next();
    jdbc.update(
        """
        INSERT INTO device_binding (id, family_id, device_id, token_digest, device_name, bound_at, last_seen_at)
        VALUES (?,?,?,?,?, now(), now())
        """,
        bindingId, jdbc.queryForObject("SELECT id FROM family", String.class), "install-flat-" + UUID.randomUUID(),
        me.daddycoach.common.Hashes.sha256Hex(token), "iPad");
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
            .content("{\"pairingCode\":\"" + code + "\",\"deviceId\":\"install-1\",\"deviceName\":\"iPad\"}"))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode data = mapper.readTree(bound.getResponse().getContentAsString()).path("data");
    return new Device(data.path("deviceToken").asText(), data.path("deviceBindingId").asText());
  }

  private byte[] jpegBytes() {
    return new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 0x4A, 0x46, 0x49, 0x46, 0, 1, 1, 0, 0, 1, 0, 1, 0, 0, (byte) 0xFF, (byte) 0xD9};
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token, String bindingId) {}
}
