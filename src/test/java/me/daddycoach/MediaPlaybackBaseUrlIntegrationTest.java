package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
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

@SpringBootTest(properties = "daddycoach.media.public-base-url=https://daddycoach.me/")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MediaPlaybackBaseUrlIntegrationTest {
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
  void playbackUsesConfiguredBaseUrlAndTrimsTrailingSlash() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    byte[] jpeg = new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 0x4A, 0x46, 0x49, 0x46, 0, 1, 1, 0, 0, 1, 0, 1, 0, 0, (byte) 0xFF, (byte) 0xD9};
    MvcResult uploaded = mvc.perform(multipart("/api/v1/media/uploads")
            .file(new MockMultipartFile("file", "photo.jpg", "image/jpeg", jpeg))
            .param("purpose", "DAD_PHOTO")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andReturn();
    String mediaId = mapper.readTree(uploaded.getResponse().getContentAsString()).path("data").path("mediaId").asText();

    MvcResult playback = mvc.perform(post("/api/v1/media/" + mediaId + "/playback")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode data = mapper.readTree(playback.getResponse().getContentAsString()).path("data");
    String url = data.path("url").asText();
    assertTrue(url.startsWith("https://daddycoach.me/api/v1/media/" + mediaId + "/content?ticket="), url);
    assertEquals(url, data.path("audioUrl").asText());
    assertTrue(!url.contains("https://daddycoach.me//"), url);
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
            .content("{\"pairingCode\":\"" + code + "\",\"deviceId\":\"install-baseurl-" + UUID.randomUUID()
                + "\",\"deviceName\":\"iPad\"}"))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode data = mapper.readTree(bound.getResponse().getContentAsString()).path("data");
    return new Device(data.path("deviceToken").asText());
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token) {}
}
