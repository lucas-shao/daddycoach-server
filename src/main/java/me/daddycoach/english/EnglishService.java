package me.daddycoach.english;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import me.daddycoach.ai.AIAdapter;
import me.daddycoach.ai.AIResult;
import me.daddycoach.ai.AIStatus;
import me.daddycoach.ai.AITask;
import me.daddycoach.ai.AITaskType;
import me.daddycoach.audit.AuditService;
import me.daddycoach.auth.AuthService;
import me.daddycoach.checkin.CheckInService;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Jsons;
import me.daddycoach.common.Times;
import me.daddycoach.common.Ulids;
import me.daddycoach.media.MediaService;
import me.daddycoach.security.AuthPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EnglishService {
  private final JdbcTemplate jdbc;
  private final Jsons jsons;
  private final Clock clock;
  private final AIAdapter aiAdapter;
  private final MediaService mediaService;
  private final CheckInService checkInService;
  private final AuditService auditService;

  public EnglishService(JdbcTemplate jdbc, Jsons jsons, Clock clock, AIAdapter aiAdapter,
                        MediaService mediaService, CheckInService checkInService, AuditService auditService) {
    this.jdbc = jdbc;
    this.jsons = jsons;
    this.clock = clock;
    this.aiAdapter = aiAdapter;
    this.mediaService = mediaService;
    this.checkInService = checkInService;
    this.auditService = auditService;
  }

  public Map<String, Object> phrases(AuthPrincipal principal, Integer limit, String excludeParam, List<String> excludeValues) {
    AuthService.requireDevice(principal);
    int size = limit == null ? 5 : Math.min(30, Math.max(1, limit));
    Set<String> exclude = new LinkedHashSet<>();
    addTokens(exclude, excludeParam);
    if (excludeValues != null) {
      for (String value : excludeValues) {
        addTokens(exclude, value);
      }
    }
    List<Map<String, Object>> rows;
    if (exclude.isEmpty()) {
      rows = jdbc.queryForList(
          "SELECT id, text, meaning FROM english_phrase WHERE active = true ORDER BY id LIMIT ?", size);
    } else {
      List<Object> args = new ArrayList<>(exclude);
      args.add(size);
      rows = jdbc.queryForList(
          "SELECT id, text, meaning FROM english_phrase WHERE active = true AND id NOT IN ("
              + String.join(",", java.util.Collections.nCopies(exclude.size(), "?"))
              + ") ORDER BY id LIMIT ?",
          args.toArray());
    }
    return Map.of("items", rows);
  }

  @Transactional
  public Map<String, Object> createSession(AuthPrincipal principal, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    String source = body.get("source") == null ? "manual" : String.valueOf(body.get("source"));
    if (!List.of("phrase", "recognition", "manual", "photo", "album").contains(source)) {
      throw ApiException.validation("请选择短句、识别结果或手动输入", List.of());
    }
    String text = blankToNull(body.get("text"));
    String phraseId = blankToNull(body.get("phraseId"));
    String recognitionId = blankToNull(body.get("recognitionId"));
    if ("phrase".equals(source)) {
      if (phraseId == null) {
        throw ApiException.validation("请选择一条短句", List.of());
      }
      List<Map<String, Object>> phrases = jdbc.queryForList(
          "SELECT * FROM english_phrase WHERE id = ? AND active = true", phraseId);
      if (phrases.isEmpty()) {
        throw ApiException.notFound();
      }
      text = String.valueOf(phrases.getFirst().get("text"));
    } else if ("recognition".equals(source) || "photo".equals(source) || "album".equals(source)) {
      if (recognitionId == null) {
        throw ApiException.validation("请先确认识别内容", List.of());
      }
      List<Map<String, Object>> recs = jdbc.queryForList(
          "SELECT * FROM recognition WHERE id = ? AND child_id = ?", recognitionId, principal.childId());
      if (recs.isEmpty()) {
        throw ApiException.notFound();
      }
      if (text == null) {
        text = recs.getFirst().get("confirmed_text") == null ? null : String.valueOf(recs.getFirst().get("confirmed_text"));
      }
    }
    if (text == null || text.isBlank()) {
      throw ApiException.validation("请提供要跟读的英文", List.of());
    }
    if (text.length() > 500) {
      throw ApiException.validation("一次练习请不要超过 500 个字符", List.of());
    }
    String accent = jdbc.queryForObject(
        "SELECT english_accent FROM child_profile WHERE id = ?", String.class, principal.childId());
    LocalDate today = Times.businessDate(clock);
    String sessionId = Ulids.next();
    List<String> sentences = splitSentences(text);
    jdbc.update(
        """
        INSERT INTO english_practice_session (id, child_id, business_date, source, recognition_id, confirmed_text, sentences, accent)
        VALUES (?,?,?,?,?,?,?::jsonb,?)
        """,
        sessionId, principal.childId(), java.sql.Date.valueOf(today), source, recognitionId, text, jsons.write(sentences),
        accent == null ? "en-US" : accent);
    List<Map<String, Object>> targets = new ArrayList<>();
    int order = 1;
    for (String sentence : sentences) {
      String targetId = Ulids.next();
      String type = wordCount(sentence) <= 1 ? "word" : "sentence";
      jdbc.update(
          """
          INSERT INTO english_target (id, session_id, text, target_type, sentence_key, target_order, phonetic)
          VALUES (?,?,?,?,?,?,?)
          """,
          targetId, sessionId, sentence, type, Hashes.sha256Hex(sentence.toLowerCase(Locale.ROOT)), order, null);
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("id", targetId);
      view.put("order", order);
      view.put("text", sentence);
      view.put("targetType", type);
      view.put("phonetic", null);
      targets.add(view);
      order++;
    }
    Map<String, Object> session = new LinkedHashMap<>();
    session.put("id", sessionId);
    session.put("accent", accent == null ? "en-US" : accent);
    session.put("confirmedText", text);
    return Map.of("session", session, "targets", targets);
  }

  public Map<String, Object> getSession(AuthPrincipal principal, String id) {
    AuthService.requireDevice(principal);
    Map<String, Object> session = loadSession(principal.childId(), id);
    List<Map<String, Object>> targets = jdbc.queryForList(
        "SELECT * FROM english_target WHERE session_id = ? ORDER BY target_order", id);
    List<Map<String, Object>> targetViews = new ArrayList<>();
    for (Map<String, Object> target : targets) {
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("id", target.get("id"));
      view.put("order", target.get("target_order"));
      view.put("text", target.get("text"));
      view.put("targetType", target.get("target_type"));
      view.put("phonetic", target.get("phonetic"));
      List<Map<String, Object>> attempts = jdbc.queryForList(
          "SELECT * FROM english_attempt WHERE target_id = ? ORDER BY submitted_at DESC LIMIT 1",
          target.get("id"));
      view.put("latestAttempt", attempts.isEmpty() ? null : attemptView(attempts.getFirst(), false));
      Integer valid = jdbc.queryForObject(
          "SELECT COUNT(*) FROM english_attempt WHERE target_id = ? AND validity = 'valid'",
          Integer.class, target.get("id"));
      view.put("practiced", valid != null && valid > 0);
      targetViews.add(view);
    }
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("session", Map.of(
        "id", session.get("id"),
        "accent", session.get("accent"),
        "confirmedText", session.get("confirmed_text"),
        "source", session.get("source"),
        "businessDate", String.valueOf(session.get("business_date"))));
    data.put("targets", targetViews);
    return data;
  }

  @Transactional
  public Map<String, Object> attempt(AuthPrincipal principal, String sessionId, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    loadSession(principal.childId(), sessionId);
    String targetId = blankToNull(body.get("targetId"));
    if (targetId == null) {
      throw ApiException.validation("请选择要跟读的句子", List.of());
    }
    List<Map<String, Object>> targets = jdbc.queryForList(
        "SELECT * FROM english_target WHERE id = ? AND session_id = ?", targetId, sessionId);
    if (targets.isEmpty()) {
      throw ApiException.notFound();
    }
    Map<String, Object> target = targets.getFirst();
    String recordingId = blankToNull(body.get("recordingMediaId"));
    int durationMs = body.get("durationMs") == null ? 0 : ((Number) body.get("durationMs")).intValue();
    String recognized = body.get("recognizedText") == null ? "" : String.valueOf(body.get("recognizedText"));
    boolean trusted = Boolean.TRUE.equals(body.get("wordConfidencesTrusted"));
    Integer accuracy = null;
    if (trusted && body.get("accuracy") instanceof Number n) {
      accuracy = Math.max(0, Math.min(100, n.intValue()));
    }
    if (recordingId != null) {
      Map<String, Object> media = mediaService.load(recordingId);
      if (!principal.familyId().equals(media.get("family_id"))
          || !"ENGLISH_ATTEMPT_RECORDING".equals(media.get("purpose"))) {
        throw ApiException.forbidden("MEDIA_NOT_ACCESSIBLE", "这份内容现在不能打开");
      }
      Instant created = media.get("created_at") instanceof java.sql.Timestamp ts
          ? ts.toInstant() : clock.instant();
      jdbc.update("UPDATE media_asset SET expires_at = ?, updated_at = now() WHERE id = ?",
          java.sql.Timestamp.from(created.plus(7, ChronoUnit.DAYS)), recordingId);
    }
    String targetText = String.valueOf(target.get("text"));
    String validity = validity(durationMs, recognized, targetText);
    boolean valid = "valid".equals(validity);
    List<Map<String, Object>> comparison = comparison(targetText, recognized, body.get("alignment"));
    List<Map<String, Object>> focusWords = List.of();
    String feedback = valid ? "我们再听一遍，然后一起慢慢读。" : "这段录音还不能用来练习，请再试一次。";
    Map<String, Object> ai = Map.of("status", "ok");
    if (valid) {
      AIResult<Map<String, Object>> result = runFeedback(targetText, recognized, comparison);
      if (result.status() == AIStatus.OK && result.value() != null) {
        if (result.value().get("focusWords") instanceof List<?> list) {
          focusWords = sanitizeFocus(list);
        }
        if (result.value().get("feedback") != null) {
          feedback = String.valueOf(result.value().get("feedback"));
        }
        if (result.value().get("comparison") instanceof List<?> list && !list.isEmpty()) {
          comparison = sanitizeComparison(list, comparison);
        }
      } else {
        ai = Map.of(
            "status", "degraded",
            "reason", result.failure() == null ? "AI_UNAVAILABLE" : result.failure().name());
        focusWords = fallbackFocus(comparison);
      }
    }
    boolean sentence = "sentence".equals(target.get("target_type"));
    boolean counts = valid && sentence;
    String attemptId = Ulids.next();
    LocalDate today = Times.businessDate(clock);
    jdbc.update(
        """
        INSERT INTO english_attempt
          (id, target_id, child_id, business_date, recording_id, duration_ms, recognized_text, alignment, validity,
           accuracy, focus_words, feedback, ai_status, counts_toward_plan)
        VALUES (?,?,?,?,?,?,?,?::jsonb,?,?,?::jsonb,?,?,?)
        """,
        attemptId, targetId, principal.childId(), java.sql.Date.valueOf(today), recordingId, durationMs, recognized,
        jsons.write(body.get("alignment") == null ? comparison : body.get("alignment")),
        validity, trusted ? accuracy : null, jsons.write(focusWordNames(focusWords)), feedback,
        String.valueOf(ai.get("status")), counts);
    persistFocus(attemptId, focusWords);
    Map<String, Object> checkIn = checkInService.recompute(principal.childId(), today);
    Map<String, Object> attempt = new LinkedHashMap<>();
    attempt.put("id", attemptId);
    attempt.put("validity", validity);
    attempt.put("accuracy", trusted ? accuracy : null);
    attempt.put("recognizedText", recognized);
    attempt.put("comparison", comparison);
    attempt.put("focusWords", focusWords);
    attempt.put("feedback", feedback);
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("attempt", attempt);
    data.put("countsTowardPlan", counts);
    data.put("checkIn", checkIn);
    data.put("ai", ai);
    return data;
  }

  @Transactional
  public void deleteRecording(AuthPrincipal principal, String attemptId) {
    AuthService.requireDadOrDevice(principal);
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM english_attempt WHERE id = ? AND child_id = ?", attemptId, principal.childId());
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    Map<String, Object> attempt = rows.getFirst();
    Object recordingId = attempt.get("recording_id");
    if (recordingId != null) {
      try {
        Map<String, Object> media = mediaService.load(String.valueOf(recordingId));
        mediaService.markDeleted(String.valueOf(recordingId), media);
      } catch (ApiException ignored) {
        // already gone
      }
    }
    jdbc.update("UPDATE english_attempt SET recording_id = NULL WHERE id = ?", attemptId);
    auditService.record(principal, "DELETE_RECORDING", "english_attempt", attemptId);
  }

  private Map<String, Object> loadSession(String childId, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM english_practice_session WHERE id = ? AND child_id = ? AND deleted_at IS NULL",
        id, childId);
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    return rows.getFirst();
  }

  private String validity(int durationMs, String recognized, String target) {
    if (durationMs < 500) {
      return "too_short";
    }
    if (recognized == null || recognized.isBlank()) {
      return "silent";
    }
    String rec = recognized.trim().toLowerCase(Locale.ROOT);
    if (rec.matches(".*[^a-zA-Z0-9 '\\-.,?!].*") && rec.replaceAll("[^a-z]", "").length() < 2) {
      return "noise";
    }
    Set<String> targetWords = tokens(target);
    Set<String> recWords = tokens(recognized);
    if (targetWords.isEmpty()) {
      return "mismatch";
    }
    long overlap = recWords.stream().filter(targetWords::contains).count();
    if (overlap == 0 && recWords.size() >= 2) {
      return "mismatch";
    }
    return "valid";
  }

  private List<Map<String, Object>> comparison(String target, String recognized, Object alignment) {
    if (alignment instanceof List<?> list && !list.isEmpty()) {
      return sanitizeComparison(list, List.of());
    }
    List<String> t = new ArrayList<>(tokens(target));
    List<String> r = new ArrayList<>(tokens(recognized));
    List<Map<String, Object>> items = new ArrayList<>();
    int n = Math.max(t.size(), r.size());
    List<String> tList = new ArrayList<>(tokensOrdered(target));
    List<String> rList = new ArrayList<>(tokensOrdered(recognized));
    n = Math.max(tList.size(), rList.size());
    for (int i = 0; i < n; i++) {
      String tw = i < tList.size() ? tList.get(i) : "";
      String rw = i < rList.size() ? rList.get(i) : "";
      Map<String, Object> item = new LinkedHashMap<>();
      item.put("target", tw);
      item.put("recognized", rw);
      item.put("match", !tw.isBlank() && tw.equalsIgnoreCase(rw));
      items.add(item);
    }
    return items;
  }

  @SuppressWarnings("unchecked")
  private AIResult<Map<String, Object>> runFeedback(String target, String recognized, List<Map<String, Object>> comparison) {
    String prompt = "ENGLISH_FEEDBACK target=" + target + " recognized=" + recognized + " comparison=" + jsons.write(comparison);
    AITask<Map> task = new AITask<>(AITaskType.ENGLISH_FEEDBACK, prompt, List.of(), Map.class, "{}",
        Instant.now().plusSeconds(30), AITask.Priority.FOREGROUND);
    return (AIResult<Map<String, Object>>) (AIResult<?>) aiAdapter.run(task);
  }

  private List<Map<String, Object>> sanitizeFocus(List<?> list) {
    List<Map<String, Object>> out = new ArrayList<>();
    for (Object item : list) {
      if (out.size() >= 3) {
        break;
      }
      if (item instanceof Map<?, ?> map) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("word", map.get("word"));
        view.put("position", map.get("position"));
        view.put("suggestion", map.get("suggestion"));
        out.add(view);
      } else if (item != null) {
        out.add(Map.of("word", String.valueOf(item), "position", out.size(), "suggestion", "再听一遍 " + item));
      }
    }
    return out;
  }

  private List<Map<String, Object>> sanitizeComparison(List<?> list, List<Map<String, Object>> fallback) {
    List<Map<String, Object>> out = new ArrayList<>();
    for (Object item : list) {
      if (item instanceof Map<?, ?> map) {
        Map<String, Object> view = new LinkedHashMap<>();
        Object target = map.get("target");
        Object recognized = map.get("recognized");
        view.put("target", target);
        view.put("recognized", recognized);
        boolean match = Boolean.TRUE.equals(map.get("match"))
            || (target != null && recognized != null && String.valueOf(target).equalsIgnoreCase(String.valueOf(recognized)));
        view.put("match", match);
        out.add(view);
      }
    }
    return out.isEmpty() ? fallback : out;
  }

  private List<Map<String,Object>> fallbackFocus(List<Map<String, Object>> comparison) {
    List<Map<String, Object>> focus = new ArrayList<>();
    int pos = 0;
    for (Map<String, Object> item : comparison) {
      if (focus.size() >= 3) {
        break;
      }
      if (!Boolean.TRUE.equals(item.get("match")) && item.get("target") != null && !String.valueOf(item.get("target")).isBlank()) {
        focus.add(Map.of("word", item.get("target"), "position", pos, "suggestion", "再听一遍 " + item.get("target")));
      }
      pos++;
    }
    return focus;
  }

  private List<String> focusWordNames(List<Map<String, Object>> focusWords) {
    return focusWords.stream().map(f -> String.valueOf(f.get("word"))).toList();
  }

  private void persistFocus(String attemptId, List<Map<String, Object>> focusWords) {
    int pos = 0;
    for (Map<String, Object> word : focusWords) {
      jdbc.update(
          """
          INSERT INTO english_word_feedback (id, attempt_id, word, position, issue_type, suggestion)
          VALUES (?,?,?,?,?,?)
          """,
          Ulids.next(), attemptId, String.valueOf(word.get("word")),
          word.get("position") instanceof Number n ? n.intValue() : pos,
          "mismatch", word.get("suggestion") == null ? null : String.valueOf(word.get("suggestion")));
      pos++;
    }
  }

  private Map<String, Object> attemptView(Map<String, Object> row, boolean trusted) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("id", row.get("id"));
    view.put("validity", row.get("validity"));
    view.put("accuracy", trusted ? row.get("accuracy") : null);
    view.put("recognizedText", row.get("recognized_text"));
    view.put("alignment", jsons.parse(row.get("alignment")));
    view.put("focusWords", jsons.parse(row.get("focus_words")));
    view.put("feedback", row.get("feedback"));
    view.put("recordingMediaId", row.get("recording_id"));
    return view;
  }

  private List<String> splitSentences(String text) {
    String[] parts = text.trim().split("(?<=[.!?])\\s+");
    List<String> sentences = new ArrayList<>();
    for (String part : parts) {
      if (!part.isBlank()) {
        sentences.add(part.trim());
      }
    }
    if (sentences.isEmpty()) {
      sentences.add(text.trim());
    }
    return sentences;
  }

  private int wordCount(String text) {
    return tokensOrdered(text).size();
  }

  private Set<String> tokens(String text) {
    return new LinkedHashSet<>(tokensOrdered(text));
  }

  private List<String> tokensOrdered(String text) {
    if (text == null) {
      return List.of();
    }
    List<String> words = new ArrayList<>();
    for (String part : text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9' ]", " ").split("\\s+")) {
      if (!part.isBlank()) {
        words.add(part);
      }
    }
    return words;
  }

  private void addTokens(Set<String> values, String raw) {
    if (raw == null || raw.isBlank()) {
      return;
    }
    for (String part : raw.split(",")) {
      if (!part.isBlank()) {
        values.add(part.trim());
      }
    }
  }

  private String blankToNull(Object value) {
    if (value == null) {
      return null;
    }
    String s = String.valueOf(value);
    return s.isBlank() || "null".equals(s) ? null : s;
  }
}
