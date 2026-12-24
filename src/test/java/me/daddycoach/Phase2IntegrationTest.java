package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.UUID;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class Phase2IntegrationTest {
  private static final String ORIGIN = "http://localhost";
  private static final String PASSPHRASE = "test-family-passphrase";

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;

  @BeforeEach
  void reset() {
    jdbc.update("DELETE FROM mastery_event");
    jdbc.update("DELETE FROM daily_challenge");
    jdbc.update("DELETE FROM math_attempt");
    jdbc.update("DELETE FROM math_variant_hint");
    jdbc.update("DELETE FROM math_practice_variant");
    jdbc.update("DELETE FROM math_session_turn");
    jdbc.update("UPDATE math_session SET replaced_by_session_id = NULL");
    jdbc.update("DELETE FROM math_session");
    jdbc.update("DELETE FROM mistake_entry");
    jdbc.update("DELETE FROM recognition_region");
    jdbc.update("DELETE FROM recognition");
    jdbc.update("DELETE FROM english_word_feedback");
    jdbc.update("DELETE FROM english_attempt");
    jdbc.update("DELETE FROM english_target");
    jdbc.update("DELETE FROM english_practice_session");
    jdbc.update("DELETE FROM job");
    jdbc.update("DELETE FROM time_anomaly_token");
    jdbc.update("DELETE FROM daily_report");
    jdbc.update("DELETE FROM celebration_receipt");
    jdbc.update("DELETE FROM personal_best_event");
    jdbc.update("DELETE FROM personal_best");
    jdbc.update("DELETE FROM activity_record");
    jdbc.update("DELETE FROM incomplete_reason_item");
    jdbc.update("DELETE FROM incomplete_reason");
    jdbc.update("DELETE FROM daily_check_in");
    jdbc.update("DELETE FROM daily_optional_assignment");
    jdbc.update("DELETE FROM weekly_plan_item");
    jdbc.update("DELETE FROM weekly_plan");
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
  }

  @AfterEach
  void cleanupDevices() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
  }

  @Test
  void homeIncompleteReasonsIncludeVersion() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    String pianoId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'piano'", String.class);
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    int weekVersion = mapper.readTree(mvc.perform(get("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token))
        .andReturn().getResponse().getContentAsString()).path("data").path("version").asInt();
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + weekVersion + ",\"days\":[{\"businessDate\":\"" + today + "\",\"items\":[{\"activityTypeId\":\"" + pianoId + "\",\"requirementType\":\"MANDATORY\"}]}]}"))
        .andExpect(status().isOk());
    mvc.perform(post("/api/v1/incomplete-reasons")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"businessDate\":\"" + today + "\",\"targetType\":\"all_remaining\",\"reasonTag\":\"tired\"}"))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.incompleteReasons[0].id").isNotEmpty())
        .andExpect(jsonPath("$.data.incompleteReasons[0].version").isNumber());
  }

  @Test
  void offlineTimeAnomalyRequiresConfirmAndDoesNotPersist() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    String ropeId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'rope'", String.class);
    String future = OffsetDateTime.now(ZoneId.of("Asia/Shanghai")).plusMinutes(20).toString();
    MvcResult first = mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + ropeId + "\",\"value\":42,\"completedAt\":\"" + future + "\",\"offline\":true}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.code").value("TIME_ANOMALY_CONFIRM_REQUIRED"))
        .andExpect(jsonPath("$.data.confirmToken").isNotEmpty())
        .andExpect(jsonPath("$.data.reason").value("CLOCK_FUTURE"))
        .andExpect(jsonPath("$.data.message").value("这条离线记录的时间看起来不太对，请确认后再保存"))
        .andReturn();
    Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM activity_record WHERE activity_type_id = ?", Integer.class, ropeId);
    assertEquals(0, count);
    Integer pb = jdbc.queryForObject("SELECT COUNT(*) FROM personal_best WHERE activity_type_id = ?", Integer.class, ropeId);
    assertEquals(0, pb);
    String token = mapper.readTree(first.getResponse().getContentAsString()).path("data").path("confirmToken").asText();
    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + ropeId + "\",\"value\":42,\"completedAt\":\"" + future
                + "\",\"offline\":true,\"timeAnomalyConfirmToken\":\"" + token + "\",\"useServerTime\":true}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.record.value").value(42));
    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + ropeId + "\",\"value\":42,\"completedAt\":\"" + future
                + "\",\"offline\":true,\"timeAnomalyConfirmToken\":\"" + token + "\"}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.code").value("TIME_ANOMALY_CONFIRM_REQUIRED"));

    String tooOld = OffsetDateTime.now(ZoneId.of("Asia/Shanghai")).minusDays(8).toString();
    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + ropeId + "\",\"value\":43,\"completedAt\":\"" + tooOld + "\",\"offline\":true}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.data.reason").value("CLOCK_TOO_OLD"));

    String yesterday = OffsetDateTime.now(ZoneId.of("Asia/Shanghai")).minusDays(1).withHour(12).toString();
    mvc.perform(post("/api/v1/activity-records")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"activityTypeId\":\"" + ropeId + "\",\"value\":44,\"completedAt\":\"" + yesterday + "\",\"offline\":true}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.data.reason").value("CROSS_DAY_SKEW"));
    Integer still = jdbc.queryForObject("SELECT COUNT(*) FROM activity_record WHERE value IN (43,44)", Integer.class);
    assertEquals(0, still);
  }

  @Test
  void recognitionJsonMultipartConfirmAndJobResult() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    String mediaId = uploadCrop(device);
    MvcResult created = mvc.perform(post("/api/v1/recognitions")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"subject\":\"math\",\"regions\":[{\"order\":1,\"mediaId\":\"" + mediaId + "\"}]}"))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.data.recognitionId").isNotEmpty())
        .andExpect(jsonPath("$.data.jobId").isNotEmpty())
        .andReturn();
    JsonNode data = mapper.readTree(created.getResponse().getContentAsString()).path("data");
    String recognitionId = data.path("recognitionId").asText();
    String jobId = data.path("jobId").asText();
    mvc.perform(get("/api/v1/jobs/" + jobId).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.jobType").value("RECOGNITION_OCR"))
        .andExpect(jsonPath("$.data.status").value("succeeded"))
        .andExpect(jsonPath("$.data.result.recognitionId").value(recognitionId));
    mvc.perform(get("/api/v1/recognitions/" + recognitionId).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("succeeded"))
        .andExpect(jsonPath("$.data.regions[0].text").isNotEmpty())
        .andExpect(jsonPath("$.data.ai.status").value("ok"));

    mvc.perform(multipart("/api/v1/recognitions")
            .file(new MockMultipartFile("meta", "meta.json", "application/json",
                "{\"subject\":\"english\",\"regions\":[{\"order\":1},{\"order\":2}]}".getBytes()))
            .file(new MockMultipartFile("crop1", "c1.jpg", "image/jpeg", jpegBytes()))
            .file(new MockMultipartFile("crop2", "c2.jpg", "image/jpeg", jpegBytes()))
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.data.recognitionId").isNotEmpty());

    MvcResult playback = mvc.perform(post("/api/v1/media/" + mediaId + "/playback")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andReturn();
    String url = mapper.readTree(playback.getResponse().getContentAsString()).path("data").path("url").asText();
    String ticket = url.substring(url.indexOf("ticket=") + 7);

    mvc.perform(post("/api/v1/recognitions/" + recognitionId + "/confirm")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"subject\":\"math\",\"orderedText\":\"学校买了 6 盒彩笔\",\"edited\":true}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("confirmed"));

    mvc.perform(get("/api/v1/media/" + mediaId + "/content").param("ticket", ticket))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("MEDIA_NOT_ACCESSIBLE"));
  }

  @Test
  void mathTutoringSwitchUnlockVariantsAndVoiceSource() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    MvcResult created = mvc.perform(post("/api/v1/math/sessions")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"questionText\":\"学校买了 6 盒彩笔，每盒有 24 支，平均分给 8 个小组。每个小组能分到多少支？\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.session.stage").value("think"))
        .andExpect(jsonPath("$.data.session.unlocked").value(false))
        .andExpect(jsonPath("$.data.solution").doesNotExist())
        .andExpect(jsonPath("$.data.turn.question").isNotEmpty())
        .andReturn();
    JsonNode session = mapper.readTree(created.getResponse().getContentAsString()).path("data").path("session");
    String sessionId = session.path("id").asText();
    int version = session.path("version").asInt();
    String body = mapper.readTree(created.getResponse().getContentAsString()).path("data").toString();
    assertFalse(body.contains("\"finalAnswer\""));
    assertFalse(body.contains("18 × 8"));

    MvcResult turned = mvc.perform(post("/api/v1/math/sessions/" + sessionId + "/turns")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"action\":\"answer\",\"text\":\"先求总数\",\"source\":\"voice_on_device\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.session.stage").value("try"))
        .andReturn();
    version = mapper.readTree(turned.getResponse().getContentAsString()).path("data").path("session").path("version").asInt();
    Integer voiceTurns = jdbc.queryForObject(
        "SELECT COUNT(*) FROM math_session_turn WHERE session_id = ? AND source = 'voice_on_device'",
        Integer.class, sessionId);
    assertEquals(1, voiceTurns);

    mvc.perform(post("/api/v1/math/sessions/" + sessionId + "/turns")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":1,\"action\":\"hint\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

    mvc.perform(post("/api/v1/math/sessions")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"questionText\":\"另一道题 3+5\",\"replacesSessionId\":\"" + sessionId + "\",\"switchConfirmed\":false}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("STATE_CONFLICT"))
        .andExpect(jsonPath("$.data.requiresConfirm").value(true));

    MvcResult switched = mvc.perform(post("/api/v1/math/sessions")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"questionText\":\"另一道题 3+5\",\"replacesSessionId\":\"" + sessionId + "\",\"switchConfirmed\":true}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.replacedSession.status").value("IN_PROGRESS"))
        .andExpect(jsonPath("$.data.replacedSession.id").value(sessionId))
        .andReturn();
    assertEquals("IN_PROGRESS", jdbc.queryForObject("SELECT status FROM math_session WHERE id = ?", String.class, sessionId));

    mvc.perform(get("/api/v1/math/sessions?status=IN_PROGRESS&date=" + LocalDate.now(ZoneId.of("Asia/Shanghai")))
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items").isArray());

    mvc.perform(get("/api/v1/math/sessions/" + sessionId).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("IN_PROGRESS"))
        .andExpect(jsonPath("$.data.solution").doesNotExist());

    mvc.perform(post("/api/v1/math/sessions/" + sessionId + "/unlock")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"intent\":\"view_solution\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("STATE_CONFLICT"))
        .andExpect(jsonPath("$.data.allowedActions").isArray());

    MvcResult second = mvc.perform(post("/api/v1/math/sessions/" + sessionId + "/turns")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"action\":\"answer\",\"text\":\"24乘6\",\"source\":\"text\"}"))
        .andExpect(status().isOk())
        .andReturn();
    version = mapper.readTree(second.getResponse().getContentAsString()).path("data").path("session").path("version").asInt();

    mvc.perform(post("/api/v1/math/sessions/" + sessionId + "/unlock")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"intent\":\"view_solution\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.unlocked").value(true))
        .andExpect(jsonPath("$.data.solution.finalAnswer").value("18"));

    MvcResult variants = mvc.perform(post("/api/v1/math/sessions/" + sessionId + "/variants")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].question").isNotEmpty())
        .andExpect(jsonPath("$.data.items[0].answer").doesNotExist())
        .andReturn();
    String variantId = mapper.readTree(variants.getResponse().getContentAsString()).path("data").path("items").get(0).path("id").asText();

    mvc.perform(post("/api/v1/math/variants/" + variantId + "/hint")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.hintUsed").value(true));

    mvc.perform(post("/api/v1/math/variants/" + variantId + "/attempts")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"answer\":\"\",\"hintUsed\":true}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.attempt.verdict").value("invalid"));

    mvc.perform(post("/api/v1/math/variants/" + variantId + "/attempts")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"answer\":\"1\",\"hintUsed\":false}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.attempt.verdict").value("incorrect"));

    mvc.perform(post("/api/v1/math/variants/" + variantId + "/attempts")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"answer\":\"2\",\"hintUsed\":false}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.canViewSolution").value(true))
        .andExpect(jsonPath("$.data.solution.finalAnswer").isNotEmpty());

    mvc.perform(post("/api/v1/math/daily-practice")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.variant.question").isNotEmpty())
        .andExpect(jsonPath("$.data.variant.answer").doesNotExist());

    String newId = mapper.readTree(switched.getResponse().getContentAsString()).path("data").path("session").path("id").asText();
    assertNotNull(newId);
  }

  @Test
  void dadReportsAggregateMathAndEnglishDetails() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    mvc.perform(post("/api/v1/math/sessions")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"questionText\":\"学校买了 6 盒彩笔，每盒有 24 支，平均分给 8 个小组。每个小组能分到多少支？\"}"))
        .andExpect(status().isOk());
    String sessionId = jdbc.queryForObject("SELECT id FROM math_session ORDER BY created_at DESC LIMIT 1", String.class);

    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    String englishId = Ulids.next();
    String targetId = Ulids.next();
    jdbc.update(
        "INSERT INTO english_practice_session (id, child_id, business_date, source, confirmed_text, sentences) VALUES (?,?,?,?,?,?::jsonb)",
        englishId, childId, java.sql.Date.valueOf(today), "manual", "I usually get up at seven.", "[\"I usually get up at seven.\"]");
    jdbc.update(
        "INSERT INTO english_target (id, session_id, text, target_type, sentence_key, target_order) VALUES (?,?,?,?,?,1)",
        targetId, englishId, "I usually get up at seven.", "sentence", Hashes.sha256Hex("I usually get up at seven."));
    jdbc.update(
        """
        INSERT INTO english_attempt (id, target_id, child_id, business_date, duration_ms, recognized_text, validity, focus_words, feedback)
        VALUES (?,?,?,?,?,?, 'valid', ?::jsonb, ?)
        """,
        Ulids.next(), targetId, childId, java.sql.Date.valueOf(today), 3200, "I usual get up at seven",
        "[\"usually\"]", "我们再听一遍 usually");

    mvc.perform(get("/api/v1/reports/" + today).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isForbidden());

    MvcResult report = mvc.perform(get("/api/v1/reports/" + today).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.businessDate").value(today.toString()))
        .andExpect(jsonPath("$.data.serverBusinessDate").isNotEmpty())
        .andExpect(jsonPath("$.data.tomorrow").isNotEmpty())
        .andExpect(jsonPath("$.data.checkInSummary.status").isNotEmpty())
        .andExpect(jsonPath("$.data.mathSummary.sessions").value(1))
        .andExpect(jsonPath("$.data.mathSummary.items[0].sessionId").value(sessionId))
        .andExpect(jsonPath("$.data.englishSummary.distinctSentences").value(1))
        .andExpect(jsonPath("$.data.englishSummary.items[0].sessionId").value(englishId))
        .andExpect(jsonPath("$.data.summary").isNotEmpty())
        .andExpect(jsonPath("$.data.aiService.status").value("ok"))
        .andExpect(jsonPath("$.data.dadNoteTranscriptionAvailable").value(false))
        .andExpect(jsonPath("$.data.sourceVersion").isNumber())
        .andReturn();
    JsonNode mathSummary = mapper.readTree(report.getResponse().getContentAsString()).path("data").path("mathSummary");
    assertTrue(mathSummary.path("firstIndependentCorrectRate").isNull()
        || mathSummary.path("firstIndependentCorrectRate").isMissingNode());

    mvc.perform(get("/api/v1/reports/" + today + "/math/" + sessionId).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.questionText").isNotEmpty())
        .andExpect(jsonPath("$.data.hintCount").isNumber())
        .andExpect(jsonPath("$.data.turns").isArray());

    mvc.perform(get("/api/v1/reports/" + today + "/english/" + englishId).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.confirmedText").value("I usually get up at seven."))
        .andExpect(jsonPath("$.data.attempts[0].recognizedText").value("I usual get up at seven"));

    mvc.perform(get("/api/v1/reports/" + today + "/english/01MISSINGMISSINGMISSINGMIS").cookie(dad.cookie))
        .andExpect(status().isNotFound());
  }

  @Test
  void jobTypeNeverEmitsMathTurn() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    String familyId = jdbc.queryForObject("SELECT family_id FROM child_profile", String.class);
    String jobId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO job (id, family_id, principal_type, principal_id, job_type, status, result, deadline_at, finished_at)
        VALUES (?,?, 'device', ?, 'MATH_TURN', 'succeeded', ?::jsonb, now() + interval '30 seconds', now())
        """,
        jobId, familyId, device.bindingId, "{\"sessionId\":\"s1\",\"turnId\":\"t1\"}");
    mvc.perform(get("/api/v1/jobs/" + jobId).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.jobType").value("MATH_GUIDE"))
        .andExpect(jsonPath("$.data.result.sessionId").value("s1"))
        .andExpect(jsonPath("$.data.result.turnId").value("t1"));
  }

  private String uploadCrop(Device device) throws Exception {
    MvcResult uploaded = mvc.perform(multipart("/api/v1/media/uploads")
            .file(new MockMultipartFile("file", "crop.jpg", "image/jpeg", jpegBytes()))
            .param("purpose", "RECOGNITION_CROP")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andReturn();
    return mapper.readTree(uploaded.getResponse().getContentAsString()).path("data").path("mediaId").asText();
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
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"pairingCode\":\"" + code + "\",\"deviceId\":\"install-phase2\",\"deviceName\":\"iPad\"}"))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode data = mapper.readTree(bound.getResponse().getContentAsString()).path("data");
    return new Device(data.path("deviceToken").asText(), data.path("deviceBindingId").asText());
  }

  private byte[] jpegBytes() {
    return new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 0x4A, 0x46, 0x49, 0x46, 0, 1, 1, 0, 0, 1, 0, 1, 0, 0, (byte) 0xFF, (byte) 0xD9};
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token, String bindingId) {}
}
