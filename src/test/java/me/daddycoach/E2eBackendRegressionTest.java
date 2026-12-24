package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
class E2eBackendRegressionTest {
  private static final String ORIGIN = "http://localhost";
  private static final String PASSPHRASE = "test-family-passphrase";

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;

  @BeforeEach
  void reset() {
    jdbc.update("DELETE FROM audit_log");
    jdbc.update("DELETE FROM mastery_event");
    jdbc.update("DELETE FROM daily_challenge");
    jdbc.update("DELETE FROM math_attempt");
    jdbc.update("DELETE FROM math_variant_hint");
    jdbc.update("DELETE FROM math_practice_variant");
    jdbc.update("DELETE FROM math_session_turn");
    jdbc.update("UPDATE math_session SET replaced_by_session_id = NULL");
    jdbc.update("DELETE FROM math_session");
    jdbc.update("DELETE FROM mistake_entry");
    jdbc.update("DELETE FROM english_word_feedback");
    jdbc.update("DELETE FROM english_attempt");
    jdbc.update("DELETE FROM english_target");
    jdbc.update("DELETE FROM english_practice_session");
    jdbc.update("DELETE FROM daily_report");
    jdbc.update("UPDATE dad_note SET audio_media_id = NULL");
    jdbc.update("DELETE FROM media_asset");
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
  }

  @AfterEach
  void cleanupDevices() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
  }

  @Test
  void playbackReturnsRelativeUrlByDefault() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    String mediaId = uploadJpeg(device);

    MvcResult playback = mvc.perform(post("/api/v1/media/" + mediaId + "/playback")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode data = mapper.readTree(playback.getResponse().getContentAsString()).path("data");
    String url = data.path("url").asText();
    String audioUrl = data.path("audioUrl").asText();
    assertTrue(url.startsWith("/api/v1/media/" + mediaId + "/content?ticket="), url);
    assertEquals(url, audioUrl);
    assertFalse(url.startsWith("http://") || url.startsWith("https://"), url);
  }

  @Test
  void dadNoteAcceptsFfmpegWavWithListAndOddPadding() throws Exception {
    Session dad = login();
    LocalDate tomorrow = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1);
    byte[] wav = WavParserTest.pcmWav(1500, true, true);

    mvc.perform(multipart("/api/v1/dad-notes/" + tomorrow + "/audio")
            .file(new MockMultipartFile("file", "note.wav", "audio/wav", wav))
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.durationSec").value(1.5))
        .andExpect(jsonPath("$.data.mediaId").isNotEmpty());
  }

  @Test
  void corruptAndZeroDataWavAreRejected() throws Exception {
    Session dad = login();
    LocalDate tomorrow = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1);
    byte[] truncated = new byte[] {'R', 'I', 'F', 'F', 36, 0, 0, 0, 'W', 'A', 'V', 'E', 'f', 'm', 't', ' '};
    byte[] zeroData = WavParserTest.pcmWav(0, true, false);

    mvc.perform(multipart("/api/v1/dad-notes/" + tomorrow + "/audio")
            .file(new MockMultipartFile("file", "bad.wav", "audio/wav", truncated))
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.code").value("AUDIO_INVALID"));

    mvc.perform(multipart("/api/v1/dad-notes/" + tomorrow + "/audio")
            .file(new MockMultipartFile("file", "empty.wav", "audio/wav", zeroData))
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.code").value("AUDIO_INVALID"));
  }

  @Test
  void englishDetailUnwrapsJsonbAlignmentAndFocusWords() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    String englishId = Ulids.next();
    String targetId = Ulids.next();
    String attemptId = Ulids.next();
    jdbc.update(
        "INSERT INTO english_practice_session (id, child_id, business_date, source, confirmed_text, sentences) VALUES (?,?,?,?,?,?::jsonb)",
        englishId, childId, java.sql.Date.valueOf(today), "manual", "I usually get up at seven.",
        "[\"I usually get up at seven.\"]");
    jdbc.update(
        "INSERT INTO english_target (id, session_id, text, target_type, sentence_key, target_order) VALUES (?,?,?,?,?,1)",
        targetId, englishId, "I usually get up at seven.", "sentence", Hashes.sha256Hex("i usually get up at seven."));
    jdbc.update(
        """
        INSERT INTO english_attempt
          (id, target_id, child_id, business_date, duration_ms, recognized_text, alignment, validity, focus_words, feedback)
        VALUES (?,?,?,?,?,?,?::jsonb,'valid',?::jsonb,?)
        """,
        attemptId, targetId, childId, java.sql.Date.valueOf(today), 3200, "I usual get up at seven",
        "[{\"target\":\"usually\",\"recognized\":\"usual\",\"confidence\":null}]",
        "[\"usually\"]", "我们再听一遍 usually");

    MvcResult detail = mvc.perform(get("/api/v1/reports/" + today + "/english/" + englishId).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.attempts[0].alignment").isArray())
        .andExpect(jsonPath("$.data.attempts[0].alignment[0].target").value("usually"))
        .andExpect(jsonPath("$.data.attempts[0].focusWords").isArray())
        .andExpect(jsonPath("$.data.attempts[0].focusWords[0]").value("usually"))
        .andReturn();
    JsonNode attempt = mapper.readTree(detail.getResponse().getContentAsString()).path("data").path("attempts").get(0);
    assertNativeJson(attempt.path("alignment"));
    assertNativeJson(attempt.path("focusWords"));
    assertFalse(attempt.path("alignment").has("type"));
    assertFalse(attempt.path("alignment").has("value"));
    assertFalse(attempt.path("focusWords").has("type"));
    assertFalse(attempt.path("focusWords").has("value"));

    MvcResult session = mvc.perform(get("/api/v1/english/sessions/" + englishId)
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.targets[0].latestAttempt.alignment").isArray())
        .andExpect(jsonPath("$.data.targets[0].latestAttempt.focusWords").isArray())
        .andReturn();
    JsonNode latest = mapper.readTree(session.getResponse().getContentAsString())
        .path("data").path("targets").get(0).path("latestAttempt");
    assertNativeJson(latest.path("alignment"));
    assertNativeJson(latest.path("focusWords"));
    assertFalse(latest.path("alignment").has("type"));
    assertFalse(latest.path("focusWords").has("value"));
  }

  @Test
  void mathDetailIncludesVariantsArray() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    mvc.perform(post("/api/v1/math/sessions")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"questionText\":\"学校买了 6 盒彩笔，每盒有 24 支，平均分给 8 个小组。每个小组能分到多少支？\"}"))
        .andExpect(status().isOk());
    String sessionId = jdbc.queryForObject("SELECT id FROM math_session ORDER BY created_at DESC LIMIT 1", String.class);

    mvc.perform(get("/api/v1/reports/" + today + "/math/" + sessionId).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.variants").isArray())
        .andExpect(jsonPath("$.data.variants.length()").value(0));
    mvc.perform(get("/api/v1/math/sessions/" + sessionId).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.variants").isArray())
        .andExpect(jsonPath("$.data.variants.length()").value(0));

    jdbc.update("UPDATE math_session SET unlocked_at = now(), unlock_reason = 'independent_correct', stage = 'explain', status = 'COMPLETED' WHERE id = ?",
        sessionId);
    MvcResult created = mvc.perform(post("/api/v1/math/sessions/" + sessionId + "/variants")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].id").isNotEmpty())
        .andReturn();
    String variantId = mapper.readTree(created.getResponse().getContentAsString()).path("data").path("items").get(0).path("id").asText();

    mvc.perform(get("/api/v1/reports/" + today + "/math/" + sessionId).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.variants").isArray())
        .andExpect(jsonPath("$.data.variants[0].id").value(variantId))
        .andExpect(jsonPath("$.data.variants[0].question").isNotEmpty());
    mvc.perform(get("/api/v1/math/sessions/" + sessionId).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.variants[0].id").value(variantId));
  }

  private void assertNativeJson(JsonNode node) {
    assertTrue(node.isArray() || node.isObject(), String.valueOf(node));
    if (node.isObject()) {
      assertFalse(node.has("type") && node.has("value") && node.path("type").asText().equals("jsonb"));
    }
  }

  private String uploadJpeg(Device device) throws Exception {
    byte[] jpeg = new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 0x4A, 0x46, 0x49, 0x46, 0, 1, 1, 0, 0, 1, 0, 1, 0, 0, (byte) 0xFF, (byte) 0xD9};
    MvcResult uploaded = mvc.perform(multipart("/api/v1/media/uploads")
            .file(new MockMultipartFile("file", "photo.jpg", "image/jpeg", jpeg))
            .param("purpose", "DAD_PHOTO")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andReturn();
    return mapper.readTree(uploaded.getResponse().getContentAsString()).path("data").path("mediaId").asText();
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
            .header("X-Forwarded-For", "203.0.113." + (Math.abs(UUID.randomUUID().hashCode()) % 200 + 1))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"pairingCode\":\"" + code + "\",\"deviceId\":\"install-e2e-" + UUID.randomUUID()
                + "\",\"deviceName\":\"iPad\"}"))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode data = mapper.readTree(bound.getResponse().getContentAsString()).path("data");
    return new Device(data.path("deviceToken").asText(), data.path("deviceBindingId").asText());
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token, String bindingId) {}
}
