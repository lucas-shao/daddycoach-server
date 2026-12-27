package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import me.daddycoach.checkin.GreetingCopy;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Ulids;
import me.daddycoach.poetry.DailyPoem;
import me.daddycoach.poetry.DailyPoemLibrary;
import me.daddycoach.poetry.DailyPoemSelector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DailyPoemHomeIntegrationTest {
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
  void homeReturnsDailyPoemInExistingQuoteFieldsAndKeepsDadGreetingSeparate() throws Exception {
    Device device = bindDevice();
    LocalDate today = LocalDate.now(SHANGHAI);
    DailyPoem poem = DailyPoemSelector.poemFor(today);

    MvcResult home = mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.greeting.greetingText").isNotEmpty())
        .andExpect(jsonPath("$.data.greeting.quoteText").value(poem.lines()))
        .andExpect(jsonPath("$.data.greeting.quoteAuthor").value(poem.attribution()))
        .andExpect(jsonPath("$.data.greeting.funnyTwist").value(poem.appreciation()))
        .andReturn();
    JsonNode greeting = mapper.readTree(home.getResponse().getContentAsString()).path("data").path("greeting");
    String greetingText = greeting.path("greetingText").asText();
    assertFalse(greetingText.contains(poem.lines()));
    assertFalse(poem.appreciation().contains(greetingText));
    assertNoPoetryOverlap(greetingText);

    MvcResult again = mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode againGreeting = mapper.readTree(again.getResponse().getContentAsString()).path("data").path("greeting");
    assertEquals(greeting.path("quoteText").asText(), againGreeting.path("quoteText").asText());
    assertEquals(greeting.path("quoteAuthor").asText(), againGreeting.path("quoteAuthor").asText());
    assertEquals(greeting.path("funnyTwist").asText(), againGreeting.path("funnyTwist").asText());
  }

  @Test
  void staleCachedQuoteIsReplacedOnReadWithoutTouchingOtherFamilyData() throws Exception {
    Device device = bindDevice();
    String familyId = jdbc.queryForObject("SELECT id FROM family", String.class);
    LocalDate today = LocalDate.of(2026, 12, 27);
    jdbc.update(
        """
        INSERT INTO daily_greeting (id, family_id, greeting_date, greeting_text, quote_text, quote_author, funny_twist, combo_hash, source)
        VALUES (?,?,?,?,?,?,?,?, 'FALLBACK_BANK')
        """,
        Ulids.next(), familyId, java.sql.Date.valueOf(today),
        "跳绳计数时大声数出来，比较不容易乱。", "心到、眼到、口到。", "朱熹",
        "眼睛看着绳，嘴巴数着数，心就不会跑去想零食。",
        Hashes.sha256Hex("stale-quote"));
    int notesBefore = count("dad_note");
    int checkInsBefore = count("daily_check_in");
    int plansBefore = count("weekly_plan_item");

    MvcResult home = mvc.perform(get("/api/v1/home").param("date", today.toString())
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode greeting = mapper.readTree(home.getResponse().getContentAsString()).path("data").path("greeting");
    DailyPoem poem = DailyPoemSelector.poemFor(today);
    assertEquals("跳绳计数时大声数出来，比较不容易乱。", greeting.path("greetingText").asText());
    assertEquals(poem.lines(), greeting.path("quoteText").asText());
    assertEquals(poem.attribution(), greeting.path("quoteAuthor").asText());
    assertEquals(poem.appreciation(), greeting.path("funnyTwist").asText());
    assertNotEquals("心到、眼到、口到。", greeting.path("quoteText").asText());
    assertEquals(notesBefore, count("dad_note"));
    assertEquals(checkInsBefore, count("daily_check_in"));
    assertEquals(plansBefore, count("weekly_plan_item"));
    assertEquals(1, jdbc.queryForObject(
        "SELECT COUNT(*) FROM daily_greeting WHERE quote_text = '心到、眼到、口到。'", Integer.class));
  }

  @Test
  void dadGreetingPoolDoesNotOverlapPoetryLibrary() {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT greeting_text FROM greeting_fallback_bank ORDER BY seq");
    assertTrue(rows.size() >= 30);
    for (Map<String, Object> row : rows) {
      String greeting = String.valueOf(row.get("greeting_text"));
      assertFalse(GreetingCopy.containsForbidden(greeting), greeting);
      assertNoPoetryOverlap(greeting);
    }
  }

  private void assertNoPoetryOverlap(String greeting) {
    for (DailyPoem poem : DailyPoemLibrary.allPoems()) {
      assertFalse(greeting.contains(poem.lines()), greeting);
      assertFalse(poem.lines().contains(greeting), poem.lines());
      assertFalse(greeting.contains(poem.appreciation()), greeting);
    }
  }

  private int count(String table) {
    Integer value = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    return value == null ? 0 : value;
  }

  private Device bindDevice() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
    String token = "poem-" + UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO device_binding (id, family_id, device_id, token_digest, device_name, bound_at, last_seen_at)
        VALUES (?,?,?,?,?, now(), now())
        """,
        Ulids.next(), jdbc.queryForObject("SELECT id FROM family", String.class),
        "install-poem-" + UUID.randomUUID(), Hashes.sha256Hex(token), "iPad");
    return new Device(token);
  }

  private record Device(String token) {}
}
