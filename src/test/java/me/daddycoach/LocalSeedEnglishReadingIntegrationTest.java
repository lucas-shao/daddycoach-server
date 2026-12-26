package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import me.daddycoach.seed.LocalSeedService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "daddycoach.seed-enabled=true")
class LocalSeedEnglishReadingIntegrationTest {
  private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

  @Autowired JdbcTemplate jdbc;
  @Autowired LocalSeedService seedService;

  @BeforeEach
  void reset() {
    IntegrationTestCleanup.reset(jdbc);
    jdbc.update("DELETE FROM parent_verification");
    jdbc.update("DELETE FROM device_binding");
    jdbc.update("DELETE FROM activity_type WHERE is_preset = false");
  }

  @AfterEach
  void cleanup() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
  }

  @Test
  void seedAddsEnglishAndReadingAsMandatoryWithoutLegacyLearningDemo() {
    LocalDate today = LocalDate.now(SHANGHAI);
    seedService.seed();
    List<Map<String, Object>> items = jdbc.queryForList(
        """
        SELECT a.code, i.requirement_type, i.status
        FROM weekly_plan_item i
        JOIN activity_type a ON a.id = i.activity_type_id
        WHERE i.business_date = ? AND i.status <> 'removed'
        ORDER BY a.code
        """,
        java.sql.Date.valueOf(today));
    assertTrue(items.stream().anyMatch(row ->
        "english_daily".equals(row.get("code")) && "MANDATORY".equals(row.get("requirement_type"))));
    assertTrue(items.stream().anyMatch(row ->
        "reading".equals(row.get("code")) && "MANDATORY".equals(row.get("requirement_type"))));
    assertTrue(items.stream().anyMatch(row ->
        "rope".equals(row.get("code")) && "OPTIONAL_POOL".equals(row.get("requirement_type"))));
    assertEquals(0, items.stream().filter(row ->
        "math".equals(row.get("code")) || "english".equals(row.get("code"))).count());
    assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM mistake_entry", Integer.class));
    assertEquals(0, jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM activity_record r
        JOIN activity_type a ON a.id = r.activity_type_id
        WHERE a.code IN ('math','english','english_daily','reading')
        """,
        Integer.class));

    seedService.seed();
    Integer englishDaily = jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM weekly_plan_item i
        JOIN activity_type a ON a.id = i.activity_type_id
        WHERE i.business_date = ? AND a.code = 'english_daily' AND i.status <> 'removed'
        """,
        Integer.class, java.sql.Date.valueOf(today));
    Integer reading = jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM weekly_plan_item i
        JOIN activity_type a ON a.id = i.activity_type_id
        WHERE i.business_date = ? AND a.code = 'reading' AND i.status <> 'removed'
        """,
        Integer.class, java.sql.Date.valueOf(today));
    assertEquals(1, englishDaily);
    assertEquals(1, reading);
  }
}
