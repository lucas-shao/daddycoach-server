package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import me.daddycoach.media.AudioFixture;
import me.daddycoach.media.Mp4DurationParser;
import me.daddycoach.media.WavParserTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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
class AudioTranscodeIntegrationTest {
  private static final String ORIGIN = "http://localhost";
  private static final String PASSPHRASE = "test-family-passphrase";

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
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
  void webmUploadIsTranscodedToMp4AndServedWithPlaybackHeaders() throws Exception {
    assumeTrue(AudioFixture.ffmpegAvailable(), "ffmpeg is required for real transcoding");
    Session dad = login();
    byte[] webm = AudioFixture.webmOpus(1500);
    MvcResult uploaded = mvc.perform(multipart("/api/v1/media/uploads")
            .file(new MockMultipartFile("file", "note.webm", "audio/webm;codecs=opus", webm))
            .param("purpose", "DAD_NOTE_AUDIO")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mediaType").value("audio/mp4"))
        .andExpect(jsonPath("$.data.durationSec").isNumber())
        .andReturn();
    JsonNode data = mapper.readTree(uploaded.getResponse().getContentAsString()).path("data");
    String mediaId = data.path("mediaId").asText();
    assertTrue(data.path("durationSec").asDouble() > 0);

    Map<String, Object> row = jdbc.queryForMap("SELECT media_type, byte_size, duration_ms, storage_key FROM media_asset WHERE id = ?", mediaId);
    assertEquals("audio/mp4", row.get("media_type"));
    int durationMs = ((Number) row.get("duration_ms")).intValue();
    assertTrue(durationMs > 0);
    Path stored = Path.of(mediaDir).resolve(String.valueOf(row.get("storage_key")));
    byte[] storedBytes = Files.readAllBytes(stored);
    assertTrue(Mp4DurationParser.looksLikeMp4(storedBytes));
    assertEquals(storedBytes.length, ((Number) row.get("byte_size")).intValue());

    MvcResult playback = mvc.perform(post("/api/v1/media/" + mediaId + "/playback")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mediaType").value("audio/mp4"))
        .andReturn();
    String url = mapper.readTree(playback.getResponse().getContentAsString()).path("data").path("url").asText();
    String ticket = url.substring(url.indexOf("ticket=") + 7);

    MvcResult content = mvc.perform(get("/api/v1/media/" + mediaId + "/content").param("ticket", ticket))
        .andExpect(status().isOk())
        .andExpect(header().string("Accept-Ranges", "bytes"))
        .andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("audio/mp4")))
        .andReturn();
    byte[] body = content.getResponse().getContentAsByteArray();
    assertTrue(Mp4DurationParser.looksLikeMp4(body));

    mvc.perform(get("/api/v1/media/" + mediaId + "/content").param("ticket", ticket).header("Range", "bytes=0-7"))
        .andExpect(status().isPartialContent())
        .andExpect(header().string("Accept-Ranges", "bytes"))
        .andExpect(header().string("Content-Range", org.hamcrest.Matchers.startsWith("bytes 0-7/")));
  }

  @Test
  void dadNoteAudioEndpointTranscodesOgg() throws Exception {
    assumeTrue(AudioFixture.ffmpegAvailable(), "ffmpeg is required for real transcoding");
    Session dad = login();
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    byte[] ogg = AudioFixture.oggOpus(1500);
    mvc.perform(multipart("/api/v1/dad-notes/" + today + "/audio")
            .file(new MockMultipartFile("file", "note.ogg", "audio/ogg;codecs=opus", ogg))
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mediaType").value("audio/mp4"))
        .andExpect(jsonPath("$.data.durationSec").isNumber());
  }

  @Test
  void nativeIosFormatsAreAcceptedWithoutTranscoding() throws Exception {
    assumeTrue(AudioFixture.ffmpegAvailable(), "ffmpeg is required to generate native fixtures");
    Session dad = login();
    assertNativeAccepted(dad, "clip.m4a", "audio/m4a", AudioFixture.m4a(1500), "audio/mp4");
    assertNativeAccepted(dad, "clip.wav", "audio/wav", WavParserTest.pcmWav(1500, false, false), "audio/wav");
    assertNativeAccepted(dad, "clip.mp3", "audio/mpeg", AudioFixture.mp3(1500), "audio/mpeg");
    assertNativeAccepted(dad, "clip.aac", "audio/aac", AudioFixture.aac(1500), "audio/aac");
    assertNativeAccepted(dad, "clip.mp4", "audio/mp4;codecs=mp4a.40.2", AudioFixture.m4a(1500), "audio/mp4");
  }

  @Test
  void corruptWebmIsRejectedAsAudioInvalid() throws Exception {
    assumeTrue(AudioFixture.ffmpegAvailable(), "ffmpeg is required to reject corrupt WebM via transcoding");
    Session dad = login();
    LocalDate tomorrow = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1);
    mvc.perform(multipart("/api/v1/dad-notes/" + tomorrow + "/audio")
            .file(new MockMultipartFile("file", "bad.webm", "audio/webm;codecs=opus", AudioFixture.silentOrZeroWebm()))
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.code").value("AUDIO_INVALID"));
  }

  private void assertNativeAccepted(Session dad, String filename, String contentType, byte[] bytes, String expectedMime)
      throws Exception {
    MvcResult uploaded = mvc.perform(multipart("/api/v1/media/uploads")
            .file(new MockMultipartFile("file", filename, contentType, bytes))
            .param("purpose", "DAD_VOICE_CLIP")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mediaType").value(expectedMime))
        .andReturn();
    String mediaId = mapper.readTree(uploaded.getResponse().getContentAsString()).path("data").path("mediaId").asText();
    Map<String, Object> row = jdbc.queryForMap("SELECT media_type, byte_size, storage_key FROM media_asset WHERE id = ?", mediaId);
    assertEquals(expectedMime, row.get("media_type"));
    assertEquals(bytes.length, ((Number) row.get("byte_size")).intValue());
    Path stored = Path.of(mediaDir).resolve(String.valueOf(row.get("storage_key")));
    assertEquals(bytes.length, Files.size(stored));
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
