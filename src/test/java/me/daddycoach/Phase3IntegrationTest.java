package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import me.daddycoach.common.Ulids;
import me.daddycoach.privacy.RetentionCleanupService;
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
class Phase3IntegrationTest {
  private static final String ORIGIN = "http://localhost";
  private static final String PASSPHRASE = "test-family-passphrase";

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired RetentionCleanupService retentionCleanupService;

  @BeforeEach
  void reset() {
    jdbc.update("DELETE FROM audit_log");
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
    jdbc.update("UPDATE dad_note SET revoked_at = COALESCE(revoked_at, now())");
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
  }

  @AfterEach
  void cleanupDevices() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
  }

  @Test
  void flywaySeedsEnglishPhrasesAndAuditTable() {
    Integer phrases = jdbc.queryForObject("SELECT COUNT(*) FROM english_phrase WHERE active = true", Integer.class);
    assertTrue(phrases != null && phrases >= 10);
    Integer audit = jdbc.queryForObject(
        "SELECT COUNT(*) FROM information_schema.tables WHERE table_name = 'audit_log'", Integer.class);
    assertEquals(1, audit);
  }

  @Test
  void dailyChallengesMistakesAndMasteryFlow() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);

    mvc.perform(get("/api/v1/daily-challenges").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.state").value("no_history"))
        .andExpect(jsonPath("$.data.items").isArray());

    String mistakeId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO mistake_entry (id, child_id, source_question_id, source_kind, summary, tags, difficulty_point, mastery, archived_date)
        VALUES (?,?,?,?,?,?::jsonb,?, 'review', ?)
        """,
        mistakeId, childId, Ulids.next(), "math_session", "彩笔平均分", "[\"平均分\"]", "先求总量",
        java.sql.Date.valueOf(today.minusDays(1)));

    MvcResult listed = mvc.perform(get("/api/v1/daily-challenges?date=" + today)
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.state").value("available"))
        .andExpect(jsonPath("$.data.items[0].question").isNotEmpty())
        .andExpect(jsonPath("$.data.items[0].answer").doesNotExist())
        .andReturn();
    JsonNode item = mapper.readTree(listed.getResponse().getContentAsString()).path("data").path("items").get(0);
    String challengeId = item.path("id").asText();
    String variantId = item.path("variantId").asText();
    assertFalse(listed.getResponse().getContentAsString().contains("\"answer\""));

    mvc.perform(get("/api/v1/daily-challenges/" + challengeId).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.question").isNotEmpty())
        .andExpect(jsonPath("$.data.attempts").isArray());

    mvc.perform(get("/api/v1/daily-challenges?date=" + today).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].id").value(challengeId));

    mvc.perform(get("/api/v1/mistakes").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].id").value(mistakeId));
    mvc.perform(get("/api/v1/mistakes?mastery=review,improving").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].mastery").value("review"));
    mvc.perform(get("/api/v1/mistakes/" + mistakeId).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.masteryHistory").isArray());

    MvcResult practiced = mvc.perform(post("/api/v1/mistakes/" + mistakeId + "/practice")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.variant.question").isNotEmpty())
        .andExpect(jsonPath("$.data.variant.answer").doesNotExist())
        .andReturn();
    String practiceVariant = mapper.readTree(practiced.getResponse().getContentAsString())
        .path("data").path("variant").path("id").asText();

    String answer = jdbc.queryForObject(
        "SELECT answer_spec->>'answer' FROM math_practice_variant WHERE id = ?", String.class, variantId);
    mvc.perform(post("/api/v1/math/variants/" + variantId + "/attempts")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"answer\":\"" + answer + "\",\"hintUsed\":false,\"challengeId\":\"" + challengeId + "\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.challenge.status").value("completed"))
        .andExpect(jsonPath("$.data.masteryChange.after").value("improving"))
        .andExpect(jsonPath("$.data.masteryChange.correctStreak").value(1));

    jdbc.update("UPDATE mistake_entry SET last_credit_date = ? WHERE id = ?",
        java.sql.Date.valueOf(today.minusDays(1)), mistakeId);
    String practiceAnswer = jdbc.queryForObject(
        "SELECT answer_spec->>'answer' FROM math_practice_variant WHERE id = ?", String.class, practiceVariant);
    mvc.perform(post("/api/v1/math/variants/" + practiceVariant + "/attempts")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"answer\":\"" + practiceAnswer + "\",\"hintUsed\":false}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.masteryChange.after").value("mastered"))
        .andExpect(jsonPath("$.data.masteryChange.correctStreak").value(2));
  }

  @Test
  void mathUnlockArchivesMistakeForNextDayChallenge() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    MvcResult created = mvc.perform(post("/api/v1/math/sessions")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"questionText\":\"学校买了 6 盒彩笔，每盒有 24 支，平均分给 8 个小组。每个小组能分到多少支？\"}"))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode session = mapper.readTree(created.getResponse().getContentAsString()).path("data").path("session");
    String sessionId = session.path("id").asText();
    int version = session.path("version").asInt();
    mvc.perform(post("/api/v1/math/sessions/" + sessionId + "/turns")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"action\":\"answer\",\"text\":\"先求总数\"}"))
        .andExpect(status().isOk());
    version = jdbc.queryForObject("SELECT version FROM math_session WHERE id = ?", Integer.class, sessionId);
    mvc.perform(post("/api/v1/math/sessions/" + sessionId + "/turns")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"action\":\"answer\",\"text\":\"再平均分\"}"))
        .andExpect(status().isOk());
    version = jdbc.queryForObject("SELECT version FROM math_session WHERE id = ?", Integer.class, sessionId);
    mvc.perform(post("/api/v1/math/sessions/" + sessionId + "/unlock")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + version + ",\"intent\":\"view_solution\"}"))
        .andExpect(status().isOk());
    Integer mistakes = jdbc.queryForObject(
        "SELECT COUNT(*) FROM mistake_entry WHERE source_question_id = ?", Integer.class, sessionId);
    assertEquals(1, mistakes);
  }

  @Test
  void englishFollowReadingRetentionAndRecordingDelete() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    mvc.perform(get("/api/v1/english/phrases?limit=5").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items.length()").value(5));
    String firstPhrase = jdbc.queryForObject("SELECT id FROM english_phrase ORDER BY id LIMIT 1", String.class);
    mvc.perform(get("/api/v1/english/phrases?limit=5&exclude=" + firstPhrase)
            .header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].id").value(org.hamcrest.Matchers.not(firstPhrase)));

    MvcResult created = mvc.perform(post("/api/v1/english/sessions")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"source\":\"phrase\",\"phraseId\":\"" + firstPhrase + "\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.session.confirmedText").isNotEmpty())
        .andExpect(jsonPath("$.data.targets[0].targetType").value("sentence"))
        .andReturn();
    JsonNode data = mapper.readTree(created.getResponse().getContentAsString()).path("data");
    String sessionId = data.path("session").path("id").asText();
    String targetId = data.path("targets").get(0).path("id").asText();
    String targetText = data.path("targets").get(0).path("text").asText();

    mvc.perform(get("/api/v1/english/sessions/" + sessionId).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.targets[0].id").value(targetId));

    String mediaId = uploadWav(device, 1200);
    MvcResult attempt = mvc.perform(post("/api/v1/english/sessions/" + sessionId + "/attempts")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"targetId\":\"" + targetId + "\",\"recordingMediaId\":\"" + mediaId
                + "\",\"durationMs\":1200,\"recognizedText\":\"" + targetText
                + "\",\"alignment\":[],\"wordConfidencesTrusted\":false,\"accuracy\":88}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.attempt.validity").value("valid"))
        .andExpect(jsonPath("$.data.countsTowardPlan").value(true))
        .andExpect(jsonPath("$.data.attempt.feedback").isNotEmpty())
        .andReturn();
    JsonNode attemptNode = mapper.readTree(attempt.getResponse().getContentAsString()).path("data").path("attempt");
    assertTrue(attemptNode.path("accuracy").isMissingNode() || attemptNode.path("accuracy").isNull());
    String attemptId = attemptNode.path("id").asText();

    Instant createdAt = jdbc.queryForObject("SELECT created_at FROM media_asset WHERE id = ?",
        java.sql.Timestamp.class, mediaId).toInstant();
    Instant expiresAt = jdbc.queryForObject("SELECT expires_at FROM media_asset WHERE id = ?",
        java.sql.Timestamp.class, mediaId).toInstant();
    long days = ChronoUnit.DAYS.between(createdAt, expiresAt);
    assertEquals(7, days);

    mvc.perform(post("/api/v1/english/sessions/" + sessionId + "/attempts")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"targetId\":\"" + targetId + "\",\"durationMs\":200,\"recognizedText\":\"\",\"wordConfidencesTrusted\":false}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.attempt.validity").value("too_short"))
        .andExpect(jsonPath("$.data.countsTowardPlan").value(false));

    MvcResult playback = mvc.perform(post("/api/v1/media/" + mediaId + "/playback")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andReturn();
    String url = mapper.readTree(playback.getResponse().getContentAsString()).path("data").path("url").asText();
    String ticket = url.substring(url.indexOf("ticket=") + 7);

    mvc.perform(delete("/api/v1/english/attempts/" + attemptId + "/recording")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/media/" + mediaId + "/content").param("ticket", ticket))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("MEDIA_NOT_ACCESSIBLE"));
    String feedback = jdbc.queryForObject("SELECT feedback FROM english_attempt WHERE id = ?", String.class, attemptId);
    assertNotNull(feedback);
    Integer audits = jdbc.queryForObject(
        "SELECT COUNT(*) FROM audit_log WHERE object_id = ? AND action = 'DELETE_RECORDING'", Integer.class, attemptId);
    assertEquals(1, audits);
    String auditDump = jdbc.queryForObject(
        "SELECT actor_type || object_type || object_id FROM audit_log WHERE object_id = ?", String.class, attemptId);
    assertFalse(auditDump.contains(targetText));

    String media2 = uploadWav(device, 1500);
    mvc.perform(post("/api/v1/english/sessions/" + sessionId + "/attempts")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"targetId\":\"" + targetId + "\",\"recordingMediaId\":\"" + media2
                + "\",\"durationMs\":1500,\"recognizedText\":\"" + targetText
                + "\",\"wordConfidencesTrusted\":true,\"accuracy\":91}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.attempt.accuracy").value(91));
    jdbc.update("UPDATE media_asset SET created_at = now() - interval '8 days', expires_at = now() - interval '1 day' WHERE id = ?", media2);
    retentionCleanupService.runCleanup(Instant.now());
    mvc.perform(post("/api/v1/media/" + media2 + "/playback")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isForbidden());
  }

  @Test
  void deletionWipeAndRetentionCleanup() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);

    MvcResult math = mvc.perform(post("/api/v1/math/sessions")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"questionText\":\"学校买了 6 盒彩笔，每盒有 24 支，平均分给 8 个小组。每个小组能分到多少支？\"}"))
        .andExpect(status().isOk())
        .andReturn();
    String sessionId = mapper.readTree(math.getResponse().getContentAsString()).path("data").path("session").path("id").asText();
    mvc.perform(delete("/api/v1/learning-records/math-session/" + sessionId)
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data").doesNotExist());
    mvc.perform(get("/api/v1/math/sessions/" + sessionId).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isNotFound());

    String pianoId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'piano'", String.class);
    LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
    int weekVersion = mapper.readTree(mvc.perform(get("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token))
        .andReturn().getResponse().getContentAsString()).path("data").path("version").asInt();
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/weekly-plans/" + weekStart)
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"version\":" + weekVersion + ",\"days\":[{\"businessDate\":\"" + today
                + "\",\"items\":[{\"activityTypeId\":\"" + pianoId + "\",\"requirementType\":\"MANDATORY\"}]}]}"))
        .andExpect(status().isOk());
    mvc.perform(post("/api/v1/incomplete-reasons")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"businessDate\":\"" + today + "\",\"targetType\":\"all_remaining\",\"reasonTag\":\"tired\",\"transcript\":\"有点累\"}"))
        .andExpect(status().isOk());
    String reasonId = jdbc.queryForObject("SELECT id FROM incomplete_reason WHERE child_id = ? ORDER BY created_at DESC LIMIT 1",
        String.class, childId);
    mvc.perform(delete("/api/v1/incomplete-reasons/" + reasonId + "/content")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk());
    Boolean deleted = jdbc.queryForObject("SELECT content_deleted FROM incomplete_reason WHERE id = ?", Boolean.class, reasonId);
    assertEquals(Boolean.TRUE, deleted);
    String status = jdbc.queryForObject("SELECT status FROM incomplete_reason WHERE id = ?", String.class, reasonId);
    assertEquals("active", status);

    String cropId = uploadCrop(device);
    jdbc.update("UPDATE media_asset SET created_at = now() - interval '25 hours', expires_at = now() - interval '1 hour' WHERE id = ?", cropId);

    String reasonVoice = Ulids.next();
    jdbc.update(
        """
        INSERT INTO incomplete_reason (id, child_id, business_date, target_type, target_item_ids, transcript, reason_tag, expires_at)
        VALUES (?,?,?, 'single', '[]'::jsonb, '旧说明', 'tired', now() - interval '1 hour')
        """,
        reasonVoice, childId, java.sql.Date.valueOf(today.minusDays(31)));

    jdbc.update(
        """
        INSERT INTO dad_note (id, child_id, target_date, content_type, content, audio_media_id, transcript, audio_expires_at)
        VALUES (?,?,?,'TEXT_VOICE','保留文字', NULL, '转写', now() - interval '1 hour')
        """,
        Ulids.next(), childId, java.sql.Date.valueOf(today.minusDays(31)));
    jdbc.update(
        """
        INSERT INTO dad_note (id, child_id, target_date, content_type, audio_expires_at)
        VALUES (?,?,?,'VOICE', now() - interval '1 hour')
        """,
        Ulids.next(), childId, java.sql.Date.valueOf(today.minusDays(32)));

    String oldSession = Ulids.next();
    jdbc.update(
        "INSERT INTO math_session (id, child_id, business_date, question_text, created_at) VALUES (?,?,?,?, now() - interval '181 days')",
        oldSession, childId, java.sql.Date.valueOf(today.minusDays(181)), "过期题目");
    String oldEnglish = Ulids.next();
    jdbc.update(
        "INSERT INTO english_practice_session (id, child_id, business_date, source, confirmed_text, sentences, started_at) VALUES (?,?,?,?,?,?::jsonb, now() - interval '181 days')",
        oldEnglish, childId, java.sql.Date.valueOf(today.minusDays(181)), "manual", "Hello there.", "[\"Hello there.\"]");

    jdbc.update(
        "INSERT INTO daily_check_in (id, child_id, business_date, status) VALUES (?,?,?, 'completed')",
        Ulids.next(), childId, java.sql.Date.valueOf(today.minusDays(366)));

    retentionCleanupService.runCleanup(Instant.now());
    mvc.perform(post("/api/v1/media/" + cropId + "/playback")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isForbidden());
    Integer oldReasons = jdbc.queryForObject(
        "SELECT COUNT(*) FROM incomplete_reason WHERE id = ? AND content_deleted = true AND transcript IS NULL",
        Integer.class, reasonVoice);
    assertEquals(1, oldReasons);
    Integer keptText = jdbc.queryForObject(
        "SELECT COUNT(*) FROM dad_note WHERE content = '保留文字' AND audio_media_id IS NULL AND transcript IS NULL",
        Integer.class);
    assertEquals(1, keptText);
    Integer voiceRevoked = jdbc.queryForObject(
        "SELECT COUNT(*) FROM dad_note WHERE content_type = 'VOICE' AND revoked_at IS NOT NULL", Integer.class);
    assertTrue(voiceRevoked != null && voiceRevoked >= 1);
    Integer oldMath = jdbc.queryForObject("SELECT COUNT(*) FROM math_session WHERE id = ?", Integer.class, oldSession);
    assertEquals(0, oldMath);
    Integer oldEng = jdbc.queryForObject("SELECT COUNT(*) FROM english_practice_session WHERE id = ?", Integer.class, oldEnglish);
    assertEquals(0, oldEng);
    Integer oldCheckin = jdbc.queryForObject(
        "SELECT COUNT(*) FROM daily_check_in WHERE business_date = ?", Integer.class, java.sql.Date.valueOf(today.minusDays(366)));
    assertEquals(0, oldCheckin);

    mvc.perform(delete("/api/v1/family/data")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"passphrase\":\"wrong\",\"confirm\":\"DELETE\"}"))
        .andExpect(status().isForbidden());
    mvc.perform(delete("/api/v1/family/data")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"passphrase\":\"" + PASSPHRASE + "\",\"confirm\":\"NOPE\"}"))
        .andExpect(status().isUnprocessableEntity());

    String liveMedia = uploadCrop(device);
    MvcResult wiped = mvc.perform(delete("/api/v1/family/data")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"passphrase\":\"" + PASSPHRASE + "\",\"confirm\":\"DELETE\"}"))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.data.jobId").isNotEmpty())
        .andReturn();
    String jobId = mapper.readTree(wiped.getResponse().getContentAsString()).path("data").path("jobId").asText();
    mvc.perform(get("/api/v1/jobs/" + jobId).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.jobType").value("FAMILY_DATA_WIPE"));
    mvc.perform(post("/api/v1/media/" + liveMedia + "/playback")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isForbidden());
    Integer family = jdbc.queryForObject("SELECT COUNT(*) FROM family", Integer.class);
    assertEquals(1, family);
    Integer wipeAudit = jdbc.queryForObject(
        "SELECT COUNT(*) FROM audit_log WHERE action = 'FAMILY_DATA_WIPE'", Integer.class);
    assertEquals(1, wipeAudit);
    String auditBlob = jdbc.queryForList("SELECT action, object_type, object_id FROM audit_log").toString();
    assertFalse(auditBlob.contains("彩笔"));
    mvc.perform(get("/api/v1/family/bootstrap").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk());
  }

  private String uploadWav(Device device, int durationMs) throws Exception {
    MvcResult uploaded = mvc.perform(multipart("/api/v1/media/uploads")
            .file(new MockMultipartFile("file", "a.wav", "audio/wav", wavBytes(durationMs)))
            .param("purpose", "ENGLISH_ATTEMPT_RECORDING")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andReturn();
    return mapper.readTree(uploaded.getResponse().getContentAsString()).path("data").path("mediaId").asText();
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
            .header("X-Forwarded-For", "203.0.113." + (Math.abs(UUID.randomUUID().hashCode()) % 200 + 1))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"pairingCode\":\"" + code + "\",\"deviceId\":\"install-phase3-" + UUID.randomUUID()
                + "\",\"deviceName\":\"iPad\"}"))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode data = mapper.readTree(bound.getResponse().getContentAsString()).path("data");
    return new Device(data.path("deviceToken").asText(), data.path("deviceBindingId").asText());
  }

  private byte[] jpegBytes() {
    return new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 0x4A, 0x46, 0x49, 0x46, 0, 1, 1, 0, 0, 1, 0, 1, 0, 0, (byte) 0xFF, (byte) 0xD9};
  }

  private byte[] wavBytes(int durationMs) {
    int sampleRate = 8000;
    int samples = Math.max(1, sampleRate * durationMs / 1000);
    int dataSize = samples * 2;
    ByteBuffer buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN);
    buf.put("RIFF".getBytes());
    buf.putInt(36 + dataSize);
    buf.put("WAVE".getBytes());
    buf.put("fmt ".getBytes());
    buf.putInt(16);
    buf.putShort((short) 1);
    buf.putShort((short) 1);
    buf.putInt(sampleRate);
    buf.putInt(sampleRate * 2);
    buf.putShort((short) 2);
    buf.putShort((short) 16);
    buf.put("data".getBytes());
    buf.putInt(dataSize);
    buf.put(new byte[dataSize]);
    return buf.array();
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token, String bindingId) {}
}
