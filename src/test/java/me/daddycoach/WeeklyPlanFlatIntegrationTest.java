package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import me.daddycoach.checkin.CheckInService;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Ulids;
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
class WeeklyPlanFlatIntegrationTest {
  private static final String ORIGIN = "http://localhost";
  private static final String PASSPHRASE = "test-family-passphrase";
  private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired CheckInService checkInService;

  @BeforeEach
  void reset() {
    IntegrationTestCleanup.reset(jdbc);
    jdbc.update("DELETE FROM activity_type WHERE is_preset = false");
    ensureLearningPresets();
  }

  @AfterEach
  void cleanupDevices() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
  }

  @Test
  void mixedLegacyPutStoresOrdinaryItemsAndIgnoresQuotaFields() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    LocalDate today = LocalDate.now(SHANGHAI);
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    String pianoId = typeId("piano");
    String ropeId = typeId("rope");
    String danceId = typeId("dance");

    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"version":0,"expectedDrawCount":1,"days":[{"businessDate":"%s","mandatoryCount":1,"poolCount":2,
                  "items":[
                    {"activityTypeId":"%s"},
                    {"activityTypeId":"%s","requirementType":"MANDATORY"},
                    {"activityTypeId":"%s","requirementType":"OPTIONAL_POOL"}
                  ]}]}
                """.formatted(today, pianoId, ropeId, danceId)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.optionalAssignment").value((Object) null))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + today + "')].items.length()")
            .value(org.hamcrest.Matchers.hasItem(3)))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + today + "')].items[*].requirementType")
            .value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("MANDATORY"))))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + today + "')].mandatoryCount")
            .value(org.hamcrest.Matchers.hasItem(3)))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + today + "')].poolCount")
            .value(org.hamcrest.Matchers.hasItem(0)))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='" + today + "')].expectedDrawCount")
            .value(org.hamcrest.Matchers.hasItem(0)));

    List<Map<String, Object>> stored = jdbc.queryForList(
        """
        SELECT requirement_type, status FROM weekly_plan_item
        WHERE business_date = ? AND status <> 'removed' ORDER BY display_order, id
        """,
        java.sql.Date.valueOf(today));
    assertEquals(3, stored.size());
    assertTrue(stored.stream().allMatch(row ->
        "MANDATORY".equals(row.get("requirement_type")) && "pending".equals(row.get("status"))));
    assertEquals(0, count("daily_optional_assignment"));

    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.plan.items.length()").value(3))
        .andExpect(jsonPath("$.data.plan.mandatory.length()").value(3))
        .andExpect(jsonPath("$.data.plan.optional.length()").value(0))
        .andExpect(jsonPath("$.data.checkIn.plannedCount").value(3))
        .andExpect(jsonPath("$.data.checkIn.completedCount").value(0))
        .andExpect(jsonPath("$.data.checkIn.status").value("pending"));
    mvc.perform(get("/api/v1/check-ins/" + today).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items.length()").value(3))
        .andExpect(jsonPath("$.data.mandatory.length()").value(3))
        .andExpect(jsonPath("$.data.optional.length()").value(0));
    mvc.perform(get("/api/v1/reports/" + today).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.checkInSummary.plannedCount").value(3))
        .andExpect(jsonPath("$.data.checkInSummary.completedCount").value(0))
        .andExpect(jsonPath("$.data.optionalAssignmentSummary.assigned.length()").value(0))
        .andExpect(jsonPath("$.data.optionalAssignmentSummary.swapped").value(false))
        .andExpect(jsonPath("$.data.optionalAssignmentSummary.completed").value(0))
        .andExpect(jsonPath("$.data.weeklyPlanSummary.days").isArray())
        .andExpect(jsonPath("$.data.weeklyPlanSummary.mustItems").doesNotExist());
  }

  @Test
  void multipleCandidateItemsAreVisibleAsPendingWithoutDrawing() throws Exception {
    Device device = bind(login());
    LocalDate today = LocalDate.now(SHANGHAI);
    String ropeItem = insertLegacyDay(today, List.of(
        item("rope", "OPTIONAL_POOL", "candidate", 0, false),
        item("dance", "OPTIONAL_POOL", "candidate", 1, false)));

    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.plan.items.length()").value(2))
        .andExpect(jsonPath("$.data.plan.items[0].status").value("pending"))
        .andExpect(jsonPath("$.data.plan.items[1].status").value("pending"))
        .andExpect(jsonPath("$.data.checkIn.plannedCount").value(2))
        .andExpect(jsonPath("$.data.checkIn.completedCount").value(0))
        .andExpect(jsonPath("$.data.checkIn.status").value("pending"));
    assertEquals("candidate", jdbc.queryForObject(
        "SELECT status FROM weekly_plan_item WHERE id = ?", String.class, ropeItem));
    assertEquals("OPTIONAL_POOL", jdbc.queryForObject(
        "SELECT requirement_type FROM weekly_plan_item WHERE id = ?", String.class, ropeItem));
    assertEquals(0, count("daily_optional_assignment"));
    assertEquals(0, count("daily_check_in"));
  }

  @Test
  void lockedLegacyOptionalPoolRoundTripKeepsRowAndRemovalConflicts() throws Exception {
    Device device = bind(login());
    LocalDate today = LocalDate.now(SHANGHAI);
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    insertLegacyDay(today, List.of(
        item("piano", "MANDATORY", "pending", 0, false),
        item("rope", "OPTIONAL_POOL", "completed", 1, true)));
    String ropeItem = jdbc.queryForObject(
        """
        SELECT i.id FROM weekly_plan_item i JOIN activity_type t ON t.id = i.activity_type_id
        WHERE i.business_date = ? AND t.code = 'rope' AND i.status <> 'removed'
        """,
        String.class, java.sql.Date.valueOf(today));
    String pianoId = typeId("piano");
    String ropeId = typeId("rope");
    jdbc.update(
        """
        INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source, plan_item_id)
        VALUES (?,?,?,?, now(), 80, '个', 'optional', ?)
        """,
        Ulids.next(), childId(), ropeId, java.sql.Date.valueOf(today), ropeItem);
    Timestamp lockedAt = jdbc.queryForObject(
        "SELECT locked_at FROM weekly_plan_item WHERE id = ?", Timestamp.class, ropeItem);

    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":1,\"days\":[{\"businessDate\":\"" + today
                + "\",\"items\":[{\"activityTypeId\":\"" + pianoId + "\",\"requirementType\":\"MANDATORY\"},"
                + "{\"activityTypeId\":\"" + ropeId + "\",\"requirementType\":\"MANDATORY\"}]}]}"))
        .andExpect(status().isOk());
    assertEquals("OPTIONAL_POOL", jdbc.queryForObject(
        "SELECT requirement_type FROM weekly_plan_item WHERE id = ?", String.class, ropeItem));
    assertEquals("completed", jdbc.queryForObject(
        "SELECT status FROM weekly_plan_item WHERE id = ?", String.class, ropeItem));
    assertEquals(lockedAt, jdbc.queryForObject(
        "SELECT locked_at FROM weekly_plan_item WHERE id = ?", Timestamp.class, ropeItem));

    int version = jdbc.queryForObject("SELECT version FROM weekly_plan WHERE week_start = ?", Integer.class,
        java.sql.Date.valueOf(weekStart));
    Integer itemsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM weekly_plan_item", Integer.class);
    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"days\":[{\"businessDate\":\"" + today
                + "\",\"items\":[{\"activityTypeId\":\"" + pianoId + "\",\"requirementType\":\"MANDATORY\"}]}]}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("STATE_CONFLICT"));
    assertEquals(version, jdbc.queryForObject("SELECT version FROM weekly_plan WHERE week_start = ?", Integer.class,
        java.sql.Date.valueOf(weekStart)));
    assertEquals(itemsBefore, jdbc.queryForObject("SELECT COUNT(*) FROM weekly_plan_item", Integer.class));
    assertEquals("completed", jdbc.queryForObject(
        "SELECT status FROM weekly_plan_item WHERE id = ?", String.class, ropeItem));
  }

  @Test
  void hiddenItemsAreNotSoftDeletedAndOverLimitOrStaleVersionLeaveNoPartialWrites() throws Exception {
    Device device = bind(login());
    LocalDate today = LocalDate.now(SHANGHAI);
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    String pianoId = typeId("piano");
    String mathId = typeId("math");
    insertLegacyDay(today, List.of(item("piano", "MANDATORY", "pending", 0, false)));
    String planId = jdbc.queryForObject("SELECT id FROM weekly_plan WHERE week_start = ?", String.class,
        java.sql.Date.valueOf(weekStart));
    String childId = childId();
    String mathItem = Ulids.next();
    jdbc.update(
        """
        INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, display_order, status)
        VALUES (?,?,?,?,?,'MANDATORY',9,'pending')
        """,
        mathItem, planId, childId, java.sql.Date.valueOf(today), mathId);

    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":1,\"days\":[{\"businessDate\":\"" + today
                + "\",\"items\":[{\"activityTypeId\":\"" + pianoId + "\"}]}]}"))
        .andExpect(status().isOk());
    assertEquals("pending", jdbc.queryForObject(
        "SELECT status FROM weekly_plan_item WHERE id = ?", String.class, mathItem));

    StringBuilder nine = new StringBuilder();
    List<String> codes = List.of("piano", "dance", "rope", "juggling", "english_daily", "reading");
    for (int i = 0; i < codes.size(); i++) {
      if (i > 0) {
        nine.append(',');
      }
      nine.append("{\"activityTypeId\":\"").append(typeId(codes.get(i))).append("\"}");
    }
    for (int i = 0; i < 3; i++) {
      nine.append(",{\"activityTypeId\":\"").append(insertCustom("超量" + i)).append("\"}");
    }
    int version = jdbc.queryForObject("SELECT version FROM weekly_plan WHERE id = ?", Integer.class, planId);
    mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"days\":[{\"businessDate\":\"" + today
                + "\",\"items\":[" + nine + "]}]}"))
        .andExpect(status().isUnprocessableEntity());
    assertEquals(version, jdbc.queryForObject("SELECT version FROM weekly_plan WHERE id = ?", Integer.class, planId));
    assertEquals("pending", jdbc.queryForObject(
        "SELECT status FROM weekly_plan_item WHERE id = ?", String.class, mathItem));
  }

  @Test
  void historicalDecemberTwentyFifthRopeStaysCompletedWithoutWrites() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    LocalDate date = LocalDate.of(2026, 12, 25);
    LocalDate weekStart = LocalDate.of(2026, 12, 21);
    String ropeItem = insertHistoricalCompletedRope(weekStart, date);
    String childId = childId();
    jdbc.update(
        """
        INSERT INTO daily_check_in (id, child_id, business_date, weekly_plan_id, planned_item_ids, completed_item_ids,
          planned_count, completed_count, status, checked_in_at, streak_days, version)
        VALUES (?,?,?,?,?::jsonb,?::jsonb,1,1,'completed', TIMESTAMPTZ '2026-12-25 08:45:22+08', 1, 34)
        """,
        Ulids.next(), childId, java.sql.Date.valueOf(date),
        jdbc.queryForObject("SELECT weekly_plan_id FROM weekly_plan_item WHERE id = ?", String.class, ropeItem),
        "[\"" + ropeItem + "\"]", "[\"" + ropeItem + "\"]");
    jdbc.update(
        """
        INSERT INTO daily_optional_assignment (id, child_id, business_date, plan_version, assigned_item_ids, version)
        VALUES (?,?,?,?,?::jsonb,3)
        """,
        Ulids.next(), childId, java.sql.Date.valueOf(date), 9, "[\"" + ropeItem + "\"]");

    Snapshot before = snapshot();
    mvc.perform(get("/api/v1/home").param("date", date.toString()).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.plan.items.length()").value(1))
        .andExpect(jsonPath("$.data.plan.items[0].code").value("rope"))
        .andExpect(jsonPath("$.data.plan.items[0].status").value("completed"))
        .andExpect(jsonPath("$.data.checkIn.status").value("completed"))
        .andExpect(jsonPath("$.data.checkIn.plannedCount").value(1))
        .andExpect(jsonPath("$.data.checkIn.completedCount").value(1))
        .andExpect(jsonPath("$.data.checkIn.version").value(34))
        .andExpect(jsonPath("$.data.checkIn.streakDays").value(1));
    mvc.perform(get("/api/v1/check-ins/" + date).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items.length()").value(1))
        .andExpect(jsonPath("$.data.checkIn.status").value("completed"))
        .andExpect(jsonPath("$.data.checkIn.version").value(34));
    mvc.perform(get("/api/v1/weekly-plans/" + weekStart).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='2026-12-25')].items[0].code")
            .value(org.hamcrest.Matchers.hasItem("rope")))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='2026-12-25')].items[0].status")
            .value(org.hamcrest.Matchers.hasItem("completed")))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='2026-12-25')].mandatoryCount")
            .value(org.hamcrest.Matchers.hasItem(1)));
    mvc.perform(get("/api/v1/reports/" + date).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.checkInSummary.status").value("completed"))
        .andExpect(jsonPath("$.data.checkInSummary.completedCount").value(1))
        .andExpect(jsonPath("$.data.checkInSummary.plannedCount").value(1))
        .andExpect(jsonPath("$.data.checkInSummary.version").value(34));
    mvc.perform(get("/api/v1/check-ins").param("month", "2026-12").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[24].businessDate").value("2026-12-25"))
        .andExpect(jsonPath("$.data.days[24].status").value("completed"))
        .andExpect(jsonPath("$.data.days[24].plannedCount").value(1))
        .andExpect(jsonPath("$.data.days[24].completedCount").value(1));
    assertEquals(before, snapshot());
    assertEquals("OPTIONAL_POOL", jdbc.queryForObject(
        "SELECT requirement_type FROM weekly_plan_item WHERE id = ?", String.class, ropeItem));
    assertEquals(34, jdbc.queryForObject(
        "SELECT version FROM daily_check_in WHERE business_date = DATE '2026-12-25'", Integer.class));
  }

  @Test
  void historicalDecemberTwentySeventhStoredPendingReadsAsRestWithoutWrites() throws Exception {
    Device device = bind(login());
    LocalDate date = LocalDate.of(2026, 12, 27);
    LocalDate weekStart = LocalDate.of(2026, 12, 21);
    String childId = childId();
    String familyId = familyId();
    String planId = Ulids.next();
    jdbc.update(
        "INSERT INTO weekly_plan (id, family_id, child_id, week_start, week_end, status, version) VALUES (?,?,?,?,?,'saved',9)",
        planId, familyId, childId, java.sql.Date.valueOf(weekStart), java.sql.Date.valueOf(weekStart.plusDays(6)));
    jdbc.update(
        """
        INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, status)
        VALUES (?,?,?,?,?,'MANDATORY','removed')
        """,
        Ulids.next(), planId, childId, java.sql.Date.valueOf(date), typeId("english_daily"));
    jdbc.update(
        """
        INSERT INTO daily_check_in (id, child_id, business_date, weekly_plan_id, planned_item_ids, completed_item_ids,
          planned_count, completed_count, status, streak_days, version)
        VALUES (?,?,?,?, '["a","b"]'::jsonb, '[]'::jsonb, 2, 0, 'pending', 0, 1)
        """,
        Ulids.next(), childId, java.sql.Date.valueOf(date), planId);

    Snapshot before = snapshot();
    mvc.perform(get("/api/v1/home").param("date", date.toString()).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.plan.state").value("rest"))
        .andExpect(jsonPath("$.data.plan.items.length()").value(0))
        .andExpect(jsonPath("$.data.plan.mandatory.length()").value(0))
        .andExpect(jsonPath("$.data.plan.optional.length()").value(0))
        .andExpect(jsonPath("$.data.checkIn.status").value("rest"))
        .andExpect(jsonPath("$.data.checkIn.plannedCount").value(0))
        .andExpect(jsonPath("$.data.checkIn.completedCount").value(0))
        .andExpect(jsonPath("$.data.checkIn.version").value(1));
    mvc.perform(get("/api/v1/check-ins/" + date).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items.length()").value(0))
        .andExpect(jsonPath("$.data.checkIn.status").value("rest"));
    mvc.perform(get("/api/v1/weekly-plans/" + weekStart).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='2026-12-27')].isRestDay")
            .value(org.hamcrest.Matchers.hasItem(true)))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='2026-12-27')].mandatoryCount")
            .value(org.hamcrest.Matchers.hasItem(0)))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='2026-12-27')].expectedDrawCount")
            .value(org.hamcrest.Matchers.hasItem(0)));
    assertEquals(before, snapshot());
    assertEquals("pending", jdbc.queryForObject(
        "SELECT status FROM daily_check_in WHERE business_date = DATE '2026-12-27'", String.class));
    assertEquals(2, jdbc.queryForObject(
        "SELECT planned_count FROM daily_check_in WHERE business_date = DATE '2026-12-27'", Integer.class));
  }

  @Test
  void januaryFirstCandidateRopeIsPendingUntilExplicitEditableSave() throws Exception {
    Device device = bind(login());
    LocalDate date = LocalDate.of(2027, 1, 1);
    LocalDate weekStart = LocalDate.of(2026, 12, 28);
    String ropeItem = insertLegacyDay(weekStart, date, List.of(item("rope", "OPTIONAL_POOL", "candidate", 0, false)));

    Snapshot before = snapshot();
    mvc.perform(get("/api/v1/home").param("date", date.toString()).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.plan.items.length()").value(1))
        .andExpect(jsonPath("$.data.plan.items[0].code").value("rope"))
        .andExpect(jsonPath("$.data.plan.items[0].status").value("pending"))
        .andExpect(jsonPath("$.data.checkIn.status").value("pending"))
        .andExpect(jsonPath("$.data.checkIn.plannedCount").value(1))
        .andExpect(jsonPath("$.data.checkIn.completedCount").value(0));
    mvc.perform(get("/api/v1/weekly-plans/" + weekStart).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='2027-01-01')].items[0].status")
            .value(org.hamcrest.Matchers.hasItem("pending")))
        .andExpect(jsonPath("$.data.days[?(@.businessDate=='2027-01-01')].items[0].requirementType")
            .value(org.hamcrest.Matchers.hasItem("MANDATORY")));
    assertEquals(before, snapshot());
    assertEquals("candidate", jdbc.queryForObject(
        "SELECT status FROM weekly_plan_item WHERE id = ?", String.class, ropeItem));
    assertEquals("OPTIONAL_POOL", jdbc.queryForObject(
        "SELECT requirement_type FROM weekly_plan_item WHERE id = ?", String.class, ropeItem));

    LocalDate today = LocalDate.now(SHANGHAI);
    if (!date.isBefore(today)) {
      String ropeId = typeId("rope");
      mvc.perform(put("/api/v1/weekly-plans/" + weekStart)
              .header("Authorization", "Bearer " + device.token)
              .header("Idempotency-Key", UUID.randomUUID().toString())
              .contentType(MediaType.APPLICATION_JSON)
              .content("{\"version\":1,\"days\":[{\"businessDate\":\"" + date
                  + "\",\"items\":[{\"activityTypeId\":\"" + ropeId + "\",\"requirementType\":\"MANDATORY\"}]}]}"))
          .andExpect(status().isOk());
      assertEquals(ropeItem, jdbc.queryForObject(
          "SELECT id FROM weekly_plan_item WHERE business_date = ? AND status <> 'removed'",
          String.class, java.sql.Date.valueOf(date)));
      assertEquals("MANDATORY", jdbc.queryForObject(
          "SELECT requirement_type FROM weekly_plan_item WHERE id = ?", String.class, ropeItem));
      assertEquals("pending", jdbc.queryForObject(
          "SELECT status FROM weekly_plan_item WHERE id = ?", String.class, ropeItem));
    }
  }

  @Test
  void completingLegacyCandidateWritesPlanSourceAndDoesNotCreateAssignment() throws Exception {
    Device device = bind(login());
    LocalDate today = LocalDate.now(SHANGHAI);
    String ropeItem = insertLegacyDay(today, List.of(item("rope", "OPTIONAL_POOL", "candidate", 0, false)));
    String ropeId = typeId("rope");

    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + ropeId + "\",\"value\":80,\"planItemId\":\"" + ropeItem + "\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.record.source").value("plan"))
        .andExpect(jsonPath("$.data.checkIn.status").value("completed"))
        .andExpect(jsonPath("$.data.checkIn.plannedCount").value(1))
        .andExpect(jsonPath("$.data.checkIn.completedCount").value(1));
    assertEquals("completed", jdbc.queryForObject(
        "SELECT status FROM weekly_plan_item WHERE id = ?", String.class, ropeItem));
    assertEquals("OPTIONAL_POOL", jdbc.queryForObject(
        "SELECT requirement_type FROM weekly_plan_item WHERE id = ?", String.class, ropeItem));
    assertEquals(0, count("daily_optional_assignment"));
  }

  @Test
  void twoCandidatesPartialCompletionLeavesOneRemainingForReason() throws Exception {
    Device device = bind(login());
    LocalDate today = LocalDate.now(SHANGHAI);
    String ropeItem = insertLegacyDay(today, List.of(
        item("rope", "OPTIONAL_POOL", "candidate", 0, false),
        item("dance", "OPTIONAL_POOL", "candidate", 1, false)));
    String danceItem = jdbc.queryForObject(
        """
        SELECT i.id FROM weekly_plan_item i JOIN activity_type t ON t.id = i.activity_type_id
        WHERE i.business_date = ? AND t.code = 'dance' AND i.status <> 'removed'
        """,
        String.class, java.sql.Date.valueOf(today));
    String ropeId = typeId("rope");

    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + ropeId + "\",\"value\":60,\"planItemId\":\"" + ropeItem + "\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.checkIn.status").value("partial"))
        .andExpect(jsonPath("$.data.checkIn.plannedCount").value(2))
        .andExpect(jsonPath("$.data.checkIn.completedCount").value(1));

    mvc.perform(post("/api/v1/incomplete-reasons")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"businessDate\":\"" + today + "\",\"targetType\":\"all_remaining\",\"reasonTag\":\"tired\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.reason.targetItemIds.length()").value(1))
        .andExpect(jsonPath("$.data.reason.targetItemIds[0]").value(danceItem))
        .andExpect(jsonPath("$.data.checkIn.status").value("explained"));
    assertEquals(0, count("daily_optional_assignment"));
  }

  @Test
  void copyPreviewRewritesTypeWithoutMutatingSourceAndSavingNextWeekLeavesTodayAlone() throws Exception {
    Device device = bind(login());
    LocalDate today = LocalDate.now(SHANGHAI);
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    insertLegacyDay(today, List.of(item("rope", "OPTIONAL_POOL", "candidate", 0, false)));
    Snapshot todayBefore = snapshot();

    LocalDate nextWeek = weekStart.plusDays(7);
    mvc.perform(post("/api/v1/weekly-plans/" + nextWeek + "/copy-preview")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"mode\":\"merge\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.days[*].items[*].requirementType")
            .value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("MANDATORY"))));
    assertEquals(todayBefore, snapshot());

    String pianoId = typeId("piano");
    mvc.perform(put("/api/v1/weekly-plans/" + nextWeek)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":0,\"days\":[{\"businessDate\":\"" + nextWeek
                + "\",\"items\":[{\"activityTypeId\":\"" + pianoId + "\"}]}]}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.optionalAssignment").value((Object) null));
    assertEquals("candidate", jdbc.queryForObject(
        """
        SELECT i.status FROM weekly_plan_item i JOIN activity_type t ON t.id = i.activity_type_id
        WHERE i.business_date = ? AND t.code = 'rope' AND i.status <> 'removed'
        """,
        String.class, java.sql.Date.valueOf(today)));
    assertEquals(0, jdbc.queryForObject(
        "SELECT COUNT(*) FROM daily_check_in WHERE business_date = ?",
        Integer.class, java.sql.Date.valueOf(today)));
  }

  @Test
  void assignmentEndpointsKeepAuthAndReadsStayUnchanged() throws Exception {
    Device device = bind(login());
    LocalDate today = LocalDate.now(SHANGHAI);
    insertLegacyDay(today, List.of(item("rope", "OPTIONAL_POOL", "candidate", 0, false)));
    Snapshot before = snapshot();

    mvc.perform(get("/api/v1/daily-optional-assignments"))
        .andExpect(status().isUnauthorized());
    mvc.perform(post("/api/v1/daily-optional-assignments/missing/start")
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":1,\"planItemId\":\"x\"}"))
        .andExpect(status().isUnauthorized());
    mvc.perform(post("/api/v1/daily-optional-assignments/missing/swap")
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":1,\"planItemId\":\"x\"}"))
        .andExpect(status().isUnauthorized());

    String computedId = CheckInService.computedAssignmentId(childId(), today);
    mvc.perform(get("/api/v1/daily-optional-assignments").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.id").value(computedId))
        .andExpect(jsonPath("$.data.businessDate").value(today.toString()))
        .andExpect(jsonPath("$.data.locked").value(true));
    mvc.perform(get("/api/v1/daily-optional-assignments").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.id").value(computedId));
    assertEquals(before, snapshot());
  }

  private String insertLegacyDay(LocalDate date, List<LegacyItem> items) {
    return insertLegacyDay(date.with(java.time.DayOfWeek.MONDAY), date, items);
  }

  private String insertLegacyDay(LocalDate weekStart, LocalDate date, List<LegacyItem> items) {
    String childId = childId();
    String familyId = familyId();
    List<String> existing = jdbc.query(
        "SELECT id FROM weekly_plan WHERE child_id = ? AND week_start = ?",
        (rs, i) -> rs.getString(1), childId, java.sql.Date.valueOf(weekStart));
    String planId;
    if (existing.isEmpty()) {
      planId = Ulids.next();
      jdbc.update(
          "INSERT INTO weekly_plan (id, family_id, child_id, week_start, week_end, status, version) VALUES (?,?,?,?,?,'saved',1)",
          planId, familyId, childId, java.sql.Date.valueOf(weekStart), java.sql.Date.valueOf(weekStart.plusDays(6)));
    } else {
      planId = existing.getFirst();
    }
    String firstId = null;
    for (LegacyItem item : items) {
      String id = Ulids.next();
      if (firstId == null) {
        firstId = id;
      }
      jdbc.update(
          """
          INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type,
            display_order, status, completed_at, locked_at)
          VALUES (?,?,?,?,?,?,?,?, CASE WHEN ? THEN TIMESTAMPTZ '2026-12-25 08:45:22+08' ELSE NULL END,
                  CASE WHEN ? THEN TIMESTAMPTZ '2026-12-25 08:45:22+08' ELSE NULL END)
          """,
          id, planId, childId, java.sql.Date.valueOf(date), typeId(item.code), item.requirementType,
          item.order, item.status, item.locked, item.locked);
    }
    return firstId;
  }

  private String insertHistoricalCompletedRope(LocalDate weekStart, LocalDate date) {
    String ropeItem = insertLegacyDay(weekStart, date, List.of(item("rope", "OPTIONAL_POOL", "completed", 0, true)));
    String planId = jdbc.queryForObject("SELECT weekly_plan_id FROM weekly_plan_item WHERE id = ?", String.class, ropeItem);
    jdbc.update(
        """
        INSERT INTO weekly_plan_item (id, weekly_plan_id, child_id, business_date, activity_type_id, requirement_type, status)
        VALUES (?,?,?,?,?,'MANDATORY','removed')
        """,
        Ulids.next(), planId, childId(), java.sql.Date.valueOf(date), typeId("english_daily"));
    jdbc.update(
        """
        INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source, plan_item_id)
        VALUES (?,?,?,?, TIMESTAMPTZ '2026-12-25 08:45:22+08', 120, '个', 'optional', ?)
        """,
        Ulids.next(), childId(), typeId("rope"), java.sql.Date.valueOf(date), ropeItem);
    return ropeItem;
  }

  private Snapshot snapshot() {
    return new Snapshot(
        jdbc.queryForList("SELECT id, week_start, version, status, updated_at FROM weekly_plan ORDER BY id"),
        jdbc.queryForList(
            """
            SELECT id, business_date, activity_type_id, requirement_type, display_order, status, completed_at, locked_at, updated_at
            FROM weekly_plan_item ORDER BY id
            """),
        jdbc.queryForList(
            """
            SELECT id, business_date, planned_item_ids, completed_item_ids, planned_count, completed_count, status, version, streak_days, updated_at
            FROM daily_check_in ORDER BY id
            """),
        jdbc.queryForList(
            """
            SELECT id, business_date, version, assigned_item_ids, started_item_ids, swap_used, locked_at
            FROM daily_optional_assignment ORDER BY id
            """),
        jdbc.queryForList(
            """
            SELECT id, business_date, activity_type_id, value, source, plan_item_id, version, deleted_at, updated_at
            FROM activity_record ORDER BY id
            """));
  }

  private void ensureLearningPresets() {
    String familyId = familyId();
    insertLearningPreset(familyId, "math", "数学", "math");
    insertLearningPreset(familyId, "english", "英文", "english");
    jdbc.update("UPDATE activity_type SET is_active = false WHERE code IN ('math','english')");
  }

  private void insertLearningPreset(String familyId, String code, String name, String icon) {
    Integer exists = jdbc.queryForObject(
        "SELECT COUNT(*) FROM activity_type WHERE family_id = ? AND code = ?", Integer.class, familyId, code);
    if (exists != null && exists > 0) {
      return;
    }
    jdbc.update(
        """
        INSERT INTO activity_type
          (id, family_id, code, name, category, icon_key, metric_type, unit, pb_enabled, is_preset, is_active)
        VALUES (?,?,?,?, 'learning', ?, 'learning', null, false, true, false)
        """,
        Ulids.next(), familyId, code, name, icon);
  }

  private String insertCustom(String name) {
    String id = Ulids.next();
    jdbc.update(
        """
        INSERT INTO activity_type
          (id, family_id, code, name, category, icon_key, metric_type, unit, pb_enabled, is_preset, is_active)
        VALUES (?,?, 'custom', ?, 'custom', 'star', 'completion', null, false, false, true)
        """,
        id, familyId(), name);
    return id;
  }

  private int count(String table) {
    Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    return n == null ? 0 : n;
  }

  private String typeId(String code) {
    return jdbc.queryForObject("SELECT id FROM activity_type WHERE code = ?", String.class, code);
  }

  private String childId() {
    return jdbc.queryForObject("SELECT id FROM child_profile", String.class);
  }

  private String familyId() {
    return jdbc.queryForObject("SELECT id FROM family", String.class);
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

  private Device bind(Session dad) {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
    String token = "flat-device-" + UUID.randomUUID();
    String bindingId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO device_binding (id, family_id, device_id, token_digest, device_name, bound_at, last_seen_at)
        VALUES (?,?,?,?,?, now(), now())
        """,
        bindingId, familyId(), "flat-" + UUID.randomUUID(), Hashes.sha256Hex(token), "iPad");
    return new Device(token, bindingId);
  }

  private static LegacyItem item(String code, String requirementType, String status, int order, boolean locked) {
    return new LegacyItem(code, requirementType, status, order, locked);
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token, String bindingId) {}
  private record LegacyItem(String code, String requirementType, String status, int order, boolean locked) {}
  private record Snapshot(
      List<Map<String, Object>> plans,
      List<Map<String, Object>> items,
      List<Map<String, Object>> checkIns,
      List<Map<String, Object>> assignments,
      List<Map<String, Object>> records) {}
}
