package me.daddycoach;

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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import me.daddycoach.media.WavParserTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
class HomeReasonEchoAndActivityPatchIntegrationTest {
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
  void homeEchoesTextOnlyIncompleteReason() throws Exception {
    Fixture fx = plannedPiano();
    JsonNode reason = submitReason(fx, "{\"businessDate\":\"" + fx.today + "\",\"targetType\":\"all_remaining\",\"transcript\":\"今天下课晚了\"}");
    JsonNode homeReason = homeReason(fx);
    assertPreservedReasonFields(homeReason, reason);
    assertEquals("今天下课晚了", homeReason.path("transcript").asText());
    assertTrue(homeReason.path("reasonTag").isNull());
    assertFalse(homeReason.path("hasVoice").asBoolean());
    assertTrue(homeReason.path("durationSec").isNull());
    assertFalse(homeReason.path("contentDeleted").asBoolean());
  }

  @Test
  void homeEchoesTagOnlyIncompleteReason() throws Exception {
    Fixture fx = plannedPiano();
    JsonNode reason = submitReason(fx, "{\"businessDate\":\"" + fx.today + "\",\"targetType\":\"all_remaining\",\"reasonTag\":\"tired\"}");
    JsonNode homeReason = homeReason(fx);
    assertPreservedReasonFields(homeReason, reason);
    assertTrue(homeReason.path("transcript").isNull());
    assertEquals("tired", homeReason.path("reasonTag").asText());
    assertFalse(homeReason.path("hasVoice").asBoolean());
    assertTrue(homeReason.path("durationSec").isNull());
    assertFalse(homeReason.path("contentDeleted").asBoolean());
  }

  @Test
  void homeEchoesVoiceIncompleteReason() throws Exception {
    Fixture fx = plannedPiano();
    String mediaId = uploadReasonVoice(fx.device, 5000);
    JsonNode reason = submitReason(fx,
        "{\"businessDate\":\"" + fx.today + "\",\"targetType\":\"all_remaining\",\"voiceMediaId\":\"" + mediaId + "\"}");
    JsonNode homeReason = homeReason(fx);
    assertPreservedReasonFields(homeReason, reason);
    assertTrue(homeReason.path("transcript").isNull());
    assertTrue(homeReason.path("reasonTag").isNull());
    assertTrue(homeReason.path("hasVoice").asBoolean());
    assertEquals(5, homeReason.path("durationSec").asInt());
    assertFalse(homeReason.path("contentDeleted").asBoolean());
  }

  @Test
  void homeEchoesTextAndTagIncompleteReason() throws Exception {
    Fixture fx = plannedPiano();
    JsonNode reason = submitReason(fx,
        "{\"businessDate\":\"" + fx.today + "\",\"targetType\":\"all_remaining\",\"reasonTag\":\"late_class\",\"transcript\":\"下课晚了\"}");
    JsonNode homeReason = homeReason(fx);
    assertPreservedReasonFields(homeReason, reason);
    assertEquals("下课晚了", homeReason.path("transcript").asText());
    assertEquals("late_class", homeReason.path("reasonTag").asText());
    assertFalse(homeReason.path("hasVoice").asBoolean());
    assertTrue(homeReason.path("durationSec").isNull());
    assertFalse(homeReason.path("contentDeleted").asBoolean());
  }

  @Test
  void homeHidesDeletedIncompleteReasonContent() throws Exception {
    Fixture fx = plannedPiano();
    String mediaId = uploadReasonVoice(fx.device, 5000);
    JsonNode reason = submitReason(fx,
        "{\"businessDate\":\"" + fx.today
            + "\",\"targetType\":\"all_remaining\",\"voiceMediaId\":\"" + mediaId
            + "\",\"reasonTag\":\"tired\",\"transcript\":\"有点累\"}");
    mvc.perform(delete("/api/v1/incomplete-reasons/" + reason.path("id").asText() + "/content")
            .cookie(fx.dad.cookie)
            .header("X-CSRF-Token", fx.dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk());

    JsonNode homeReason = homeReason(fx);
    assertPreservedReasonFields(homeReason, reason);
    assertTrue(homeReason.path("contentDeleted").asBoolean());
    assertTrue(homeReason.path("transcript").isNull());
    assertTrue(homeReason.path("reasonTag").isNull());
    assertFalse(homeReason.path("hasVoice").asBoolean());
    assertTrue(homeReason.path("durationSec").isNull());
  }

  @Test
  void homeNeverEchoesDeletedReasonFieldsEvenIfDatabaseStillHasThem() throws Exception {
    Fixture fx = plannedPiano();
    JsonNode reason = submitReason(fx,
        "{\"businessDate\":\"" + fx.today + "\",\"targetType\":\"all_remaining\",\"reasonTag\":\"tired\",\"transcript\":\"有点累\"}");
    jdbc.update(
        """
        UPDATE incomplete_reason
        SET content_deleted = true, content_deleted_at = now(), transcript = '有点累', reason_tag = 'tired'
        WHERE id = ?
        """,
        reason.path("id").asText());

    JsonNode homeReason = homeReason(fx);
    assertTrue(homeReason.path("contentDeleted").asBoolean());
    assertTrue(homeReason.path("transcript").isNull());
    assertTrue(homeReason.path("reasonTag").isNull());
    assertFalse(homeReason.path("hasVoice").asBoolean());
    assertTrue(homeReason.path("durationSec").isNull());
  }

  @Test
  void patchFirstBaselineHigherStaysNormalWithoutBreakthrough() throws Exception {
    Device device = bindDirect();
    String ropeId = typeId("rope");
    JsonNode created = createRecord(device, ropeId, 80);
    String recordId = created.path("record").path("id").asText();
    int version = created.path("record").path("version").asInt();

    mvc.perform(patch("/api/v1/activity-records/" + recordId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"value\":90}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.record.value").value(90))
        .andExpect(jsonPath("$.data.record.isBreakthrough").value(false))
        .andExpect(jsonPath("$.data.pbOutcome").value("normal"))
        .andExpect(jsonPath("$.data.breakthroughEvent").doesNotExist())
        .andExpect(jsonPath("$.data.celebration").doesNotExist())
        .andExpect(jsonPath("$.data.personalBest.bestValue").value(90))
        .andExpect(jsonPath("$.data.personalBest.recordId").value(recordId));
  }

  @Test
  void patchLaterRecordHigherBeatsPersonalBest() throws Exception {
    Device device = bindDirect();
    String ropeId = typeId("rope");
    createRecord(device, ropeId, 80);
    JsonNode second = createRecord(device, ropeId, 70);
    String recordId = second.path("record").path("id").asText();
    int version = second.path("record").path("version").asInt();

    MvcResult patched = mvc.perform(patch("/api/v1/activity-records/" + recordId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"value\":95}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.record.isBreakthrough").value(true))
        .andExpect(jsonPath("$.data.pbOutcome").value("breakthrough"))
        .andExpect(jsonPath("$.data.breakthroughEvent.previousValue").value(80))
        .andExpect(jsonPath("$.data.breakthroughEvent.newValue").value(95))
        .andExpect(jsonPath("$.data.breakthroughEvent.delta").value(15))
        .andExpect(jsonPath("$.data.breakthroughEvent.id").isNotEmpty())
        .andExpect(jsonPath("$.data.celebration").doesNotExist())
        .andExpect(jsonPath("$.data.personalBest.bestValue").value(95))
        .andExpect(jsonPath("$.data.personalBest.recordId").value(recordId))
        .andReturn();
    String eventId = mapper.readTree(patched.getResponse().getContentAsString())
        .path("data").path("breakthroughEvent").path("id").asText();
    assertEquals(eventId, jdbc.queryForObject(
        "SELECT id FROM personal_best_event WHERE record_id = ? AND valid = true", String.class, recordId));
  }

  @Test
  void patchPersonalBestLowerRollsBackToRemainingMax() throws Exception {
    Device device = bindDirect();
    String ropeId = typeId("rope");
    JsonNode first = createRecord(device, ropeId, 80);
    JsonNode second = createRecord(device, ropeId, 90);
    String pbRecordId = second.path("record").path("id").asText();
    int version = second.path("record").path("version").asInt();

    mvc.perform(patch("/api/v1/activity-records/" + pbRecordId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"value\":70}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.record.value").value(70))
        .andExpect(jsonPath("$.data.record.isBreakthrough").value(false))
        .andExpect(jsonPath("$.data.pbOutcome").value("normal"))
        .andExpect(jsonPath("$.data.breakthroughEvent").doesNotExist())
        .andExpect(jsonPath("$.data.celebration").doesNotExist())
        .andExpect(jsonPath("$.data.personalBest.bestValue").value(80))
        .andExpect(jsonPath("$.data.personalBest.recordId").value(first.path("record").path("id").asText()));
    assertEquals(Boolean.FALSE, jdbc.queryForObject(
        "SELECT is_breakthrough FROM activity_record WHERE id = ?", Boolean.class, pbRecordId));
    assertEquals(80, jdbc.queryForObject(
        "SELECT best_value FROM personal_best WHERE activity_type_id = ?", Integer.class, ropeId));
  }

  @Test
  void patchWithStaleOrMissingVersionConflictsAndLeavesDatabaseUnchanged() throws Exception {
    Device device = bindDirect();
    String ropeId = typeId("rope");
    JsonNode created = createRecord(device, ropeId, 80);
    String recordId = created.path("record").path("id").asText();
    Map<String, Object> before = jdbc.queryForMap("SELECT value, version, updated_at FROM activity_record WHERE id = ?", recordId);

    mvc.perform(patch("/api/v1/activity-records/" + recordId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":0,\"value\":99}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

    mvc.perform(patch("/api/v1/activity-records/" + recordId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"value\":99}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

    Map<String, Object> after = jdbc.queryForMap("SELECT value, version, updated_at FROM activity_record WHERE id = ?", recordId);
    assertEquals(before.get("value"), after.get("value"));
    assertEquals(before.get("version"), after.get("version"));
    assertEquals(before.get("updated_at"), after.get("updated_at"));
    assertEquals(80, jdbc.queryForObject("SELECT best_value FROM personal_best WHERE activity_type_id = ?", Integer.class, ropeId));
  }

  @Test
  void patchTimeUnconfirmedRecordUpdatesValueAndKeepsTimeInvariants() throws Exception {
    Device device = bindDirect();
    LocalDate today = LocalDate.now(SHANGHAI);
    String ropeId = typeId("rope");
    saveTodayPlan(device, today, ropeId);
    JsonNode created = createRecord(device, ropeId, 80);
    String recordId = created.path("record").path("id").asText();
    Map<String, Object> stored = jdbc.queryForMap(
        "SELECT business_date, completed_at, version FROM activity_record WHERE id = ?", recordId);
    jdbc.update("UPDATE activity_record SET time_unconfirmed = true WHERE id = ?", recordId);

    mvc.perform(patch("/api/v1/activity-records/" + recordId)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + ((Number) stored.get("version")).intValue() + ",\"value\":85}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.record.value").value(85))
        .andExpect(jsonPath("$.data.record.businessDate").value(today.toString()))
        .andExpect(jsonPath("$.data.pbOutcome").value("normal"))
        .andExpect(jsonPath("$.data.breakthroughEvent").doesNotExist())
        .andExpect(jsonPath("$.data.celebration").doesNotExist())
        .andExpect(jsonPath("$.data.personalBest.bestValue").value(85))
        .andExpect(jsonPath("$.data.checkIn.status").value("pending"))
        .andExpect(jsonPath("$.data.checkIn.completedCount").value(0));

    Map<String, Object> after = jdbc.queryForMap(
        "SELECT value, version, business_date, completed_at, time_unconfirmed FROM activity_record WHERE id = ?",
        recordId);
    assertEquals(85, ((Number) after.get("value")).intValue());
    assertEquals(((Number) stored.get("version")).intValue() + 1, ((Number) after.get("version")).intValue());
    assertEquals(stored.get("business_date").toString(), after.get("business_date").toString());
    assertEquals(((Timestamp) stored.get("completed_at")).toInstant(), ((Timestamp) after.get("completed_at")).toInstant());
    assertEquals(Boolean.TRUE, after.get("time_unconfirmed"));
    assertEquals(85, jdbc.queryForObject(
        "SELECT best_value FROM personal_best WHERE activity_type_id = ?", Integer.class, ropeId));
  }

  @Test
  void patchPbDisabledTypeStaysNotApplicable() throws Exception {
    Device device = bindDirect();
    String ropeId = typeId("rope");
    jdbc.update("UPDATE activity_type SET pb_enabled = false WHERE id = ?", ropeId);
    try {
      JsonNode created = createRecord(device, ropeId, 80);
      String recordId = created.path("record").path("id").asText();
      int version = created.path("record").path("version").asInt();
      mvc.perform(patch("/api/v1/activity-records/" + recordId)
              .header("Authorization", "Bearer " + device.token)
              .header("Idempotency-Key", UUID.randomUUID().toString())
              .contentType(MediaType.APPLICATION_JSON)
              .content("{\"version\":" + version + ",\"value\":90}"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.data.pbOutcome").value("not_applicable"))
          .andExpect(jsonPath("$.data.breakthroughEvent").doesNotExist())
          .andExpect(jsonPath("$.data.personalBest").doesNotExist());
    } finally {
      jdbc.update("UPDATE activity_type SET pb_enabled = true WHERE id = ?", ropeId);
    }
  }

  private Fixture plannedPiano() throws Exception {
    Session dad = login();
    Device device = bindDirect();
    LocalDate today = LocalDate.now(SHANGHAI);
    String pianoId = typeId("piano");
    saveTodayPlan(device, today, pianoId);
    return new Fixture(dad, device, today);
  }

  private void saveTodayPlan(Device device, LocalDate today, String typeId) throws Exception {
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    int weekVersion = mapper.readTree(mvc.perform(get("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token))
        .andReturn().getResponse().getContentAsString()).path("data").path("version").asInt();
    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + weekVersion + ",\"days\":[{\"businessDate\":\"" + today
                + "\",\"items\":[{\"activityTypeId\":\"" + typeId + "\",\"requirementType\":\"MANDATORY\"}]}]}"))
        .andExpect(status().isOk());
  }

  private JsonNode submitReason(Fixture fx, String body) throws Exception {
    MvcResult result = mvc.perform(post("/api/v1/incomplete-reasons")
            .header("Authorization", "Bearer " + fx.device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(body))
        .andExpect(status().isOk())
        .andReturn();
    return mapper.readTree(result.getResponse().getContentAsString()).path("data").path("reason");
  }

  private JsonNode homeReason(Fixture fx) throws Exception {
    MvcResult home = mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + fx.device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.incompleteReasons.length()").value(1))
        .andReturn();
    return mapper.readTree(home.getResponse().getContentAsString()).path("data").path("incompleteReasons").get(0);
  }

  private void assertPreservedReasonFields(JsonNode homeReason, JsonNode submitted) {
    assertEquals(submitted.path("id").asText(), homeReason.path("id").asText());
    assertEquals(submitted.path("status").asText(), homeReason.path("status").asText());
    assertEquals(submitted.path("version").asInt(), homeReason.path("version").asInt());
    assertTrue(homeReason.path("targetItemIds").isArray());
    assertEquals(submitted.path("targetItemIds"), homeReason.path("targetItemIds"));
  }

  private String uploadReasonVoice(Device device, int durationMs) throws Exception {
    byte[] wav = WavParserTest.pcmWav(durationMs, false, false);
    MvcResult uploaded = mvc.perform(multipart("/api/v1/incomplete-reasons/voices")
            .file(new MockMultipartFile("file", "reason.wav", "audio/wav", wav))
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mediaId").isNotEmpty())
        .andReturn();
    return mapper.readTree(uploaded.getResponse().getContentAsString()).path("data").path("mediaId").asText();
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
    String token = "home-patch-" + UUID.randomUUID();
    String bindingId = me.daddycoach.common.Ulids.next();
    jdbc.update(
        """
        INSERT INTO device_binding (id, family_id, device_id, token_digest, device_name, bound_at, last_seen_at)
        VALUES (?,?,?,?,?, now(), now())
        """,
        bindingId, jdbc.queryForObject("SELECT id FROM family", String.class), "install-home-patch-" + UUID.randomUUID(),
        me.daddycoach.common.Hashes.sha256Hex(token), "iPad");
    return new Device(token, bindingId);
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token, String bindingId) {}
  private record Fixture(Session dad, Device device, LocalDate today) {}
}
