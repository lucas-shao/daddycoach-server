package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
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
class DadNoteHistoricalTextIntegrationTest {
  private static final String ORIGIN = "http://localhost";
  private static final String PASSPHRASE = "test-family-passphrase";
  private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
  private static final Pattern SAVED_AT = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\+08:00$");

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
  void historicalDateCreateAndUpdateSucceedWithEditableTrue() throws Exception {
    Session dad = login();
    Device device = bindDirect();
    LocalDate today = LocalDate.now(SHANGHAI);
    LocalDate historical = today.minusDays(1);

    MvcResult created = putNote(dad, historical, "{\"version\":0,\"content\":\"昨天也辛苦了。\",\"keepAudio\":true,\"transcribe\":false}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.note.content").value("昨天也辛苦了。"))
        .andExpect(jsonPath("$.data.note.targetDate").value(historical.toString()))
        .andExpect(jsonPath("$.data.note.contentType").value("TEXT"))
        .andExpect(jsonPath("$.data.note.editable").value(true))
        .andExpect(jsonPath("$.data.note.version").value(1))
        .andReturn();
    String createdSavedAt = mapper.readTree(created.getResponse().getContentAsString()).path("data").path("note").path("savedAt").asText();
    assertTrue(SAVED_AT.matcher(createdSavedAt).matches(), createdSavedAt);

    mvc.perform(get("/api/v1/dad-notes/" + historical).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.note.content").value("昨天也辛苦了。"))
        .andExpect(jsonPath("$.data.note.editable").value(true))
        .andExpect(jsonPath("$.data.note.savedAt").value(createdSavedAt));

    mvc.perform(get("/api/v1/check-ins/" + historical).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.dadNote.content").value("昨天也辛苦了。"))
        .andExpect(jsonPath("$.data.dadNote.editable").value(true))
        .andExpect(jsonPath("$.data.dadNote.savedAt").value(createdSavedAt));

    mvc.perform(get("/api/v1/dad-notes/" + historical).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.note.content").value("昨天也辛苦了。"))
        .andExpect(jsonPath("$.data.note.editable").value(false));

    Thread.sleep(1100);
    putNote(dad, historical, "{\"version\":1,\"content\":\"改过的昨天留言。\",\"keepAudio\":true,\"transcribe\":false}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.note.content").value("改过的昨天留言。"))
        .andExpect(jsonPath("$.data.note.editable").value(true))
        .andExpect(jsonPath("$.data.note.version").value(2));

    Integer active = jdbc.queryForObject(
        "SELECT COUNT(*) FROM dad_note WHERE target_date = ? AND revoked_at IS NULL",
        Integer.class, java.sql.Date.valueOf(historical));
    assertEquals(1, active);

    mvc.perform(get("/api/v1/dad-notes/" + today.plusDays(1)).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.note").doesNotExist());
  }

  @Test
  void keepAudioPreservesExistingVoiceAndRecalculatesTextVoice() throws Exception {
    Session dad = login();
    LocalDate historical = LocalDate.now(SHANGHAI).minusDays(2);
    AudioNote seeded = seedAudioNote(historical, "VOICE", null, 12.4, true, "旧转写", "succeeded");

    putNote(dad, historical, "{\"version\":1,\"content\":\"补上文字。\",\"keepAudio\":true,\"transcribe\":false}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.note.content").value("补上文字。"))
        .andExpect(jsonPath("$.data.note.contentType").value("TEXT_VOICE"))
        .andExpect(jsonPath("$.data.note.hasAudio").value(true))
        .andExpect(jsonPath("$.data.note.audioMediaId").value(seeded.mediaId))
        .andExpect(jsonPath("$.data.note.durationSec").value(12.4))
        .andExpect(jsonPath("$.data.note.transcribe").value(true));

    Map<String, Object> row = jdbc.queryForMap("SELECT * FROM dad_note WHERE id = ?", seeded.noteId);
    assertEquals(seeded.mediaId, row.get("audio_media_id"));
    assertEquals(0, new BigDecimal("12.40").compareTo(new BigDecimal(row.get("duration_sec").toString())));
    assertEquals(true, row.get("transcribe"));
    assertEquals("旧转写", row.get("transcript"));
    assertEquals("succeeded", row.get("transcript_status"));
    assertEquals(seeded.expiresAt.toInstant(), ((Timestamp) row.get("audio_expires_at")).toInstant());
    assertEquals("TEXT_VOICE", row.get("content_type"));
    assertEquals("补上文字。", row.get("content"));
  }

  @Test
  void legacyPutWithoutKeepAudioStillClearsExistingAudio() throws Exception {
    Session dad = login();
    LocalDate today = LocalDate.now(SHANGHAI);
    AudioNote seeded = seedAudioNote(today, "TEXT_VOICE", "原来的语音文字", 8.5, false, null, "none");

    putNote(dad, today, "{\"version\":1,\"content\":\"只留文字\",\"transcribe\":false}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.note.content").value("只留文字"))
        .andExpect(jsonPath("$.data.note.contentType").value("TEXT"))
        .andExpect(jsonPath("$.data.note.hasAudio").value(false));

    Map<String, Object> row = jdbc.queryForMap("SELECT audio_media_id, duration_sec, content_type FROM dad_note WHERE id = ?", seeded.noteId);
    assertEquals(null, row.get("audio_media_id"));
    assertEquals(null, row.get("duration_sec"));
    assertEquals("TEXT", row.get("content_type"));
  }

  @Test
  void savedAtUpdatesOnEditAndStaysUnchangedAfterReadOrPlay() throws Exception {
    Session dad = login();
    Device device = bindDirect();
    LocalDate today = LocalDate.now(SHANGHAI);

    MvcResult created = putNote(dad, today, "{\"version\":0,\"content\":\"先写一句。\",\"transcribe\":false}")
        .andExpect(status().isOk())
        .andReturn();
    JsonNode createdNote = mapper.readTree(created.getResponse().getContentAsString()).path("data").path("note");
    String noteId = createdNote.path("id").asText();
    String savedAt = createdNote.path("savedAt").asText();
    assertTrue(SAVED_AT.matcher(savedAt).matches(), savedAt);

    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.dadNote.savedAt").value(savedAt))
        .andExpect(jsonPath("$.data.latestDadTextNote.savedAt").value(savedAt));

    mvc.perform(get("/api/v1/check-ins/" + today).header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.dadNote.savedAt").value(savedAt));

    mvc.perform(post("/api/v1/dad-notes/" + noteId + "/read")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk());
    mvc.perform(post("/api/v1/dad-notes/" + noteId + "/played")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk());

    mvc.perform(get("/api/v1/dad-notes/" + today).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.note.savedAt").value(savedAt));
    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.dadNote.savedAt").value(savedAt))
        .andExpect(jsonPath("$.data.latestDadTextNote.savedAt").value(savedAt));

    Thread.sleep(1100);
    MvcResult edited = putNote(dad, today, "{\"version\":1,\"content\":\"改过一句。\",\"transcribe\":false}")
        .andExpect(status().isOk())
        .andReturn();
    String editedSavedAt = mapper.readTree(edited.getResponse().getContentAsString()).path("data").path("note").path("savedAt").asText();
    assertTrue(SAVED_AT.matcher(editedSavedAt).matches(), editedSavedAt);
    assertNotEquals(savedAt, editedSavedAt);
  }

  @Test
  void homeLatestDadTextNoteUsesCrossDateSaveOrderAndKeepsDadNoteCompatible() throws Exception {
    Session dad = login();
    Device device = bindDirect();
    LocalDate today = LocalDate.now(SHANGHAI);
    LocalDate d1 = today.minusDays(1);
    LocalDate d5 = today.minusDays(5);

    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.dadNote").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.data.latestDadTextNote").value(org.hamcrest.Matchers.nullValue()));

    putNote(dad, today, "{\"version\":0,\"content\":\"今天的留言。\",\"transcribe\":false}")
        .andExpect(status().isOk());
    JsonNode todayHome = home(device);
    assertEquals("今天的留言。", todayHome.path("dadNote").path("content").asText());
    assertEquals(today.toString(), todayHome.path("dadNote").path("targetDate").asText());

    Thread.sleep(1100);
    putNote(dad, d1, "{\"version\":0,\"content\":\"一天前的留言。\",\"keepAudio\":true,\"transcribe\":false}")
        .andExpect(status().isOk());
    Thread.sleep(1100);
    putNote(dad, d5, "{\"version\":0,\"content\":\"五天前的留言。\",\"keepAudio\":true,\"transcribe\":false}")
        .andExpect(status().isOk());

    JsonNode afterWrites = home(device);
    assertEquals("今天的留言。", afterWrites.path("dadNote").path("content").asText());
    assertEquals(today.toString(), afterWrites.path("dadNote").path("targetDate").asText());
    assertEquals("五天前的留言。", afterWrites.path("latestDadTextNote").path("content").asText());
    assertEquals(d5.toString(), afterWrites.path("latestDadTextNote").path("targetDate").asText());
    assertNotNull(afterWrites.path("latestDadTextNote").path("id").asText(null));
    assertTrue(SAVED_AT.matcher(afterWrites.path("latestDadTextNote").path("savedAt").asText()).matches());
    assertEquals(1, afterWrites.path("latestDadTextNote").path("version").asInt());

    Thread.sleep(1100);
    putNote(dad, d1, "{\"version\":1,\"content\":\"改过的一天前留言。\",\"keepAudio\":true,\"transcribe\":false}")
        .andExpect(status().isOk());
    JsonNode afterEdit = home(device);
    assertEquals("今天的留言。", afterEdit.path("dadNote").path("content").asText());
    assertEquals("改过的一天前留言。", afterEdit.path("latestDadTextNote").path("content").asText());
    assertEquals(d1.toString(), afterEdit.path("latestDadTextNote").path("targetDate").asText());
    String latestId = afterEdit.path("latestDadTextNote").path("id").asText();

    mvc.perform(post("/api/v1/dad-notes/" + latestId + "/read")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk());
    mvc.perform(post("/api/v1/dad-notes/" + latestId + "/played")
            .header("Authorization", "Bearer " + device.token)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isOk());
    JsonNode afterRead = home(device);
    assertEquals("改过的一天前留言。", afterRead.path("latestDadTextNote").path("content").asText());
    assertEquals(d1.toString(), afterRead.path("latestDadTextNote").path("targetDate").asText());
    assertEquals("今天的留言。", afterRead.path("dadNote").path("content").asText());

    seedAudioNote(today.minusDays(3), "VOICE", null, 5.0, false, null, "none");
    JsonNode afterAudioOnly = home(device);
    assertEquals("改过的一天前留言。", afterAudioOnly.path("latestDadTextNote").path("content").asText());

    jdbc.update("UPDATE dad_note SET revoked_at = now() WHERE target_date = ?", java.sql.Date.valueOf(d1));
    JsonNode afterRevoke = home(device);
    assertEquals("五天前的留言。", afterRevoke.path("latestDadTextNote").path("content").asText());
    assertEquals(d5.toString(), afterRevoke.path("latestDadTextNote").path("targetDate").asText());

    putNote(dad, today.plusDays(1), "{\"version\":0,\"content\":\"明天的留言。\",\"transcribe\":false}")
        .andExpect(status().isOk());
    JsonNode afterTomorrow = home(device);
    assertEquals("五天前的留言。", afterTomorrow.path("latestDadTextNote").path("content").asText());
    assertEquals("今天的留言。", afterTomorrow.path("dadNote").path("content").asText());
    assertFalse(afterTomorrow.path("latestDadTextNote").path("targetDate").asText().equals(today.plusDays(1).toString()));
  }

  @Test
  void emptyAndTooLongNotesAreRejectedAndVersionConflictReturns409() throws Exception {
    Session dad = login();
    LocalDate historical = LocalDate.now(SHANGHAI).minusDays(4);

    putNote(dad, historical, "{\"version\":0,\"content\":\"   \",\"keepAudio\":true,\"transcribe\":false}")
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.code").value("NOTE_EMPTY"));

    String tooLong = "字".repeat(121);
    putNote(dad, historical, "{\"version\":0,\"content\":\"" + tooLong + "\",\"keepAudio\":true,\"transcribe\":false}")
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.code").value("NOTE_TOO_LONG"));

    putNote(dad, historical, "{\"version\":0,\"content\":\"刚好可以保存。\",\"keepAudio\":true,\"transcribe\":false}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.note.version").value(1));

    putNote(dad, historical, "{\"version\":0,\"content\":\"版本不对。\",\"keepAudio\":true,\"transcribe\":false}")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
  }

  @Test
  void deleteAndFutureWritesStayRestrictedWhileTomorrowPutStillWorks() throws Exception {
    Session dad = login();
    LocalDate today = LocalDate.now(SHANGHAI);
    LocalDate historical = today.minusDays(1);

    putNote(dad, historical, "{\"version\":0,\"content\":\"历史留言。\",\"keepAudio\":true,\"transcribe\":false}")
        .andExpect(status().isOk());

    mvc.perform(delete("/api/v1/dad-notes/" + historical)
            .param("version", "1")
            .cookie(dad.cookie)
            .header("X-CSRF-Token", dad.csrf)
            .header("Origin", ORIGIN)
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("DATE_ROLLED_OVER"));

    putNote(dad, today.plusDays(2), "{\"version\":0,\"content\":\"后天不行。\",\"transcribe\":false}")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("DATE_ROLLED_OVER"));

    putNote(dad, today.plusDays(1), "{\"version\":0,\"content\":\"明天仍可写。\",\"transcribe\":false}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.note.content").value("明天仍可写。"))
        .andExpect(jsonPath("$.data.note.editable").value(true));
  }

  private org.springframework.test.web.servlet.ResultActions putNote(Session dad, LocalDate date, String body) throws Exception {
    return mvc.perform(put("/api/v1/dad-notes/" + date)
        .cookie(dad.cookie)
        .header("X-CSRF-Token", dad.csrf)
        .header("Origin", ORIGIN)
        .header("Idempotency-Key", UUID.randomUUID().toString())
        .contentType(MediaType.APPLICATION_JSON)
        .content(body));
  }

  private JsonNode home(Device device) throws Exception {
    MvcResult result = mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andReturn();
    return mapper.readTree(result.getResponse().getContentAsString()).path("data");
  }

  private AudioNote seedAudioNote(LocalDate date, String contentType, String content, double durationSec,
                                  boolean transcribe, String transcript, String transcriptStatus) {
    String familyId = jdbc.queryForObject("SELECT id FROM family", String.class);
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    String mediaId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO media_asset (id, family_id, child_id, storage_key, media_type, byte_size, duration_ms, owner, purpose, status)
        VALUES (?,?,?,?,?,?,?,?, 'DAD_NOTE_AUDIO', 'ready')
        """,
        mediaId, familyId, childId, "dad-note/" + mediaId + ".m4a", "audio/mp4", 2048, (int) Math.round(durationSec * 1000), "dad");
    String noteId = Ulids.next();
    Timestamp expiresAt = Timestamp.from(date.plusDays(30).atStartOfDay(SHANGHAI).toInstant());
    jdbc.update(
        """
        INSERT INTO dad_note (id, child_id, target_date, content_type, content, audio_media_id, duration_sec, transcribe,
          transcript, transcript_status, audio_expires_at, version)
        VALUES (?,?,?,?,?,?,?,?,?,?,?,1)
        """,
        noteId, childId, java.sql.Date.valueOf(date), contentType, content, mediaId, durationSec, transcribe,
        transcript, transcriptStatus, expiresAt);
    return new AudioNote(noteId, mediaId, expiresAt);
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

  private Device bindDirect() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
    String token = "dad-note-hist-" + UUID.randomUUID();
    String bindingId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO device_binding (id, family_id, device_id, token_digest, device_name, bound_at, last_seen_at)
        VALUES (?,?,?,?,?, now(), now())
        """,
        bindingId, jdbc.queryForObject("SELECT id FROM family", String.class), "install-hist-" + UUID.randomUUID(),
        Hashes.sha256Hex(token), "iPad");
    return new Device(token);
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token) {}
  private record AudioNote(String noteId, String mediaId, Timestamp expiresAt) {}
}
