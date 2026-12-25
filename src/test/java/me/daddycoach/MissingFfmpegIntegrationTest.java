package me.daddycoach;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import me.daddycoach.common.Ulids;
import me.daddycoach.media.MediaService;
import me.daddycoach.media.WavParserTest;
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

@SpringBootTest(properties = {
    "daddycoach.media.ffmpeg-path=/nonexistent/daddycoach-ffmpeg",
    "daddycoach.media.ffprobe-path=/nonexistent/daddycoach-ffprobe",
    "daddycoach.ffmpeg-path=/nonexistent/daddycoach-ffmpeg"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MissingFfmpegIntegrationTest {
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

  @Test
  void webmUploadFailsCleanlyWhenFfmpegMissing() throws Exception {
    Session dad = login();
    byte[] webm = new byte[32];
    webm[0] = 0x1A;
    webm[1] = 0x45;
    webm[2] = (byte) 0xDF;
    webm[3] = (byte) 0xA3;
    mvc.perform(multipart("/api/v1/media/uploads")
            .file(new MockMultipartFile("file", "note.webm", "audio/webm;codecs=opus", webm))
            .param("purpose", "DAD_NOTE_AUDIO")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("AUDIO_TRANSCODE_UNAVAILABLE"));
  }

  @Test
  void wavUploadStillWorksWhenFfmpegMissing() throws Exception {
    Session dad = login();
    mvc.perform(multipart("/api/v1/media/uploads")
            .file(new MockMultipartFile("file", "note.wav", "audio/wav", WavParserTest.pcmWav(1500, false, false)))
            .param("purpose", "DAD_NOTE_AUDIO")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mediaType").value("audio/wav"));
  }

  @Test
  void startupBackfillSurvivesMissingFfmpeg() throws Exception {
    String familyId = jdbc.queryForObject("SELECT family_id FROM child_profile", String.class);
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    String id = Ulids.next();
    String storageKey = familyId + "/" + id;
    java.nio.file.Path dest = java.nio.file.Path.of(mediaDir).resolve(storageKey);
    java.nio.file.Files.createDirectories(dest.getParent());
    byte[] webm = new byte[32];
    webm[0] = 0x1A;
    webm[1] = 0x45;
    webm[2] = (byte) 0xDF;
    webm[3] = (byte) 0xA3;
    java.nio.file.Files.write(dest, webm);
    jdbc.update(
        """
        INSERT INTO media_asset (id, family_id, child_id, storage_key, media_type, byte_size, duration_ms, owner, purpose, status)
        VALUES (?,?,?,?,?,?,?,?,?,'ready')
        """,
        id, familyId, childId, storageKey, "audio/webm", webm.length, 0, "dad", "DAD_NOTE_AUDIO");
    org.junit.jupiter.api.Assertions.assertEquals(0, mediaService.backfillLegacyAudio());
    org.junit.jupiter.api.Assertions.assertEquals(
        "audio/webm", jdbc.queryForObject("SELECT media_type FROM media_asset WHERE id = ?", String.class, id));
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
