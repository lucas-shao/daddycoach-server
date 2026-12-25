package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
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
import me.daddycoach.common.Ulids;
import me.daddycoach.media.AudioFixture;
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
class DadNoteTodayIntegrationTest {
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
  void creatingTodayNoteSucceedsAndHomeShowsItImmediately() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));

    mvc.perform(put("/api/v1/dad-notes/" + today)
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":0,\"content\":\"今天也要加油。\",\"transcribe\":false}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.note.content").value("今天也要加油。"))
        .andExpect(jsonPath("$.data.note.targetDate").value(today.toString()));

    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.dadNote.content").value("今天也要加油。"))
        .andExpect(jsonPath("$.data.dadNote.targetDate").value(today.toString()));
  }

  @Test
  void publishingTodayReplacesSeededNoteAndHomeReturnsLatest() throws Exception {
    assumeTrue(AudioFixture.ffmpegAvailable(), "ffmpeg is required for webm transcoding");
    Session dad = login();
    Device device = bind(dad);
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    jdbc.update(
        """
        INSERT INTO dad_note (id, child_id, target_date, content_type, content, transcribe, transcript_status)
        VALUES (?,?,?,'TEXT','今天也按自己的节奏来，爸爸为你加油。', false, 'none')
        """,
        Ulids.next(), childId, java.sql.Date.valueOf(today));

    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.dadNote.content").value("今天也按自己的节奏来，爸爸为你加油。"));

    MvcResult uploaded = mvc.perform(multipart("/api/v1/dad-notes/" + today + "/audio")
            .file(new MockMultipartFile("file", "today.webm", "audio/webm;codecs=opus", AudioFixture.webmOpus(1500)))
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mediaType").value("audio/mp4"))
        .andReturn();
    String audioKey = mapper.readTree(uploaded.getResponse().getContentAsString()).path("data").path("audioKey").asText();

    mvc.perform(put("/api/v1/dad-notes/" + today)
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":0,\"content\":\"最新的今日留言\",\"audioKey\":\"" + audioKey + "\",\"transcribe\":false}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.note.content").value("最新的今日留言"))
        .andExpect(jsonPath("$.data.note.hasAudio").value(true));

    MvcResult home = mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.dadNote.content").value("最新的今日留言"))
        .andExpect(jsonPath("$.data.dadNote.hasAudio").value(true))
        .andExpect(jsonPath("$.data.dadNote.audioMediaId").value(audioKey))
        .andReturn();
    JsonNode note = mapper.readTree(home.getResponse().getContentAsString()).path("data").path("dadNote");
    assertEquals(audioKey, note.path("audioMediaId").asText());
    String mediaType = jdbc.queryForObject("SELECT media_type FROM media_asset WHERE id = ?", String.class, audioKey);
    assertEquals("audio/mp4", mediaType);

    Integer active = jdbc.queryForObject(
        "SELECT COUNT(*) FROM dad_note WHERE target_date = ? AND revoked_at IS NULL",
        Integer.class, java.sql.Date.valueOf(today));
    assertEquals(1, active);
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
            .content("{\"pairingCode\":\"" + code + "\",\"deviceId\":\"install-today-" + UUID.randomUUID()
                + "\",\"deviceName\":\"iPad\"}"))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode data = mapper.readTree(bound.getResponse().getContentAsString()).path("data");
    return new Device(data.path("deviceToken").asText());
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token) {}
}
