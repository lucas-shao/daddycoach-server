package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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
class DeviceListRevokeIntegrationTest {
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
  void revokedDeviceDisappearsFromListWithoutHidingActiveDevice() throws Exception {
    Session dad = login();

    Device first = bind(dad, "install-list-1", "iPad-A");
    JsonNode afterPair = listDevices(dad);
    assertEquals(1, afterPair.size());
    assertDeviceItem(afterPair.get(0), first.bindingId, "iPad-A");

    mvc.perform(delete("/api/v1/devices/" + first.bindingId)
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk());

    JsonNode afterRevoke = listDevices(dad);
    assertEquals(0, afterRevoke.size());
    assertFalse(containsId(afterRevoke, first.bindingId));

    Device second = bind(dad, "install-list-2", "iPad-B");
    JsonNode afterRebind = listDevices(dad);
    assertEquals(1, afterRebind.size());
    assertDeviceItem(afterRebind.get(0), second.bindingId, "iPad-B");
    assertFalse(containsId(afterRebind, first.bindingId));
    assertTrue(containsId(afterRebind, second.bindingId));
  }

  private JsonNode listDevices(Session dad) throws Exception {
    MvcResult result = mvc.perform(get("/api/v1/devices").cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items").isArray())
        .andReturn();
    return mapper.readTree(result.getResponse().getContentAsString()).path("data").path("items");
  }

  private static void assertDeviceItem(JsonNode item, String id, String deviceName) {
    assertEquals(id, item.path("id").asText());
    assertEquals(deviceName, item.path("deviceName").asText());
    assertTrue(item.path("boundAt").isTextual());
    assertTrue(item.has("lastSeenAt"));
    assertFalse(item.hasNonNull("revokedAt"));
    Set<String> fields = new HashSet<>();
    item.fieldNames().forEachRemaining(fields::add);
    assertTrue(fields.containsAll(Set.of("id", "deviceName", "boundAt", "lastSeenAt")));
    assertTrue(Set.of("id", "deviceName", "boundAt", "lastSeenAt", "revokedAt").containsAll(fields));
  }

  private static boolean containsId(JsonNode items, String id) {
    for (JsonNode item : items) {
      if (id.equals(item.path("id").asText())) {
        return true;
      }
    }
    return false;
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

  private Device bind(Session dad, String deviceId, String deviceName) throws Exception {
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
            .content("{\"pairingCode\":\"" + code + "\",\"deviceId\":\"" + deviceId + "\",\"deviceName\":\"" + deviceName + "\"}"))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode data = mapper.readTree(bound.getResponse().getContentAsString()).path("data");
    return new Device(data.path("deviceToken").asText(), data.path("deviceBindingId").asText());
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token, String bindingId) {}
}
