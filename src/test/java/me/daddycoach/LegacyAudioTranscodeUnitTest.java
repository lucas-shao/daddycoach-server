package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import me.daddycoach.common.Ulids;
import me.daddycoach.media.AudioTranscoder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LegacyAudioTranscodeUnitTest {
  private static final String ORIGIN = "http://localhost";
  private static final String PASSPHRASE = "test-family-passphrase";

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @MockBean AudioTranscoder audioTranscoder;
  @Value("${daddycoach.media-dir}") String mediaDir;

  @BeforeEach
  void reset() {
    IntegrationTestCleanup.reset(jdbc);
    when(audioTranscoder.available()).thenReturn(true);
    when(audioTranscoder.transcodeToM4a(any(), anyString()))
        .thenReturn(new AudioTranscoder.TranscodeResult(syntheticM4a(), "audio/mp4", 1500));
  }

  @Test
  void secondPlaybackDoesNotRetranscode() throws Exception {
    Session dad = login();
    String mediaId = insertLegacyWebm();
    mvc.perform(post("/api/v1/media/" + mediaId + "/playback")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mediaType").value("audio/mp4"));
    mvc.perform(post("/api/v1/media/" + mediaId + "/playback")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mediaType").value("audio/mp4"));
    verify(audioTranscoder, times(1)).transcodeToM4a(any(), anyString());
    assertEquals("audio/mp4", jdbc.queryForObject("SELECT media_type FROM media_asset WHERE id = ?", String.class, mediaId));
  }

  private String insertLegacyWebm() throws Exception {
    String familyId = jdbc.queryForObject("SELECT family_id FROM child_profile", String.class);
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    String id = Ulids.next();
    String storageKey = familyId + "/" + id;
    Path dest = Path.of(mediaDir).resolve(storageKey);
    Files.createDirectories(dest.getParent());
    byte[] webm = new byte[32];
    webm[0] = 0x1A;
    webm[1] = 0x45;
    webm[2] = (byte) 0xDF;
    webm[3] = (byte) 0xA3;
    Files.write(dest, webm);
    jdbc.update(
        """
        INSERT INTO media_asset (id, family_id, child_id, storage_key, media_type, byte_size, duration_ms, owner, purpose, status)
        VALUES (?,?,?,?,?,?,?,?,?,'ready')
        """,
        id, familyId, childId, storageKey, "audio/webm", webm.length, 0, "dad", "DAD_NOTE_AUDIO");
    return id;
  }

  private static byte[] syntheticM4a() {
    byte[] bytes = new byte[32];
    bytes[4] = 'f';
    bytes[5] = 't';
    bytes[6] = 'y';
    bytes[7] = 'p';
    return bytes;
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
