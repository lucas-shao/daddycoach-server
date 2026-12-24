package me.daddycoach.math;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import me.daddycoach.ai.AIAdapter;
import me.daddycoach.ai.AIResult;
import me.daddycoach.ai.AIStatus;
import me.daddycoach.ai.AITask;
import me.daddycoach.ai.AITaskType;
import me.daddycoach.auth.AuthService;
import me.daddycoach.checkin.CheckInService;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Jsons;
import me.daddycoach.common.Times;
import me.daddycoach.common.Ulids;
import me.daddycoach.security.AuthPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MathService {
  private final JdbcTemplate jdbc;
  private final Jsons jsons;
  private final Clock clock;
  private final AIAdapter aiAdapter;
  private final CheckInService checkInService;

  public MathService(JdbcTemplate jdbc, Jsons jsons, Clock clock, AIAdapter aiAdapter, CheckInService checkInService) {
    this.jdbc = jdbc;
    this.jsons = jsons;
    this.clock = clock;
    this.aiAdapter = aiAdapter;
    this.checkInService = checkInService;
  }

  @Transactional
  public Map<String, Object> createSession(AuthPrincipal principal, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    String recognitionId = blankToNull(body.get("recognitionId"));
    String questionText = blankToNull(body.get("questionText"));
    if (recognitionId != null) {
      Map<String, Object> rec = loadRecognition(principal.childId(), recognitionId);
      if (rec.get("confirmed_at") == null && !"confirmed".equals(rec.get("status"))) {
        throw ApiException.conflict("STATE_CONFLICT", "请先确认识别内容", null);
      }
      if (questionText == null) {
        questionText = rec.get("confirmed_text") == null ? null : String.valueOf(rec.get("confirmed_text"));
      }
    }
    if (questionText == null || questionText.isBlank()) {
      throw ApiException.validation("请提供已确认的题目或手动输入题目", List.of());
    }
    String replacesId = blankToNull(body.get("replacesSessionId"));
    boolean switchConfirmed = Boolean.TRUE.equals(body.get("switchConfirmed"));
    Map<String, Object> replaced = null;
    if (replacesId != null) {
      replaced = loadSession(principal.childId(), replacesId);
      if ("IN_PROGRESS".equals(replaced.get("status")) && progressedPastStep1(replaced) && !switchConfirmed) {
        throw ApiException.conflict("STATE_CONFLICT", "要换一道新题吗？刚才这道题会自动帮你保存",
            Map.of("requiresConfirm", true, "message", "要换一道新题吗？刚才这道题会自动帮你保存"));
      }
    }
    LocalDate today = Times.businessDate(clock);
    String sessionId = Ulids.next();
    Map<String, Object> solution = MathBank.solutionFor(questionText);
    jdbc.update(
        """
        INSERT INTO math_session (id, child_id, business_date, recognition_id, question_text, status, stage, solution)
        VALUES (?,?,?,?,?,'IN_PROGRESS','think',?::jsonb)
        """,
        sessionId, principal.childId(), java.sql.Date.valueOf(today), recognitionId, questionText, jsons.write(solution));
    if (replaced != null) {
      jdbc.update("UPDATE math_session SET replaced_by_session_id = ?, updated_at = now() WHERE id = ?",
          sessionId, replaced.get("id"));
    }
    archiveSessionIfNeeded(principal.childId(), loadSession(principal.childId(), sessionId), today, false);
    Map<String, Object> session = loadSession(principal.childId(), sessionId);
    Map<String, Object> turn = generateTurn(session, "answer", null, 1);
    persistTurn(sessionId, 1, "ask", "text", null, turn, true);
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("session", sessionView(loadSession(principal.childId(), sessionId), false));
    data.put("turn", publicTurn(turn));
    data.put("ai", turn.remove("_ai"));
    if (replaced != null) {
      data.put("replacedSession", Map.of(
          "id", replaced.get("id"),
          "status", "IN_PROGRESS",
          "stage", replaced.get("stage")));
    }
    return data;
  }

  public Map<String, Object> getSession(AuthPrincipal principal, String id) {
    AuthService.requireDevice(principal);
    Map<String, Object> session = loadSession(principal.childId(), id);
    boolean unlocked = session.get("unlocked_at") != null;
    Map<String, Object> data = sessionView(session, unlocked);
    data.put("turns", turns(id, unlocked));
    data.put("variants", publicVariantsForSession(id));
    if (unlocked) {
      data.put("solution", jsonMap(session.get("solution")));
    }
    return data;
  }

  public List<Map<String, Object>> publicVariantsForSession(String sessionId) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        """
        SELECT * FROM math_practice_variant
        WHERE source_session_id = ? AND deleted_at IS NULL
        ORDER BY created_at
        """,
        sessionId);
    return rows.stream().map(this::variantPublic).toList();
  }

  public Map<String, Object> listSessions(AuthPrincipal principal, String status, String date) {
    AuthService.requireDevice(principal);
    LocalDate d = date == null ? Times.businessDate(clock) : LocalDate.parse(date);
    String st = status == null ? "IN_PROGRESS" : status;
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM math_session WHERE child_id = ? AND business_date = ? AND status = ? ORDER BY updated_at DESC",
        principal.childId(), java.sql.Date.valueOf(d), st);
    List<Map<String, Object>> items = new ArrayList<>();
    for (Map<String, Object> row : rows) {
      items.add(sessionView(row, row.get("unlocked_at") != null));
    }
    return Map.of("items", items);
  }

  @Transactional
  public Map<String, Object> turn(AuthPrincipal principal, String id, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    Map<String, Object> session = loadSession(principal.childId(), id);
    checkVersion(session, body);
    if (!"IN_PROGRESS".equals(session.get("status"))) {
      throw ApiException.conflict("STATE_CONFLICT", "这道题已经结束了", Map.of("allowedActions", List.of()));
    }
    String action = String.valueOf(body.getOrDefault("action", "answer"));
    String source = body.get("source") == null ? "text" : String.valueOf(body.get("source"));
    if (!List.of("text", "voice_on_device", "choice").contains(source)) {
      source = "text";
    }
    String text = body.get("text") == null ? null : String.valueOf(body.get("text"));
    String optionId = body.get("optionId") == null ? null : String.valueOf(body.get("optionId"));
    if ((text == null || text.isBlank()) && optionId != null) {
      text = optionId;
    }
    boolean unlocked = session.get("unlocked_at") != null;
    int validAttempts = ((Number) session.get("valid_attempts")).intValue();
    int hintLevel = ((Number) session.get("hint_level")).intValue();
    int guideRounds = ((Number) session.get("guide_rounds")).intValue();
    boolean declaredStuck = Boolean.TRUE.equals(session.get("declared_stuck"));
    String stage = String.valueOf(session.get("stage"));
    List<String> completed = jsons.stringList(String.valueOf(session.get("completed_steps")));

    boolean valid = true;
    if (List.of("answer", "ask", "final_answer").contains(action) && MathAnswers.blank(text) && optionId == null) {
      valid = false;
    }
    if (valid && duplicateInvalid(id, action, text)) {
      valid = false;
    }

    if ("view_solution".equals(action)) {
      if (canUnlockView(session) || unlocked) {
        return unlockInternal(principal, session, "two_attempts_then_view");
      }
    }

    if ("final_answer".equals(action) && valid) {
      String expected = MathBank.expectedAnswer(String.valueOf(session.get("question_text")));
      Map<String, Object> stored = jsonMap(session.get("solution"));
      if (stored.get("finalAnswer") != null) {
        expected = String.valueOf(stored.get("finalAnswer"));
      }
      if (!MathAnswers.numericEquals(text, expected)) {
        archiveSessionIfNeeded(principal.childId(), session, Times.businessDate(clock), false);
      }
      if (MathAnswers.numericEquals(text, expected)) {
        jdbc.update(
            "UPDATE math_session SET valid_attempts = valid_attempts + 1, unlocked_at = now(), unlock_reason = 'independent_correct', stage = 'explain', version = version + 1, updated_at = now() WHERE id = ?",
            id);
        Map<String, Object> turn = Map.of(
            "stage", "explain",
            "question", "你已经自己做出来了，要看看完整拆解吗？",
            "feedback", "这次你自己解决了！",
            "hintLevel", hintLevel,
            "allowedActions", List.of("view_solution"));
        persistTurn(id, nextTurnNo(id), action, source, text, turn, true);
        archiveSessionIfNeeded(principal.childId(), loadSession(principal.childId(), id), Times.businessDate(clock), true);
        return turnResponse(principal, id, turn, Map.of("status", "ok"), true);
      }
    }

    if (valid) {
      if ("answer".equals(action) || "final_answer".equals(action) || "ask".equals(action)) {
        validAttempts++;
      }
      if ("hint".equals(action)) {
        hintLevel = Math.min(3, hintLevel + 1);
      }
      if ("dont_know".equals(action)) {
        declaredStuck = true;
        guideRounds++;
        hintLevel = Math.min(3, Math.max(hintLevel, guideRounds));
      }
      if ("think".equals(stage) && ("answer".equals(action) || "dont_know".equals(action) || "hint".equals(action))) {
        if (!completed.contains("think")) {
          completed = new ArrayList<>(completed);
          completed.add("think");
        }
        stage = "try";
      }
    }

    jdbc.update(
        """
        UPDATE math_session SET stage=?, completed_steps=?::jsonb, hint_level=?, valid_attempts=?, guide_rounds=?,
          declared_stuck=?, ai_turns=ai_turns+1, version=version+1, updated_at=now()
        WHERE id=?
        """,
        stage, jsons.write(completed), hintLevel, validAttempts, guideRounds, declaredStuck, id);
    Map<String, Object> updated = loadSession(principal.childId(), id);
    Map<String, Object> generated = generateTurn(updated, action, text, hintLevel);
    persistTurn(id, nextTurnNo(id), action, source, text, generated, valid);
    Object ai = generated.remove("_ai");
    return turnResponse(principal, id, generated, ai, updated.get("unlocked_at") != null);
  }

  @Transactional
  public Map<String, Object> unlock(AuthPrincipal principal, String id, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    Map<String, Object> session = loadSession(principal.childId(), id);
    checkVersion(session, body);
    if (session.get("unlocked_at") != null) {
      return unlockPayload(session, String.valueOf(session.get("unlock_reason")));
    }
    String intent = String.valueOf(body.getOrDefault("intent", "view_solution"));
    if ("walkthrough".equals(intent)) {
      if (!canUnlockWalkthrough(session)) {
        throw ApiException.conflict("STATE_CONFLICT", "还需要再想一想",
            Map.of("allowedActions", List.of("answer", "hint", "dont_know", "ask")));
      }
      return unlockInternal(principal, session, "guided_then_walkthrough");
    }
    if (!canUnlockView(session) && !"independent_correct".equals(session.get("unlock_reason"))) {
      throw ApiException.conflict("STATE_CONFLICT", "还需要再想一想",
          Map.of("allowedActions", List.of("answer", "hint", "dont_know", "ask")));
    }
    String reason = session.get("unlocked_at") != null ? String.valueOf(session.get("unlock_reason")) : "two_attempts_then_view";
    if (((Number) session.get("valid_attempts")).intValue() >= 2) {
      reason = "two_attempts_then_view";
    }
    return unlockInternal(principal, session, reason);
  }

  @Transactional
  public Map<String, Object> variants(AuthPrincipal principal, String sessionId) {
    AuthService.requireDevice(principal);
    Map<String, Object> session = loadSession(principal.childId(), sessionId);
    List<Map<String, Object>> existing = jdbc.queryForList(
        "SELECT * FROM math_practice_variant WHERE source_session_id = ? AND origin = 'instant' ORDER BY created_at",
        sessionId);
    if (!existing.isEmpty()) {
      return Map.of("items", existing.stream().map(this::variantPublic).toList(), "ai", Map.of("status", "ok"));
    }
    AIResult<Map<String, Object>> result = runAi(AITaskType.VARIANT_GENERATE, "session=" + sessionId);
    List<Map<String, Object>> created = new ArrayList<>();
    String mistakeId = mistakeIdForSession(principal.childId(), sessionId);
    if (result.status() == AIStatus.OK && result.value() != null && result.value().get("items") instanceof List<?> items) {
      for (Object item : items) {
        if (item instanceof Map<?, ?> map) {
          created.add(insertVariant(principal.childId(), sessionId, mistakeId, "instant", cast(map), false));
        }
      }
    }
    if (created.isEmpty()) {
      for (Map<String, Object> backup : MathBank.backups()) {
        created.add(insertVariant(principal.childId(), sessionId, mistakeId, "instant", backup, true));
        if (created.size() >= 2) {
          break;
        }
      }
      jdbc.update("UPDATE math_session SET stage = 'variants', status = 'COMPLETED', version = version + 1, updated_at = now() WHERE id = ?",
          sessionId);
      archiveSessionIfNeeded(principal.childId(), loadSession(principal.childId(), sessionId), Times.businessDate(clock), false);
      linkMistakeToSessionVariants(principal.childId(), sessionId);
      if (created.isEmpty()) {
        return Map.of("items", List.of(), "ai", Map.of("status", "degraded", "reason",
            result.failure() == null ? "AI_UNAVAILABLE" : result.failure().name(), "retryable", true));
      }
      return Map.of("items", created.stream().map(this::variantPublic).toList(),
          "ai", Map.of("status", result.status() == AIStatus.OK ? "ok" : "degraded",
              "reason", result.failure() == null ? null : result.failure().name(), "retryable", true));
    }
    jdbc.update("UPDATE math_session SET stage = 'variants', status = 'COMPLETED', version = version + 1, updated_at = now() WHERE id = ?",
        sessionId);
    archiveSessionIfNeeded(principal.childId(), loadSession(principal.childId(), sessionId), Times.businessDate(clock), false);
    linkMistakeToSessionVariants(principal.childId(), sessionId);
    return Map.of("items", created.stream().map(this::variantPublic).toList(), "ai", Map.of("status", "ok"));
  }

  @Transactional
  public Map<String, Object> dailyPractice(AuthPrincipal principal) {
    AuthService.requireDevice(principal);
    LocalDate today = Times.businessDate(clock);
    List<Map<String, Object>> existing = jdbc.queryForList(
        """
        SELECT * FROM math_practice_variant
        WHERE child_id = ? AND origin = 'daily' AND created_at >= ?
        ORDER BY created_at DESC LIMIT 1
        """,
        principal.childId(), java.sql.Timestamp.from(Times.startOfDay(today)));
    Map<String, Object> variant;
    if (!existing.isEmpty()) {
      variant = existing.getFirst();
    } else {
      AIResult<Map<String, Object>> result = runAi(AITaskType.VARIANT_GENERATE, "daily");
      Map<String, Object> spec = MathBank.daily();
      if (result.status() == AIStatus.OK && result.value() != null && result.value().get("items") instanceof List<?> items
          && !items.isEmpty() && items.getFirst() instanceof Map<?, ?> map) {
        spec = cast(map);
      }
      variant = insertVariant(principal.childId(), null, null, "daily", spec, result.status() != AIStatus.OK);
    }
    return Map.of("variant", variantPublic(variant));
  }

  @Transactional
  public Map<String, Object> attempt(AuthPrincipal principal, String variantId, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    Map<String, Object> variant = loadVariant(principal.childId(), variantId);
    String answer = body.get("answer") == null ? "" : String.valueOf(body.get("answer"));
    boolean hintUsed = Boolean.TRUE.equals(body.get("hintUsed")) || hintUsed(variantId);
    String challengeId = blankToNull(body.get("challengeId"));
    LocalDate today = Times.businessDate(clock);
    Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM math_attempt WHERE variant_id = ?", Integer.class, variantId);
    int attemptNo = (total == null ? 0 : total) + 1;
    Map<String, Object> spec = jsonMap(variant.get("answer_spec"));
    String expected = String.valueOf(spec.getOrDefault("answer", spec.getOrDefault("value", "")));
    String unit = variant.get("unit") == null ? null : String.valueOf(variant.get("unit"));
    String verdict;
    boolean unitIssue = false;
    if (MathAnswers.blank(answer) || !MathAnswers.looksNumeric(answer)) {
      verdict = "invalid";
    } else if (MathAnswers.numericEquals(answer, expected)) {
      verdict = "correct";
      unitIssue = MathAnswers.unitMissing(answer, unit);
    } else {
      verdict = "incorrect";
    }
    boolean valid = !"invalid".equals(verdict) && !"uncertain".equals(verdict);
    Integer validCount = jdbc.queryForObject(
        "SELECT COUNT(*) FROM math_attempt WHERE variant_id = ? AND verdict IN ('correct','incorrect')",
        Integer.class, variantId);
    boolean firstValid = valid && (validCount == null || validCount == 0);
    String attemptId = Ulids.next();
    jdbc.update(
        """
        INSERT INTO math_attempt (id, variant_id, child_id, business_date, answer, attempt_no, hint_used, verdict, is_first_valid, challenge_id)
        VALUES (?,?,?,?,?,?,?,?,?,?)
        """,
        attemptId, variantId, principal.childId(), java.sql.Date.valueOf(today), answer, attemptNo, hintUsed, verdict, firstValid, challengeId);

    Integer wrong = jdbc.queryForObject(
        "SELECT COUNT(*) FROM math_attempt WHERE variant_id = ? AND verdict = 'incorrect'", Integer.class, variantId);
    boolean canView = wrong != null && wrong >= 2;
    variant = attachMistake(principal.childId(), variant);
    Map<String, Object> masteryChange = updateMastery(principal.childId(), variant, verdict, firstValid, hintUsed, today);
    Map<String, Object> challenge = null;
    if (challengeId != null && valid) {
      jdbc.update(
          "UPDATE daily_challenge SET status = 'completed', first_attempt_id = COALESCE(first_attempt_id, ?), completed_at = COALESCE(completed_at, now()) WHERE id = ? AND child_id = ?",
          attemptId, challengeId, principal.childId());
      challenge = Map.of("id", challengeId, "status", "completed");
    }
    if (firstValid && "incorrect".equals(verdict)) {
      archiveMistake(principal.childId(), variant, today);
      variant = attachMistake(principal.childId(), loadVariant(principal.childId(), variantId));
      if (masteryChange == null) {
        masteryChange = updateMastery(principal.childId(), variant, verdict, firstValid, hintUsed, today);
      }
    }
    Map<String, Object> checkIn = checkInService.recompute(principal.childId(), today);
    String feedback = switch (verdict) {
      case "correct" -> hintUsed ? "换个思路就做出来啦！" : "这次你自己解决了！";
      case "incorrect" -> canView ? "我们一起看一看这道题怎么拆。" : "再试一次，先看看题目要求什么。";
      case "invalid" -> "请检查一下填写的格式。";
      default -> "这道题需要再确认一下";
    };
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("attempt", Map.of("id", attemptId, "attemptNo", attemptNo, "verdict", verdict, "isFirstValid", firstValid));
    data.put("feedback", feedback);
    data.put("unitIssue", unitIssue);
    data.put("canViewSolution", canView);
    data.put("solution", canView ? jsonMap(variant.get("solution")) : null);
    data.put("masteryChange", masteryChange);
    data.put("challenge", challenge);
    data.put("checkIn", checkIn);
    return data;
  }

  @Transactional
  public Map<String, Object> hint(AuthPrincipal principal, String variantId) {
    AuthService.requireDevice(principal);
    Map<String, Object> variant = loadVariant(principal.childId(), variantId);
    jdbc.update(
        "INSERT INTO math_variant_hint (variant_id, child_id) VALUES (?,?) ON CONFLICT (variant_id) DO NOTHING",
        variantId, principal.childId());
    String hint = variant.get("hint") == null ? "先找出题目里的已知条件。" : String.valueOf(variant.get("hint"));
    return Map.of("hint", hint, "hintUsed", true);
  }

  private Map<String, Object> unlockInternal(AuthPrincipal principal, Map<String, Object> session, String reason) {
    jdbc.update(
        "UPDATE math_session SET unlocked_at = COALESCE(unlocked_at, now()), unlock_reason = COALESCE(unlock_reason, ?), stage = 'explain', version = version + 1, updated_at = now() WHERE id = ?",
        reason, session.get("id"));
    Map<String, Object> unlocked = loadSession(principal.childId(), String.valueOf(session.get("id")));
    if (!"independent_correct".equals(reason)) {
      archiveSessionIfNeeded(principal.childId(), unlocked, Times.businessDate(clock), false);
    }
    return unlockPayload(unlocked, reason);
  }

  private Map<String, Object> unlockPayload(Map<String, Object> session, String reason) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("unlocked", true);
    data.put("unlockReason", session.get("unlock_reason") == null ? reason : session.get("unlock_reason"));
    data.put("solution", jsonMap(session.get("solution")));
    data.put("session", sessionView(session, true));
    return data;
  }

  private Map<String, Object> turnResponse(AuthPrincipal principal, String id, Map<String, Object> turn, Object ai, boolean unlocked) {
    Map<String, Object> session = loadSession(principal.childId(), id);
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("session", sessionView(session, unlocked));
    Map<String, Object> publicTurn = publicTurn(turn);
    if (unlocked && session.get("solution") != null && "view_solution".equals(String.valueOf(turn.get("action")))) {
      publicTurn.put("solution", jsonMap(session.get("solution")));
    }
    data.put("turn", publicTurn);
    data.put("ai", ai == null ? Map.of("status", "ok") : ai);
    data.put("checkIn", checkInService.view(principal.childId(), Times.businessDate(clock)));
    if (unlocked) {
      data.put("solution", jsonMap(session.get("solution")));
    }
    return data;
  }

  private Map<String, Object> generateTurn(Map<String, Object> session, String action, String text, int hintLevel) {
    String prompt = "stage=" + session.get("stage") + " hintLevel=" + hintLevel + " action=" + action
        + " question=" + session.get("question_text");
    AIResult<Map<String, Object>> result = runAi(AITaskType.MATH_GUIDE, prompt);
    Map<String, Object> turn = new LinkedHashMap<>();
    if (result.status() == AIStatus.OK && result.value() != null) {
      turn.putAll(result.value());
      turn.put("_ai", Map.of("status", "ok"));
      if (session.get("solution") == null && result.value().get("solution") != null) {
        jdbc.update("UPDATE math_session SET solution = ?::jsonb WHERE id = ?", jsons.write(result.value().get("solution")), session.get("id"));
      }
    } else {
      turn.put("stage", session.get("stage"));
      turn.put("question", "先看看题目最后要我们求什么？");
      turn.put("hintLevel", hintLevel);
      turn.put("allowedActions", List.of("answer", "ask", "dont_know"));
      turn.put("feedback", "爸爸教练暂时忙，你可以先写下想法。");
      turn.put("_ai", Map.of("status", "degraded",
          "reason", result.failure() == null ? "AI_UNAVAILABLE" : result.failure().name(),
          "retryable", true));
    }
    turn.remove("finalAnswer");
    turn.remove("solution");
    turn.remove("unit");
    return turn;
  }

  private void persistTurn(String sessionId, int turnNo, String action, String source, String text, Map<String, Object> response, boolean valid) {
    Map<String, Object> stored = new LinkedHashMap<>(response);
    stored.remove("_ai");
    stored.remove("finalAnswer");
    stored.remove("solution");
    jdbc.update(
        """
        INSERT INTO math_session_turn (id, session_id, turn_no, action, source, input_text, response, valid)
        VALUES (?,?,?,?,?,?,?::jsonb,?)
        """,
        Ulids.next(), sessionId, turnNo, action, source, text, jsons.write(stored), valid);
  }

  private Map<String, Object> insertVariant(String childId, String sessionId, String mistakeId, String origin,
                                            Map<String, Object> spec, boolean backup) {
    String id = Ulids.next();
    String question = String.valueOf(spec.get("question"));
    String answer = String.valueOf(spec.getOrDefault("answer", spec.get("finalAnswer")));
    String unit = spec.get("unit") == null ? null : String.valueOf(spec.get("unit"));
    Object solution = spec.get("solution") == null ? MathBank.solutionFor(question) : spec.get("solution");
    jdbc.update(
        """
        INSERT INTO math_practice_variant
          (id, child_id, source_session_id, mistake_id, origin, question, answer_spec, solution, hint, unit, knowledge_tags, fingerprint, verified, is_backup, content_expires_at)
        VALUES (?,?,?,?,?,?,?::jsonb,?::jsonb,?,?,?::jsonb,?, true, ?, now() + interval '180 days')
        """,
        id, childId, sessionId, mistakeId, origin, question,
        jsons.write(Map.of("answer", answer, "unit", unit == null ? "" : unit)),
        jsons.write(solution),
        spec.get("hint"),
        unit,
        jsons.write(spec.getOrDefault("knowledgeTags", List.of("平均分"))),
        Hashes.sha256Hex(question),
        backup);
    return jdbc.queryForMap("SELECT * FROM math_practice_variant WHERE id = ?", id);
  }

  private Map<String, Object> variantPublic(Map<String, Object> row) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("id", row.get("id"));
    view.put("question", row.get("question"));
    view.put("unit", row.get("unit"));
    view.put("optional", false);
    return view;
  }

  private Map<String, Object> sessionView(Map<String, Object> session, boolean unlocked) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("id", session.get("id"));
    view.put("status", session.get("status"));
    view.put("stage", session.get("stage"));
    view.put("questionText", session.get("question_text"));
    view.put("hintLevel", session.get("hint_level"));
    view.put("validAttempts", session.get("valid_attempts"));
    view.put("unlocked", unlocked);
    view.put("completedSteps", jsons.stringList(String.valueOf(session.get("completed_steps"))));
    view.put("version", session.get("version"));
    view.put("businessDate", session.get("business_date").toString());
    return view;
  }

  private List<Map<String, Object>> turns(String sessionId, boolean unlocked) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM math_session_turn WHERE session_id = ? ORDER BY turn_no", sessionId);
    List<Map<String, Object>> items = new ArrayList<>();
    for (Map<String, Object> row : rows) {
      Map<String, Object> item = new LinkedHashMap<>();
      item.put("id", row.get("id"));
      item.put("turnNo", row.get("turn_no"));
      item.put("action", row.get("action"));
      item.put("source", row.get("source"));
      item.put("text", row.get("input_text"));
      item.put("valid", row.get("valid"));
      Map<String, Object> response = jsonMap(row.get("response"));
      if (!unlocked) {
        response.remove("solution");
        response.remove("finalAnswer");
      }
      item.put("response", response);
      items.add(item);
    }
    return items;
  }

  private Map<String, Object> publicTurn(Map<String, Object> turn) {
    Map<String, Object> view = new LinkedHashMap<>(turn);
    view.remove("_ai");
    view.remove("finalAnswer");
    view.remove("solution");
    return view;
  }

  private boolean progressedPastStep1(Map<String, Object> session) {
    if (!"think".equals(session.get("stage"))) {
      return true;
    }
    List<String> steps = jsons.stringList(String.valueOf(session.get("completed_steps")));
    if (!steps.isEmpty()) {
      return true;
    }
    Integer turns = jdbc.queryForObject(
        "SELECT COUNT(*) FROM math_session_turn WHERE session_id = ? AND valid = true AND action <> 'ask'",
        Integer.class, session.get("id"));
    Integer userTurns = jdbc.queryForObject(
        "SELECT COUNT(*) FROM math_session_turn WHERE session_id = ? AND valid = true AND input_text IS NOT NULL",
        Integer.class, session.get("id"));
    return (turns != null && turns > 0) || (userTurns != null && userTurns > 0);
  }

  private boolean canUnlockView(Map<String, Object> session) {
    return ((Number) session.get("valid_attempts")).intValue() >= 2;
  }

  private boolean canUnlockWalkthrough(Map<String, Object> session) {
    return Boolean.TRUE.equals(session.get("declared_stuck"))
        && (((Number) session.get("hint_level")).intValue() >= 2 || ((Number) session.get("guide_rounds")).intValue() >= 2);
  }

  private boolean duplicateInvalid(String sessionId, String action, String text) {
    if (text == null) {
      return false;
    }
    List<Map<String, Object>> last = jdbc.queryForList(
        "SELECT action, input_text, valid FROM math_session_turn WHERE session_id = ? ORDER BY turn_no DESC LIMIT 1",
        sessionId);
    if (last.isEmpty()) {
      return false;
    }
    Map<String, Object> row = last.getFirst();
    return Boolean.FALSE.equals(row.get("valid"))
        && action.equals(row.get("action"))
        && MathAnswers.normalize(text).equals(MathAnswers.normalize(String.valueOf(row.get("input_text"))));
  }

  private int nextTurnNo(String sessionId) {
    Integer n = jdbc.queryForObject("SELECT COALESCE(MAX(turn_no),0) FROM math_session_turn WHERE session_id = ?", Integer.class, sessionId);
    return (n == null ? 0 : n) + 1;
  }

  private boolean hintUsed(String variantId) {
    Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM math_variant_hint WHERE variant_id = ?", Integer.class, variantId);
    return n != null && n > 0;
  }

  public Map<String, Object> createMistakeVariant(String childId, Map<String, Object> mistake, String origin) {
    String mistakeId = String.valueOf(mistake.get("id"));
    List<Map<String, Object>> existing = jdbc.queryForList(
        "SELECT fingerprint FROM math_practice_variant WHERE mistake_id = ? AND deleted_at IS NULL", mistakeId);
    AIResult<Map<String, Object>> result = runAi(AITaskType.VARIANT_GENERATE, origin + " mistake=" + mistakeId);
    Map<String, Object> spec = MathBank.daily();
    if (result.status() == AIStatus.OK && result.value() != null && result.value().get("items") instanceof List<?> items) {
      for (Object item : items) {
        if (item instanceof Map<?, ?> map) {
          Map<String, Object> candidate = cast(map);
          String fingerprint = Hashes.sha256Hex(String.valueOf(candidate.get("question")));
          boolean used = existing.stream().anyMatch(row -> fingerprint.equals(String.valueOf(row.get("fingerprint")).trim()));
          if (!used) {
            spec = candidate;
            break;
          }
        }
      }
    }
    String sourceSession = null;
    if ("math_session".equals(String.valueOf(mistake.get("source_kind")))) {
      String candidate = String.valueOf(mistake.get("source_question_id"));
      Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM math_session WHERE id = ?", Integer.class, candidate);
      if (exists != null && exists > 0) {
        sourceSession = candidate;
      }
    }
    return insertVariant(childId, sourceSession, mistakeId, origin, spec, result.status() != AIStatus.OK);
  }

  private Map<String, Object> attachMistake(String childId, Map<String, Object> variant) {
    if (variant.get("mistake_id") != null) {
      return variant;
    }
    String sourceId = variant.get("source_session_id") == null
        ? String.valueOf(variant.get("id")) : String.valueOf(variant.get("source_session_id"));
    List<Map<String, Object>> mistakes = jdbc.queryForList(
        "SELECT id FROM mistake_entry WHERE child_id = ? AND source_question_id = ?", childId, sourceId);
    if (mistakes.isEmpty() && variant.get("id") != null) {
      mistakes = jdbc.queryForList(
          "SELECT id FROM mistake_entry WHERE child_id = ? AND source_question_id = ?", childId, variant.get("id"));
    }
    if (!mistakes.isEmpty()) {
      jdbc.update("UPDATE math_practice_variant SET mistake_id = ? WHERE id = ?", mistakes.getFirst().get("id"), variant.get("id"));
      return loadVariant(childId, String.valueOf(variant.get("id")));
    }
    return variant;
  }

  private String mistakeIdForSession(String childId, String sessionId) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT id FROM mistake_entry WHERE child_id = ? AND source_question_id = ?", childId, sessionId);
    return rows.isEmpty() ? null : String.valueOf(rows.getFirst().get("id"));
  }

  private void linkMistakeToSessionVariants(String childId, String sessionId) {
    String mistakeId = mistakeIdForSession(childId, sessionId);
    if (mistakeId != null) {
      jdbc.update("UPDATE math_practice_variant SET mistake_id = ? WHERE source_session_id = ? AND mistake_id IS NULL",
          mistakeId, sessionId);
    }
  }

  private void archiveSessionIfNeeded(String childId, Map<String, Object> session, LocalDate today, boolean independentCorrect) {
    if (independentCorrect || "independent_correct".equals(String.valueOf(session.get("unlock_reason")))) {
      return;
    }
    boolean needsReview = session.get("unlocked_at") != null
        && !"independent_correct".equals(String.valueOf(session.get("unlock_reason")));
    int hintLevel = session.get("hint_level") == null ? 0 : ((Number) session.get("hint_level")).intValue();
    int validAttempts = session.get("valid_attempts") == null ? 0 : ((Number) session.get("valid_attempts")).intValue();
    boolean completedWithoutVerify = "COMPLETED".equals(session.get("status"))
        && !"independent_correct".equals(String.valueOf(session.get("unlock_reason")));
    if (!needsReview && !completedWithoutVerify && hintLevel < 2 && validAttempts < 1) {
      return;
    }
    String sessionId = String.valueOf(session.get("id"));
    Integer exists = jdbc.queryForObject(
        "SELECT COUNT(*) FROM mistake_entry WHERE child_id = ? AND source_question_id = ?", Integer.class, childId, sessionId);
    String mastery = (hintLevel >= 2 || needsReview) ? "review" : "pending";
    if (exists != null && exists > 0) {
      jdbc.update(
          "UPDATE mistake_entry SET mastery = CASE WHEN mastery = 'mastered' THEN mastery ELSE ? END, last_practice_at = now(), updated_at = now() WHERE child_id = ? AND source_question_id = ?",
          mastery, childId, sessionId);
      return;
    }
    jdbc.update(
        """
        INSERT INTO mistake_entry (id, child_id, source_question_id, source_kind, summary, tags, difficulty_point, mastery, archived_date)
        VALUES (?,?,?,?,?,?::jsonb,?,?,?)
        """,
        Ulids.next(), childId, sessionId, "math_session", session.get("question_text"),
        session.get("knowledge_tags") == null ? "[\"平均分\"]" : String.valueOf(session.get("knowledge_tags")),
        session.get("difficulty_point"), mastery, java.sql.Date.valueOf(today));
  }

  private Map<String, Object> updateMastery(String childId, Map<String, Object> variant, String verdict, boolean firstValid,
                                            boolean hintUsed, LocalDate today) {
    if (variant.get("mistake_id") == null || !firstValid) {
      return null;
    }
    String mistakeId = String.valueOf(variant.get("mistake_id"));
    Map<String, Object> mistake = jdbc.queryForMap("SELECT * FROM mistake_entry WHERE id = ?", mistakeId);
    String before = String.valueOf(mistake.get("mastery"));
    int streak = ((Number) mistake.get("correct_streak")).intValue();
    String after = before;
    if ("incorrect".equals(verdict) || hintUsed) {
      streak = 0;
      after = "review";
    } else if ("correct".equals(verdict) && !hintUsed) {
      Object lastCredit = mistake.get("last_credit_date");
      boolean sameDay = lastCredit != null && today.toString().equals(String.valueOf(lastCredit).substring(0, 10));
      if (!sameDay) {
        streak = Math.min(2, streak + 1);
        after = streak >= 2 ? "mastered" : "improving";
      }
    } else {
      return null;
    }
    jdbc.update(
        "UPDATE mistake_entry SET mastery=?, correct_streak=?, last_practice_at=now(), last_credit_date=?, mastered_at=CASE WHEN ?='mastered' THEN now() ELSE mastered_at END, version=version+1, updated_at=now() WHERE id=?",
        after, streak, java.sql.Date.valueOf(today), after, mistakeId);
    jdbc.update(
        """
        INSERT INTO mastery_event (id, mistake_id, variant_id, before_state, after_state, credit_date, reason)
        VALUES (?,?,?,?,?,?,?)
        ON CONFLICT (mistake_id, variant_id) DO NOTHING
        """,
        Ulids.next(), mistakeId, variant.get("id"), before, after, java.sql.Date.valueOf(today), verdict);
    return Map.of("mistakeId", mistakeId, "before", before, "after", after, "correctStreak", streak);
  }

  private void archiveMistake(String childId, Map<String, Object> variant, LocalDate today) {
    String sourceId = variant.get("source_session_id") == null ? String.valueOf(variant.get("id")) : String.valueOf(variant.get("source_session_id"));
    Integer exists = jdbc.queryForObject(
        "SELECT COUNT(*) FROM mistake_entry WHERE child_id = ? AND source_question_id = ?", Integer.class, childId, sourceId);
    if (exists != null && exists > 0) {
      jdbc.update("UPDATE mistake_entry SET error_count = error_count + 1, mastery = 'review', last_practice_at = now(), updated_at = now() WHERE child_id = ? AND source_question_id = ?",
          childId, sourceId);
      return;
    }
    jdbc.update(
        """
        INSERT INTO mistake_entry (id, child_id, source_question_id, source_kind, summary, tags, mastery, archived_date)
        VALUES (?,?,?,?,?,?::jsonb,'review',?)
        """,
        Ulids.next(), childId, sourceId, variant.get("origin"), variant.get("question"),
        jsons.write(List.of("平均分")), java.sql.Date.valueOf(today));
    String mistakeId = jdbc.queryForObject(
        "SELECT id FROM mistake_entry WHERE child_id = ? AND source_question_id = ?", String.class, childId, sourceId);
    jdbc.update("UPDATE math_practice_variant SET mistake_id = ? WHERE id = ?", mistakeId, variant.get("id"));
  }

  @SuppressWarnings("unchecked")
  private AIResult<Map<String, Object>> runAi(AITaskType type, String prompt) {
    AITask<Map> task = new AITask<>(type, prompt, List.of(), Map.class, "{}", Instant.now().plusSeconds(30), AITask.Priority.FOREGROUND);
    return (AIResult<Map<String, Object>>) (AIResult<?>) aiAdapter.run(task);
  }

  private Map<String, Object> loadSession(String childId, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM math_session WHERE id = ? AND child_id = ? AND deleted_at IS NULL", id, childId);
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    return rows.getFirst();
  }

  private Map<String, Object> loadRecognition(String childId, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM recognition WHERE id = ? AND child_id = ?", id, childId);
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    return rows.getFirst();
  }

  private Map<String, Object> loadVariant(String childId, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM math_practice_variant WHERE id = ? AND child_id = ? AND deleted_at IS NULL", id, childId);
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    return rows.getFirst();
  }

  private void checkVersion(Map<String, Object> session, Map<String, Object> body) {
    int current = ((Number) session.get("version")).intValue();
    int version = body.get("version") == null ? -1 : ((Number) body.get("version")).intValue();
    if (version != current) {
      throw ApiException.versionConflict(current, Times.businessDate(clock).toString(), sessionView(session, session.get("unlocked_at") != null));
    }
  }

  private Map<String, Object> jsonMap(Object raw) {
    if (raw == null) {
      return new LinkedHashMap<>();
    }
    if (raw instanceof Map<?, ?> map) {
      return cast(map);
    }
    return new LinkedHashMap<>(jsons.map(raw));
  }

  private String blankToNull(Object value) {
    if (value == null) {
      return null;
    }
    String s = String.valueOf(value);
    return s.isBlank() || "null".equals(s) ? null : s;
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> cast(Map<?, ?> map) {
    return (Map<String, Object>) map;
  }
}
