package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import me.daddycoach.checkin.GreetingCopy;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Ulids;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CachedSubjectWordingCleanupIntegrationTest {
  private static final String ORIGIN = "http://localhost";
  private static final String PASSPHRASE = "test-family-passphrase";
  private static final List<String> LEFTOVER_WORDS = List.of(
      "数学", "英文", "英语", "单词", "做题", "跟读", "错题", "卷子", "字写得端正");

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired DataSource dataSource;

  @BeforeEach
  void reset() {
    IntegrationTestCleanup.reset(jdbc);
  }

  @AfterEach
  void cleanupDevices() {
    jdbc.update("UPDATE device_binding SET revoked_at = now() WHERE revoked_at IS NULL");
  }

  @Test
  void flywayLeavesFallbackBankFreeOfSubjectWordingAndKeepsV11GreetingText() {
    assertEquals(30, jdbc.queryForObject("SELECT COUNT(*) FROM greeting_fallback_bank", Integer.class));
    assertEquals("弹错一个音也没关系，慢慢来", greetingSeq(11));
    assertEquals("累了就歇一歇", greetingSeq(12));
    assertEquals("今天想跟着音乐跳支舞吗？", greetingSeq(19));
    assertEquals("跳绳时试试自己的节奏", greetingSeq(20));
    assertEquals("每一次坚持都值得开心", greetingSeq(24));
    assertEquals("会把事情做完很棒，喜欢把事情做完更棒，笑着做完就去玩一会儿。", twistSeq(2));
    assertEquals("今天也试着把动作做稳一点。", greetingSeq(23));
    assertEquals("动作做稳，练习看起来都会更有精神。", twistSeq(23));
    assertNoLeftoverCopy();
    for (String text : jdbc.query(
        "SELECT greeting_text || quote_text || quote_author || funny_twist FROM greeting_fallback_bank",
        (rs, i) -> rs.getString(1))) {
      assertFalse(containsLeftover(text), text);
    }
  }

  @Test
  void cleanupIsIdempotentAndRewritesObservedCacheLeftovers() throws Exception {
    String familyId = jdbc.queryForObject("SELECT id FROM family", String.class);
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    String safeGreeting = "如果计划临时变了，也可以重新排一排。";
    String safeTwist = "计划不是铁板，调整一下往往更走得通。";
    jdbc.update(
        """
        INSERT INTO daily_greeting (id, family_id, greeting_date, greeting_text, quote_text, quote_author, funny_twist, combo_hash, source)
        VALUES (?,?,?,?,?,?,?,?, 'FALLBACK_BANK')
        """,
        Ulids.next(), familyId, java.sql.Date.valueOf(LocalDate.of(2026, 12, 22)),
        safeGreeting, "穷则变，变则通，通则久。", "周易", safeTwist,
        Hashes.sha256Hex(safeGreeting + "|穷则变，变则通，通则久。|周易|" + safeTwist));
    jdbc.update(
        """
        INSERT INTO daily_greeting (id, family_id, greeting_date, greeting_text, quote_text, quote_author, funny_twist, combo_hash, source)
        VALUES (?,?,?,?,?,?,?,?, 'FALLBACK_BANK')
        """,
        Ulids.next(), familyId, java.sql.Date.valueOf(LocalDate.of(2026, 12, 25)),
        "今天也试着把字写得端正一点。", "字如其人。", "俗语", "字写端正，卷子看起来都会更有精神。",
        Hashes.sha256Hex("unsafe-1225"));
    jdbc.update(
        """
        INSERT INTO daily_greeting (id, family_id, greeting_date, greeting_text, quote_text, quote_author, funny_twist, combo_hash, source)
        VALUES (?,?,?,?,?,?,?,?, 'CODEX')
        """,
        Ulids.next(), familyId, java.sql.Date.valueOf(LocalDate.of(2026, 12, 26)),
        "遇到不会的单词，先猜猜再查。", "学而时习之，不亦说乎。", "孔子", "今天学、过两天再练，知识会更愿意留下来。",
        Hashes.sha256Hex("unsafe-1226"));
    jdbc.update(
        """
        INSERT INTO daily_greeting (id, family_id, greeting_date, greeting_text, quote_text, quote_author, funny_twist, combo_hash, source)
        VALUES (?,?,?,?,?,?,?,?, 'CODEX')
        """,
        Ulids.next(), familyId, java.sql.Date.valueOf(LocalDate.of(2026, 12, 27)),
        "今天去做数学题吧", "学而不思则罔", "孔子", "英语跟读后再看错题",
        Hashes.sha256Hex("unsafe-other"));

    insertReport(childId, LocalDate.of(2026, 12, 25), "completed",
        "今天按计划完成了练习，数学上还在练习平均分。",
        "[{\"text\":\"可以再看看今天的数学卡点。\",\"factRefs\":[1]}]");
    insertReport(childId, LocalDate.of(2026, 12, 26), "rest",
        "今天按计划完成了练习，数学上还在练习平均分。",
        "[{\"text\":\"可以再看看今天的数学卡点。\",\"factRefs\":[1]}]");
    insertReport(childId, LocalDate.of(2026, 12, 27), "partial",
        "英语练习了2句，还要再做题。",
        "[{\"text\":\"记得跟读单词。\",\"factRefs\":[1]}]");
    insertReport(childId, LocalDate.of(2026, 12, 22), "completed",
        "今天按计划完成了练习。",
        "[]");

    jdbc.update("UPDATE greeting_fallback_bank SET funny_twist = '会做题很棒，喜欢做题更棒，笑着做完就去玩一会儿。' WHERE seq = 2");

    applyCleanup();
    assertNoLeftoverCopy();
    assertEquals("每一次坚持都值得开心", greetingOn(LocalDate.of(2026, 12, 25)));
    assertEquals("每一次坚持都值得开心", greetingOn(LocalDate.of(2026, 12, 26)));
    assertEquals("每一次坚持都值得开心", greetingOn(LocalDate.of(2026, 12, 27)));
    assertEquals(safeGreeting, greetingOn(LocalDate.of(2026, 12, 22)));
    assertEquals("今天按自己的节奏完成了练习。", reportSummary(LocalDate.of(2026, 12, 25)));
    assertEquals("今天是休息日，没有安排练习。", reportSummary(LocalDate.of(2026, 12, 26)));
    assertEquals("今天按自己的节奏完成了练习。", reportSummary(LocalDate.of(2026, 12, 27)));
    assertEquals("今天按计划完成了练习。", reportSummary(LocalDate.of(2026, 12, 22)));
    assertEquals("[]", reportAttention(LocalDate.of(2026, 12, 25)));
    assertEquals("[]", reportAttention(LocalDate.of(2026, 12, 26)));
    assertEquals("会把事情做完很棒，喜欢把事情做完更棒，笑着做完就去玩一会儿。", twistSeq(2));

    List<Map<String, Object>> afterFirst = snapshotCleanupTargets();
    applyCleanup();
    assertEquals(afterFirst, snapshotCleanupTargets());
    assertNoLeftoverCopy();
  }

  @Test
  void cleanupLeavesProtectedFamilyRowsUntouched() throws Exception {
    String familyId = jdbc.queryForObject("SELECT id FROM family", String.class);
    String childId = jdbc.queryForObject("SELECT id FROM child_profile", String.class);
    String ropeId = jdbc.queryForObject("SELECT id FROM activity_type WHERE code = 'rope'", String.class);
    String noteId = Ulids.next();
    String record86 = Ulids.next();
    String record120 = Ulids.next();
    String pbId = Ulids.next();
    String mediaId = Ulids.next();
    String photoId = Ulids.next();
    String mistakeId = Ulids.next();
    String challengeId = Ulids.next();
    String mathId = Ulids.next();
    String englishId = Ulids.next();

    jdbc.update(
        """
        INSERT INTO dad_note (id, child_id, target_date, content_type, content, version)
        VALUES (?,?,?,'TEXT',?,4)
        """,
        noteId, childId, java.sql.Date.valueOf(LocalDate.of(2026, 12, 26)), "不错不错，继续加油");
    jdbc.update(
        """
        INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source, is_breakthrough)
        VALUES (?,?,?,?, now(), 86, '个', 'extra', false)
        """,
        record86, childId, ropeId, java.sql.Date.valueOf(LocalDate.of(2026, 12, 25)));
    jdbc.update(
        """
        INSERT INTO activity_record (id, child_id, activity_type_id, business_date, completed_at, value, unit, source, is_breakthrough)
        VALUES (?,?,?,?, now(), 120, '个', 'optional', false)
        """,
        record120, childId, ropeId, java.sql.Date.valueOf(LocalDate.of(2026, 12, 25)));
    jdbc.update(
        """
        INSERT INTO personal_best (id, child_id, activity_type_id, best_value, unit, achieved_at, record_id, version)
        VALUES (?,?,?,120,'个', now(), ?, 1)
        """,
        pbId, childId, ropeId, record120);
    jdbc.update(
        """
        INSERT INTO media_asset (id, family_id, child_id, storage_key, media_type, byte_size, owner, purpose, status)
        VALUES (?,?,?,?, 'image/jpeg', 128, 'dad', 'DAD_PHOTO', 'ready')
        """,
        mediaId, familyId, childId, "family/" + mediaId);
    jdbc.update(
        """
        INSERT INTO dad_photo_asset (id, family_id, media_id, scene, display_order, is_active)
        VALUES (?,?,?,'avatar',0,true)
        """,
        photoId, familyId, mediaId);
    jdbc.update(
        """
        INSERT INTO mistake_entry (id, child_id, source_question_id, source_kind, summary, archived_date)
        VALUES (?,?,?,'session','平均分练习', ?)
        """,
        mistakeId, childId, Ulids.next(), java.sql.Date.valueOf(LocalDate.of(2026, 12, 25)));
    jdbc.update(
        """
        INSERT INTO daily_challenge (id, child_id, business_date, mistake_id, priority, status)
        VALUES (?,?,?,?,1,'pending')
        """,
        challengeId, childId, java.sql.Date.valueOf(LocalDate.of(2026, 12, 25)), mistakeId);
    jdbc.update(
        "INSERT INTO math_session (id, child_id, business_date, question_text) VALUES (?,?,?,?)",
        mathId, childId, java.sql.Date.valueOf(LocalDate.of(2026, 12, 25)), "平均分给 8 个小组");
    jdbc.update(
        """
        INSERT INTO english_practice_session (id, child_id, business_date, source, confirmed_text)
        VALUES (?,?,?,'manual','I usually get up at seven.')
        """,
        englishId, childId, java.sql.Date.valueOf(LocalDate.of(2026, 12, 25)));

    jdbc.update(
        """
        INSERT INTO daily_greeting (id, family_id, greeting_date, greeting_text, quote_text, quote_author, funny_twist, combo_hash, source)
        VALUES (?,?,?,?,?,?,?,?, 'CODEX')
        """,
        Ulids.next(), familyId, java.sql.Date.valueOf(LocalDate.of(2026, 12, 26)),
        "遇到不会的单词，先猜猜再查。", "学而时习之，不亦说乎。", "孔子", "做题也要开心",
        Hashes.sha256Hex("protected-setup"));

    applyCleanup();

    assertEquals("不错不错，继续加油", jdbc.queryForObject(
        "SELECT content FROM dad_note WHERE id = ?", String.class, noteId));
    assertEquals(4, jdbc.queryForObject("SELECT version FROM dad_note WHERE id = ?", Integer.class, noteId));
    assertEquals(86, jdbc.queryForObject("SELECT value FROM activity_record WHERE id = ?", Integer.class, record86));
    assertEquals(120, jdbc.queryForObject("SELECT value FROM activity_record WHERE id = ?", Integer.class, record120));
    assertEquals(120, jdbc.queryForObject("SELECT best_value FROM personal_best WHERE id = ?", Integer.class, pbId));
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM dad_photo_asset WHERE id = ?", Integer.class, photoId));
    assertEquals("平均分练习", jdbc.queryForObject("SELECT summary FROM mistake_entry WHERE id = ?", String.class, mistakeId));
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM daily_challenge WHERE id = ?", Integer.class, challengeId));
    assertEquals("平均分给 8 个小组", jdbc.queryForObject(
        "SELECT question_text FROM math_session WHERE id = ?", String.class, mathId));
    assertEquals("I usually get up at seven.", jdbc.queryForObject(
        "SELECT confirmed_text FROM english_practice_session WHERE id = ?", String.class, englishId));
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM media_asset WHERE id = ?", Integer.class, mediaId));
  }

  @Test
  void outboundFilteringStillHidesUnsafeCachedGreetingAndKeepsReadsFromWriting() throws Exception {
    Session dad = login();
    Device device = bind(dad);
    String familyId = jdbc.queryForObject("SELECT id FROM family", String.class);
    LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
    jdbc.update(
        """
        INSERT INTO daily_greeting (id, family_id, greeting_date, greeting_text, quote_text, quote_author, funny_twist, combo_hash, source)
        VALUES (?,?,?,?,?,?,?,?, 'CODEX')
        """,
        Ulids.next(), familyId, java.sql.Date.valueOf(today),
        "今天去做数学题吧", "学而不思则罔", "孔子", "做题也要开心",
        Hashes.sha256Hex("unsafe-outbound"));

    MvcResult greetings = mvc.perform(get("/api/v1/greetings/today").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode todayGreeting = mapper.readTree(greetings.getResponse().getContentAsString()).path("data").path("today");
    String blob = todayGreeting.path("greetingText").asText() + todayGreeting.path("quoteText").asText()
        + todayGreeting.path("funnyTwist").asText();
    assertFalse(GreetingCopy.containsForbidden(blob), blob);
    assertEquals("FALLBACK_BANK", todayGreeting.path("source").asText());
    assertEquals(1, jdbc.queryForObject(
        "SELECT COUNT(*) FROM daily_greeting WHERE greeting_text = '今天去做数学题吧'", Integer.class));

    mvc.perform(get("/api/v1/home").header("Authorization", "Bearer " + device.token))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/reports/" + today).cookie(dad.cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mathSummary").value((Object) null))
        .andExpect(jsonPath("$.data.englishSummary").value((Object) null));
    String reportBlob = mvc.perform(get("/api/v1/reports/" + today).cookie(dad.cookie))
        .andReturn().getResponse().getContentAsString();
    JsonNode report = mapper.readTree(reportBlob).path("data");
    String summaryBlob = report.path("summary").asText() + report.path("attentionItems").toString();
    assertFalse(summaryBlob.contains("数学"));
    assertFalse(summaryBlob.contains("英语"));
    assertFalse(summaryBlob.contains("英文"));
    assertEquals(1, jdbc.queryForObject(
        "SELECT COUNT(*) FROM daily_greeting WHERE greeting_text = '今天去做数学题吧'", Integer.class));
  }

  private void applyCleanup() throws Exception {
    try (Connection connection = dataSource.getConnection()) {
      ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/migration/V12__clear_cached_subject_wording.sql"));
    }
  }

  private void insertReport(String childId, LocalDate date, String status, String summary, String attentionJson) {
    jdbc.update(
        """
        INSERT INTO daily_report (id, child_id, business_date, check_in_summary, summary, attention_items)
        VALUES (?,?,?,?::jsonb,?,?::jsonb)
        """,
        Ulids.next(), childId, java.sql.Date.valueOf(date),
        "{\"status\":\"" + status + "\",\"plannedCount\":1,\"completedCount\":1}",
        summary, attentionJson);
  }

  private void assertNoLeftoverCopy() {
    Integer fallback = jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM greeting_fallback_bank
        WHERE greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
           OR quote_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
           OR quote_author ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
           OR funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
        """,
        Integer.class);
    Integer greetings = jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM daily_greeting
        WHERE greeting_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
           OR quote_text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
           OR quote_author ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
           OR funny_twist ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
        """,
        Integer.class);
    Integer reports = jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM daily_report
        WHERE (summary IS NOT NULL AND summary ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正')
           OR attention_items::text ~ '数学|英文|英语|单词|做题|跟读|错题|卷子|字写得端正'
        """,
        Integer.class);
    assertEquals(0, fallback);
    assertEquals(0, greetings);
    assertEquals(0, reports);
  }

  private List<Map<String, Object>> snapshotCleanupTargets() {
    return jdbc.queryForList(
        """
        SELECT 'fallback' AS kind, seq::text AS row_key, greeting_text, quote_text, quote_author, funny_twist, combo_hash, NULL AS summary, NULL AS attention
        FROM greeting_fallback_bank
        UNION ALL
        SELECT 'greeting', greeting_date::text, greeting_text, quote_text, quote_author, funny_twist, combo_hash, NULL, NULL
        FROM daily_greeting
        UNION ALL
        SELECT 'report', business_date::text, NULL, NULL, NULL, NULL, NULL, summary, attention_items::text
        FROM daily_report
        ORDER BY 1, 2
        """);
  }

  private boolean containsLeftover(String text) {
    if (text == null) {
      return false;
    }
    for (String word : LEFTOVER_WORDS) {
      if (text.contains(word)) {
        return true;
      }
    }
    return false;
  }

  private String greetingSeq(int seq) {
    return jdbc.queryForObject("SELECT greeting_text FROM greeting_fallback_bank WHERE seq = ?", String.class, seq);
  }

  private String twistSeq(int seq) {
    return jdbc.queryForObject("SELECT funny_twist FROM greeting_fallback_bank WHERE seq = ?", String.class, seq);
  }

  private String greetingOn(LocalDate date) {
    return jdbc.queryForObject(
        "SELECT greeting_text FROM daily_greeting WHERE greeting_date = ?", String.class, java.sql.Date.valueOf(date));
  }

  private String reportSummary(LocalDate date) {
    return jdbc.queryForObject(
        "SELECT summary FROM daily_report WHERE business_date = ?", String.class, java.sql.Date.valueOf(date));
  }

  private String reportAttention(LocalDate date) {
    return jdbc.queryForObject(
        "SELECT attention_items::text FROM daily_report WHERE business_date = ?", String.class, java.sql.Date.valueOf(date));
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
            .content("{\"pairingCode\":\"" + code + "\",\"deviceId\":\"r4p2-" + UUID.randomUUID()
                + "\",\"deviceName\":\"iPad\"}"))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode data = mapper.readTree(bound.getResponse().getContentAsString()).path("data");
    return new Device(data.path("deviceToken").asText(), data.path("deviceBindingId").asText());
  }

  private record Session(Cookie cookie, String csrf) {}
  private record Device(String token, String bindingId) {}
}
