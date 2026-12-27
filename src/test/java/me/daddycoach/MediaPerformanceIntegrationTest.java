package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.Cookie;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Ulids;
import me.daddycoach.media.MediaService;
import me.daddycoach.media.WavParserTest;
import me.daddycoach.security.AuthPrincipal;
import org.apache.catalina.connector.ClientAbortException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MediaPerformanceIntegrationTest {
  private static final String ORIGIN = "http://localhost";
  private static final String PASSPHRASE = "test-family-passphrase";
  private static final String HMAC_SECRET = "test-media-hmac-secret-value";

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
  void dadPhotoServesCachedWebpWithoutTouchingOriginal() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    byte[] png = comicPng(1024, 1024);
    String avatarId = uploadPhoto(device, png, "avatar.png");
    String celebrationId = uploadPhoto(device, png, "celebrate.png");
    registerPhoto(avatarId, "avatar");
    registerPhoto(celebrationId, "pb_celebration");

    Path avatarOriginal = storedPath(avatarId);
    byte[] originalBytes = Files.readAllBytes(avatarOriginal);
    String originalSha = sha256(originalBytes);

    MvcResult avatar = stream(device, avatarId, null, "*/*");
    assertEquals(200, avatar.getResponse().getStatus());
    assertEquals("image/webp", avatar.getResponse().getContentType());
    byte[] avatarWebp = avatar.getResponse().getContentAsByteArray();
    assertTrue(isWebp(avatarWebp), "avatar response should be WebP");
    assertTrue(avatarWebp.length * 4 < originalBytes.length,
        "avatar webp=" + avatarWebp.length + " png=" + originalBytes.length);
    assertTrue(avatarWebp.length < 80_000, "avatar webp should stay near the 7-70KB target, got " + avatarWebp.length);
    assertEquals("private, max-age=86400", avatar.getResponse().getHeader("Cache-Control"));
    assertNotNull(avatar.getResponse().getHeader("ETag"));
    assertEquals("bytes", avatar.getResponse().getHeader("Accept-Ranges"));
    assertEquals(String.valueOf(avatarWebp.length), avatar.getResponse().getHeader("Content-Length"));

    MvcResult celebration = stream(device, celebrationId, null, "*/*");
    assertEquals("image/webp", celebration.getResponse().getContentType());
    byte[] celebrationWebp = celebration.getResponse().getContentAsByteArray();
    assertTrue(isWebp(celebrationWebp));
    assertTrue(celebrationWebp.length < originalBytes.length,
        "celebration webp=" + celebrationWebp.length + " png=" + originalBytes.length);

    Path variants = Path.of(mediaDir).resolve(".variants").resolve(avatarId);
    assertTrue(Files.isDirectory(variants), "variant cache should live under media root .variants/");
    try (var files = Files.list(variants)) {
      assertTrue(files.anyMatch(path -> path.getFileName().toString().endsWith(".webp")));
    }

    MvcResult original = mvc.perform(get("/api/v1/media/" + avatarId + "/content")
            .param("variant", "original")
            .header("Authorization", "Bearer " + device.token)
            .header("Accept", "*/*"))
        .andExpect(status().isOk())
        .andExpect(header().string("Content-Type", "image/png"))
        .andReturn();
    assertArrayEquals(originalBytes, original.getResponse().getContentAsByteArray());
    assertArrayEquals(originalBytes, Files.readAllBytes(avatarOriginal));
    assertEquals(originalSha, sha256(Files.readAllBytes(avatarOriginal)));

    MvcResult raw = mvc.perform(get("/api/v1/media/" + avatarId + "/content")
            .param("raw", "1")
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(header().string("Content-Type", "image/png"))
        .andReturn();
    assertArrayEquals(originalBytes, raw.getResponse().getContentAsByteArray());

    MvcResult ranged = mvc.perform(get("/api/v1/media/" + avatarId + "/content")
            .header("Authorization", "Bearer " + device.token)
            .header("Accept", "*/*")
            .header("Range", "bytes=0-15"))
        .andExpect(status().isPartialContent())
        .andExpect(header().string("Content-Type", "image/webp"))
        .andExpect(header().string("Content-Range", "bytes 0-15/" + avatarWebp.length))
        .andExpect(header().string("Content-Length", "16"))
        .andReturn();
    assertEquals(16, ranged.getResponse().getContentAsByteArray().length);
    assertArrayEquals(java.util.Arrays.copyOf(avatarWebp, 16), ranged.getResponse().getContentAsByteArray());

    System.out.println("MEASURED_WEBP avatarPng=" + originalBytes.length
        + " avatarWebp=" + avatarWebp.length
        + " celebrationWebp=" + celebrationWebp.length);
  }

  @Test
  void immutableDadMediaUsesCacheHeadersWhileJsonAndChildMediaStayNoStore() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    String photoId = uploadPhoto(device, comicPng(640, 640), "cache.png");
    registerPhoto(photoId, "avatar");
    String clipId = uploadClip(dad);

    mvc.perform(get("/api/v1/health"))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "private, no-store"));

    MvcResult photo = stream(device, photoId, null, "*/*");
    assertEquals("private, max-age=86400", photo.getResponse().getHeader("Cache-Control"));
    String photoEtag = photo.getResponse().getHeader("ETag");
    assertNotNull(photoEtag);
    mvc.perform(get("/api/v1/media/" + photoId + "/content")
            .header("Authorization", "Bearer " + device.token)
            .header("If-None-Match", photoEtag))
        .andExpect(status().isNotModified())
        .andExpect(header().string("Cache-Control", "private, max-age=86400"))
        .andExpect(header().string("ETag", photoEtag))
        .andExpect(header().string("Content-Length", "0"));

    MvcResult clipPlayback = mvc.perform(post("/api/v1/media/" + clipId + "/playback")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andReturn();
    String clipUrl = mapper.readTree(clipPlayback.getResponse().getContentAsString()).path("data").path("url").asText();
    String clipTicket = clipUrl.substring(clipUrl.indexOf("ticket=") + 7);
    MvcResult clip = mvc.perform(get("/api/v1/media/" + clipId + "/content").param("ticket", clipTicket))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "private, max-age=86400"))
        .andReturn();
    String clipEtag = clip.getResponse().getHeader("ETag");
    assertNotNull(clipEtag);
    mvc.perform(get("/api/v1/media/" + clipId + "/content")
            .param("ticket", clipTicket)
            .header("If-None-Match", clipEtag))
        .andExpect(status().isNotModified())
        .andExpect(header().string("ETag", clipEtag));

    byte[] crop = comicPng(32, 32);
    MvcResult uploadedCrop = mvc.perform(multipart("/api/v1/media/uploads")
            .file(new MockMultipartFile("file", "crop.png", "image/png", crop))
            .param("purpose", "RECOGNITION_CROP")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andReturn();
    String cropId = mapper.readTree(uploadedCrop.getResponse().getContentAsString()).path("data").path("mediaId").asText();
    mvc.perform(get("/api/v1/media/" + cropId + "/content")
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "private, no-store"))
        .andExpect(header().doesNotExist("ETag"));
  }

  @Test
  void repeatedPlaybackInSameBucketReturnsIdenticalTicketAndRejectsTamperOrExpiry() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    String mediaId = uploadPhoto(device, comicPng(128, 128), "stable.png");

    JsonNode first = playback(device, mediaId);
    Thread.sleep(1100);
    JsonNode second = playback(device, mediaId);
    assertEquals(first.path("url").asText(), second.path("url").asText());
    assertEquals(first.path("audioUrl").asText(), second.path("audioUrl").asText());
    assertEquals(first.path("expiresAt").asText(), second.path("expiresAt").asText());

    String url = first.path("url").asText();
    String ticket = url.substring(url.indexOf("ticket=") + 7);
    mvc.perform(get("/api/v1/media/" + mediaId + "/content").param("ticket", ticket))
        .andExpect(status().isOk());

    String tampered = ticket.substring(0, ticket.length() - 2) + "aa";
    mvc.perform(get("/api/v1/media/" + mediaId + "/content").param("ticket", tampered))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("MEDIA_NOT_ACCESSIBLE"));

    String[] parts = ticket.split("\\.");
    String expiredPayload = parts[0] + "." + parts[1] + "." + parts[2] + "." + (Instant.now().getEpochSecond() - 30);
    String expired = expiredPayload + "." + Hashes.hmacSha256Hex(HMAC_SECRET, expiredPayload);
    mvc.perform(get("/api/v1/media/" + mediaId + "/content").param("ticket", expired))
        .andExpect(status().isGone())
        .andExpect(jsonPath("$.code").value("MEDIA_EXPIRED"));
  }

  @Test
  void clientAbortDuringStreamIsQuietAndDoesNotThrowReadFailure() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    String mediaId = uploadPhoto(device, comicPng(256, 256), "abort.png");
    registerPhoto(mediaId, "avatar");
    JsonNode playback = playback(device, mediaId);
    String ticket = playback.path("url").asText();
    ticket = ticket.substring(ticket.indexOf("ticket=") + 7);

    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/media/" + mediaId + "/content");
    request.addHeader("Accept", "*/*");
    AbortingResponse response = new AbortingResponse();
    mediaService.stream(mediaId, ticket, new AuthPrincipal(AuthPrincipal.Kind.ANONYMOUS, null, null, null, null, null),
        request, response);
    assertTrue(response.aborted);
    assertFalse(response.bodyWrittenAsJson);
  }

  @Test
  void missingOriginalStillReturnsNotFound() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    String mediaId = uploadPhoto(device, comicPng(64, 64), "missing.png");
    Files.deleteIfExists(storedPath(mediaId));
    mvc.perform(get("/api/v1/media/" + mediaId + "/content")
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isNotFound());
  }

  private JsonNode playback(Device device, String mediaId) throws Exception {
    MvcResult playback = mvc.perform(post("/api/v1/media/" + mediaId + "/playback")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andReturn();
    return mapper.readTree(playback.getResponse().getContentAsString()).path("data");
  }

  private MvcResult stream(Device device, String mediaId, String variant, String accept) throws Exception {
    var request = get("/api/v1/media/" + mediaId + "/content")
        .header("Authorization", "Bearer " + device.token)
        .header("Accept", accept);
    if (variant != null) {
      request.param("variant", variant);
    }
    return mvc.perform(request).andExpect(status().isOk()).andReturn();
  }

  private String uploadPhoto(Device device, byte[] png, String filename) throws Exception {
    MvcResult uploaded = mvc.perform(multipart("/api/v1/media/uploads")
            .file(new MockMultipartFile("file", filename, "image/png", png))
            .param("purpose", "DAD_PHOTO")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andReturn();
    return mapper.readTree(uploaded.getResponse().getContentAsString()).path("data").path("mediaId").asText();
  }

  private String uploadClip(Session dad) throws Exception {
    MvcResult uploaded = mvc.perform(multipart("/api/v1/media/uploads")
            .file(new MockMultipartFile("file", "clip.wav", "audio/wav", WavParserTest.pcmWav(1200, false, false)))
            .param("purpose", "DAD_VOICE_CLIP")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andReturn();
    return mapper.readTree(uploaded.getResponse().getContentAsString()).path("data").path("mediaId").asText();
  }

  private void registerPhoto(String mediaId, String scene) {
    String familyId = jdbc.queryForObject("SELECT family_id FROM child_profile", String.class);
    jdbc.update(
        """
        INSERT INTO dad_photo_asset (id, family_id, media_id, scene, display_order, is_active)
        VALUES (?,?,?,?,0,true)
        """,
        Ulids.next(), familyId, mediaId, scene);
  }

  private Path storedPath(String mediaId) {
    Map<String, Object> row = jdbc.queryForMap("SELECT storage_key FROM media_asset WHERE id = ?", mediaId);
    return Path.of(mediaDir).resolve(String.valueOf(row.get("storage_key")));
  }

  static byte[] comicPng(int width, int height) throws IOException {
    BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        int r = (x * 13 + y * 7) & 0xFF;
        int g = (x * 3 + y * 11) & 0xFF;
        int b = (x * 17 + y * 5) & 0xFF;
        if (((x / 64) + (y / 64)) % 2 == 0) {
          r = Math.min(255, r + 40);
        }
        image.setRGB(x, y, (r << 16) | (g << 8) | b);
      }
    }
    Graphics2D g = image.createGraphics();
    g.setColor(new Color(242, 196, 72));
    g.fillOval(width / 8, height / 8, width * 3 / 4, height * 3 / 4);
    g.dispose();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ImageIO.write(image, "png", out);
    return out.toByteArray();
  }

  private static boolean isWebp(byte[] bytes) {
    return bytes != null && bytes.length >= 12
        && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
        && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
  }

  private static String sha256(byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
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
            .content("{\"pairingCode\":\"" + code + "\",\"deviceId\":\"install-perf-" + UUID.randomUUID()
                + "\",\"deviceName\":\"iPad\"}"))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode data = mapper.readTree(bound.getResponse().getContentAsString()).path("data");
    return new Device(data.path("deviceToken").asText());
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token) {}

  private static final class AbortingResponse extends MockHttpServletResponse {
    boolean aborted;
    boolean bodyWrittenAsJson;

    @Override
    public ServletOutputStream getOutputStream() {
      return new ServletOutputStream() {
        @Override
        public boolean isReady() {
          return true;
        }

        @Override
        public void setWriteListener(WriteListener writeListener) {}

        @Override
        public void write(int b) throws IOException {
          failAbort();
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
          if (b != null && len > 0 && b[off] == '{') {
            bodyWrittenAsJson = true;
          }
          failAbort();
        }

        private void failAbort() throws IOException {
          aborted = true;
          throw new ClientAbortException(new IOException("Broken pipe"));
        }
      };
    }
  }
}
