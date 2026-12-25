package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.util.Map;
import java.util.UUID;
import me.daddycoach.common.Ulids;
import me.daddycoach.media.AudioFixture;
import me.daddycoach.media.MediaService;
import me.daddycoach.media.Mp4DurationParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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
class LegacyAudioMigrationIntegrationTest {
  private static final String ORIGIN = "http://localhost";
  private static final String PASSPHRASE = "test-family-passphrase";

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired MediaService mediaService;
  @Value("${daddycoach.media-dir}") String mediaDir;

  @BeforeEach
  void reset() {
    IntegrationTestCleanup.reset(jdbc);
  }

  @AfterEach
  void cleanupDevices() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
  }

  @Test
  void playbackTranscodesLegacyWebmAndIsIdempotent() throws Exception {
    assumeTrue(AudioFixture.ffmpegAvailable(), "ffmpeg is required for real transcoding");
    Session dad = login();
    String mediaId = insertLegacyAudio("audio/webm;codecs=opus", AudioFixture.webmOpus(1500), 0);

    mvc.perform(post("/api/v1/media/" + mediaId + "/playback")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mediaType").value("audio/mp4"))
        .andExpect(jsonPath("$.data.durationSec").isNumber());

    Map<String, Object> afterFirst = jdbc.queryForMap(
        "SELECT media_type, byte_size, duration_ms, storage_key, updated_at FROM media_asset WHERE id = ?", mediaId);
    assertEquals("audio/mp4", afterFirst.get("media_type"));
    assertTrue(((Number) afterFirst.get("duration_ms")).intValue() > 0);
    Path stored = Path.of(mediaDir).resolve(String.valueOf(afterFirst.get("storage_key")));
    byte[] storedBytes = Files.readAllBytes(stored);
    assertTrue(Mp4DurationParser.looksLikeMp4(storedBytes));
    assertEquals(storedBytes.length, ((Number) afterFirst.get("byte_size")).intValue());
    Timestamp firstUpdated = (Timestamp) afterFirst.get("updated_at");

    MvcResult playback = mvc.perform(post("/api/v1/media/" + mediaId + "/playback")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mediaType").value("audio/mp4"))
        .andReturn();
    Map<String, Object> afterSecond = jdbc.queryForMap(
        "SELECT media_type, byte_size, duration_ms, updated_at FROM media_asset WHERE id = ?", mediaId);
    assertEquals("audio/mp4", afterSecond.get("media_type"));
    assertEquals(afterFirst.get("byte_size"), afterSecond.get("byte_size"));
    assertEquals(afterFirst.get("duration_ms"), afterSecond.get("duration_ms"));
    assertEquals(firstUpdated, afterSecond.get("updated_at"));

    String url = mapper.readTree(playback.getResponse().getContentAsString()).path("data").path("url").asText();
    String ticket = url.substring(url.indexOf("ticket=") + 7);
    MvcResult content = mvc.perform(get("/api/v1/media/" + mediaId + "/content").param("ticket", ticket))
        .andExpect(status().isOk())
        .andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("audio/mp4")))
        .andReturn();
    assertTrue(Mp4DurationParser.looksLikeMp4(content.getResponse().getContentAsByteArray()));
  }

  @Test
  void startupBackfillConvertsLegacyOggRows() throws Exception {
    assumeTrue(AudioFixture.ffmpegAvailable(), "ffmpeg is required for real transcoding");
    String mediaId = insertLegacyAudio("audio/ogg", AudioFixture.oggOpus(1500), null);
    int converted = mediaService.backfillLegacyAudio();
    assertTrue(converted >= 1);
    Map<String, Object> row = jdbc.queryForMap(
        "SELECT media_type, byte_size, duration_ms, storage_key FROM media_asset WHERE id = ?", mediaId);
    assertEquals("audio/mp4", row.get("media_type"));
    assertTrue(((Number) row.get("duration_ms")).intValue() > 0);
    byte[] stored = Files.readAllBytes(Path.of(mediaDir).resolve(String.valueOf(row.get("storage_key"))));
    assertTrue(Mp4DurationParser.looksLikeMp4(stored));
    assertEquals(0, mediaService.backfillLegacyAudio());
  }

  private String insertLegacyAudio(String mediaType, byte[] bytes, Integer durationMs) throws Exception {
    String familyId = jdbc.queryForObject("SELECT family_id FROM child_profile", String.class);
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    String id = Ulids.next();
    String storageKey = familyId + "/" + id;
    Path dest = Path.of(mediaDir).resolve(storageKey);
    Files.createDirectories(dest.getParent());
    Files.write(dest, bytes);
    jdbc.update(
        """
        INSERT INTO media_asset (id, family_id, child_id, storage_key, media_type, byte_size, duration_ms, owner, purpose, status)
        VALUES (?,?,?,?,?,?,?,?,?,'ready')
        """,
        id, familyId, childId, storageKey, mediaType, bytes.length, durationMs, "dad", "DAD_NOTE_AUDIO");
    return id;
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
