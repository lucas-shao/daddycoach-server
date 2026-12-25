package me.daddycoach.report;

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
import me.daddycoach.common.Jsons;
import me.daddycoach.common.Times;
import me.daddycoach.common.Ulids;
import me.daddycoach.config.DaddyCoachProperties;
import me.daddycoach.math.MathService;
import me.daddycoach.note.DadNoteService;
import me.daddycoach.security.AuthPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReportService {
  private final JdbcTemplate jdbc;
  private final Jsons jsons;
  private final Clock clock;
  private final CheckInService checkInService;
  private final DadNoteService dadNoteService;
  private final AIAdapter aiAdapter;
  private final DaddyCoachProperties props;
  private final MathService mathService;

  public ReportService(JdbcTemplate jdbc, Jsons jsons, Clock clock, CheckInService checkInService,
                       DadNoteService dadNoteService, AIAdapter aiAdapter, DaddyCoachProperties props,
                       MathService mathService) {
    this.jdbc = jdbc;
    this.jsons = jsons;
    this.clock = clock;
    this.checkInService = checkInService;
    this.dadNoteService = dadNoteService;
    this.aiAdapter = aiAdapter;
    this.props = props;
    this.mathService = mathService;
  }

  @Transactional
  public Map<String, Object> report(AuthPrincipal principal, LocalDate date) {
    AuthService.requireDad(principal);
    checkInService.ensureAssignment(principal.childId(), date);
    Map<String, Object> checkIn = checkInService.recompute(principal.childId(), date);
    LocalDate today = Times.businessDate(clock);
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("businessDate", date.toString());
    data.put("serverBusinessDate", today.toString());
    data.put("tomorrow", today.plusDays(1).toString());
    data.put("checkInSummary", checkIn);
    data.put("weeklyPlanSummary", weeklyPlan(principal.childId(), date));
    data.put("activitySummary", activities(principal.childId(), date));
    data.put("pbEvents", pbEvents(principal.childId(), date));
    data.put("optionalAssignmentSummary", optionalSummary(principal.childId(), date));
    data.put("incompleteReasons", reasons(principal.childId(), date));
    data.put("challengeSummary", challenges(principal.childId(), date));
    data.put("mathSummary", mathSummary(principal.childId(), date));
    data.put("englishSummary", englishSummary(principal.childId(), date));
    Map<String, Object> aiSummary = summarize(data);
    data.put("summary", aiSummary.get("summary"));
    data.put("attentionItems", aiSummary.get("attentionItems"));
    data.put("dadNote", dadNoteService.dadVisibleNote(principal, date));
    data.put("tomorrowNote", tomorrowNote(principal, today.plusDays(1)));
    data.put("aiService", aiService());
    data.put("dadNoteTranscriptionAvailable", props.isWhisperDeployed());
    data.put("generatedAt", Times.format(clock.instant()));
    data.put("sourceVersion", sourceVersion(principal.childId(), date));
    persist(principal.childId(), date, data);
    return data;
  }

  public Map<String, Object> mathDetail(AuthPrincipal principal, LocalDate date, String id) {
    AuthService.requireDad(principal);
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM math_session WHERE id = ? AND child_id = ? AND business_date = ?",
        id, principal.childId(), java.sql.Date.valueOf(date));
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    Map<String, Object> session = rows.getFirst();
    boolean unlocked = session.get("unlocked_at") != null;
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("sessionId", session.get("id"));
    data.put("businessDate", date.toString());
    data.put("questionText", session.get("question_text"));
    data.put("status", session.get("status"));
    data.put("stage", session.get("stage"));
    data.put("hintCount", session.get("hint_level"));
    data.put("stuckPoints", session.get("difficulty_point"));
    data.put("declaredStuck", session.get("declared_stuck"));
    data.put("validAttempts", session.get("valid_attempts"));
    data.put("knowledgeTags", jsonList(session.get("knowledge_tags")));
    data.put("turns", jdbc.queryForList(
        "SELECT turn_no AS \"turnNo\", action, source, input_text AS text, valid FROM math_session_turn WHERE session_id = ? ORDER BY turn_no",
        id));
    data.put("unlocked", unlocked);
    data.put("solution", unlocked ? jsonMap(session.get("solution")) : null);
    data.put("variants", mathService.publicVariantsForSession(id));
    return data;
  }

  public Map<String, Object> englishDetail(AuthPrincipal principal, LocalDate date, String id) {
    AuthService.requireDad(principal);
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM english_practice_session WHERE id = ? AND child_id = ? AND business_date = ?",
        id, principal.childId(), java.sql.Date.valueOf(date));
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    Map<String, Object> session = rows.getFirst();
    List<Map<String, Object>> targets = jdbc.queryForList(
        "SELECT id, text, target_type AS \"targetType\", target_order AS \"order\", phonetic FROM english_target WHERE session_id = ? ORDER BY target_order",
        id);
    List<Map<String, Object>> attempts = jdbc.queryForList(
        """
        SELECT a.id, a.target_id AS "targetId", a.recognized_text AS "recognizedText", a.alignment, a.validity,
               a.accuracy, a.focus_words AS "focusWords", a.feedback, a.recording_id AS "recordingId", a.duration_ms AS "durationMs"
        FROM english_attempt a
        JOIN english_target t ON t.id = a.target_id
        WHERE t.session_id = ?
        ORDER BY a.submitted_at
        """,
        id);
    List<Map<String, Object>> attemptViews = new ArrayList<>();
    for (Map<String, Object> attempt : attempts) {
      Map<String, Object> view = new LinkedHashMap<>(attempt);
      view.put("alignment", jsons.parse(attempt.get("alignment")));
      view.put("focusWords", jsons.parse(attempt.get("focusWords")));
      attemptViews.add(view);
    }
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("sessionId", session.get("id"));
    data.put("businessDate", date.toString());
    data.put("source", session.get("source"));
    data.put("confirmedText", session.get("confirmed_text"));
    data.put("sentences", jsonList(session.get("sentences")));
    data.put("accent", session.get("accent"));
    data.put("targets", targets);
    data.put("attempts", attemptViews);
    return data;
  }

  private Map<String, Object> weeklyPlan(String childId, LocalDate date) {
    LocalDate weekStart = date.with(java.time.DayOfWeek.MONDAY);
    List<Map<String, Object>> plans = jdbc.queryForList(
        "SELECT * FROM weekly_plan WHERE child_id = ? AND week_start = ?",
        childId, java.sql.Date.valueOf(weekStart));
    int planned = 0;
    int completed = 0;
    List<Map<String, Object>> days = new ArrayList<>();
    for (int i = 0; i < 7; i++) {
      LocalDate d = weekStart.plusDays(i);
      Map<String, Object> view = d.isAfter(date) ? Map.of("status", "future") : checkInService.view(childId, d);
      if (!d.isAfter(date)) {
        planned += ((Number) view.getOrDefault("plannedCount", 0)).intValue();
        completed += ((Number) view.getOrDefault("completedCount", 0)).intValue();
      }
      days.add(Map.of("businessDate", d.toString(), "status", view.get("status")));
    }
    Map<String, Object> summary = new LinkedHashMap<>();
    summary.put("weekStart", weekStart.toString());
    summary.put("completedToDate", completed);
    summary.put("plannedToDate", planned);
    summary.put("days", days);
    summary.put("saved", !plans.isEmpty());
    return summary;
  }

  private List<Map<String, Object>> activities(String childId, LocalDate date) {
    return jdbc.query(
        """
        SELECT r.*, t.name FROM activity_record r
        JOIN activity_type t ON t.id = r.activity_type_id
        WHERE r.child_id = ? AND r.business_date = ? AND r.deleted_at IS NULL
        ORDER BY r.completed_at, r.server_seq
        """,
        (rs, i) -> {
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("name", rs.getString("name"));
          m.put("value", rs.getObject("value"));
          m.put("unit", rs.getString("unit"));
          m.put("isBreakthrough", rs.getBoolean("is_breakthrough"));
          m.put("completedAt", Times.format(rs.getTimestamp("completed_at").toInstant()));
          if (rs.getBoolean("is_breakthrough")) {
            List<Map<String, Object>> ev = jdbc.queryForList(
                "SELECT delta FROM personal_best_event WHERE record_id = ? AND valid = true", rs.getString("id"));
            m.put("delta", ev.isEmpty() ? null : ev.getFirst().get("delta"));
          }
          return m;
        },
        childId, java.sql.Date.valueOf(date));
  }

  private List<Map<String, Object>> pbEvents(String childId, LocalDate date) {
    return jdbc.query(
        """
        SELECT e.*, t.name FROM personal_best_event e
        JOIN activity_record r ON r.id = e.record_id
        JOIN activity_type t ON t.id = r.activity_type_id
        WHERE e.child_id = ? AND e.valid = true AND r.business_date = ?
        ORDER BY e.achieved_at
        """,
        (rs, i) -> Map.of(
            "name", rs.getString("name"),
            "previousValue", rs.getInt("previous_value"),
            "newValue", rs.getInt("new_value"),
            "delta", rs.getInt("delta"),
            "achievedAt", Times.format(rs.getTimestamp("achieved_at").toInstant())),
        childId, java.sql.Date.valueOf(date));
  }

  private Map<String, Object> optionalSummary(String childId, LocalDate date) {
    Map<String, Object> assignment = checkInService.assignmentView(childId, date);
    if (assignment == null) {
      return Map.of("assigned", List.of(), "swapped", false, "completed", 0);
    }
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> items = (List<Map<String, Object>>) assignment.getOrDefault("assignedItems", List.of());
    List<String> names = items.stream().map(i -> String.valueOf(i.get("name"))).toList();
    long completed = items.stream().filter(i -> Boolean.TRUE.equals(i.get("completed"))).count();
    return Map.of("assigned", names, "swapped", Boolean.TRUE.equals(assignment.get("swapUsed")), "completed", completed);
  }

  private List<Map<String, Object>> reasons(String childId, LocalDate date) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM incomplete_reason WHERE child_id = ? AND business_date = ? AND status = 'active' ORDER BY created_at",
        childId, java.sql.Date.valueOf(date));
    List<Map<String, Object>> items = new ArrayList<>();
    for (Map<String, Object> row : rows) {
      List<String> itemIds = jsons.stringList(String.valueOf(row.get("target_item_ids")));
      List<String> names = new ArrayList<>();
      boolean completedLater = false;
      for (String itemId : itemIds) {
        List<Map<String, Object>> found = jdbc.queryForList(
            "SELECT i.status, t.name FROM weekly_plan_item i JOIN activity_type t ON t.id = i.activity_type_id WHERE i.id = ?",
            itemId);
        if (!found.isEmpty()) {
          names.add(String.valueOf(found.getFirst().get("name")));
          if ("completed".equals(found.getFirst().get("status"))) {
            completedLater = true;
          }
        }
      }
      boolean contentDeleted = row.get("content_deleted_at") != null;
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("id", row.get("id"));
      view.put("items", names);
      view.put("createdAt", Times.format(((java.sql.Timestamp) row.get("created_at")).toInstant()));
      view.put("transcript", contentDeleted ? null : row.get("transcript"));
      view.put("reasonTag", contentDeleted ? null : row.get("reason_tag"));
      view.put("hasVoice", !contentDeleted && row.get("voice_asset_id") != null);
      view.put("durationSec", contentDeleted ? null : row.get("duration_sec"));
      view.put("completedLater", completedLater);
      view.put("contentDeleted", contentDeleted);
      items.add(view);
    }
    return items;
  }

  private Map<String, Object> challenges(String childId, LocalDate date) {
    Integer total = jdbc.queryForObject(
        "SELECT COUNT(*) FROM daily_challenge WHERE child_id = ? AND business_date = ?",
        Integer.class, childId, java.sql.Date.valueOf(date));
    Integer completed = jdbc.queryForObject(
        "SELECT COUNT(*) FROM daily_challenge WHERE child_id = ? AND business_date = ? AND status = 'completed'",
        Integer.class, childId, java.sql.Date.valueOf(date));
    Integer firstCorrect = jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM daily_challenge c
        JOIN math_attempt a ON a.id = c.first_attempt_id
        WHERE c.child_id = ? AND c.business_date = ? AND a.verdict = 'correct' AND a.hint_used = false
        """,
        Integer.class, childId, java.sql.Date.valueOf(date));
    Integer mastered = jdbc.queryForObject(
        "SELECT COUNT(*) FROM mistake_entry WHERE child_id = ? AND mastery = 'mastered' AND mastered_at::date = ?",
        Integer.class, childId, java.sql.Date.valueOf(date));
    return Map.of(
        "total", total == null ? 0 : total,
        "completed", completed == null ? 0 : completed,
        "firstCorrect", firstCorrect == null ? 0 : firstCorrect,
        "mastered", mastered == null ? 0 : mastered);
  }

  private Map<String, Object> mathSummary(String childId, LocalDate date) {
    List<Map<String, Object>> sessions = jdbc.queryForList(
        "SELECT id FROM math_session WHERE child_id = ? AND business_date = ? ORDER BY created_at",
        childId, java.sql.Date.valueOf(date));
    Integer denom = jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM math_attempt
        WHERE child_id = ? AND business_date = ? AND is_first_valid = true
        """,
        Integer.class, childId, java.sql.Date.valueOf(date));
    Integer numer = jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM math_attempt
        WHERE child_id = ? AND business_date = ? AND is_first_valid = true AND verdict = 'correct' AND hint_used = false
        """,
        Integer.class, childId, java.sql.Date.valueOf(date));
    Double rate = (denom == null || denom == 0) ? null : (numer == null ? 0 : numer) * 1.0 / denom;
    List<Map<String, Object>> items = sessions.stream().map(s -> Map.<String, Object>of("sessionId", s.get("id"))).toList();
    Map<String, Object> summary = new LinkedHashMap<>();
    summary.put("sessions", sessions.size());
    summary.put("firstIndependentCorrectRate", rate);
    summary.put("items", items);
    return summary;
  }

  private Map<String, Object> englishSummary(String childId, LocalDate date) {
    List<Map<String, Object>> sessions = jdbc.queryForList(
        "SELECT id FROM english_practice_session WHERE child_id = ? AND business_date = ? ORDER BY started_at",
        childId, java.sql.Date.valueOf(date));
    Integer distinct = jdbc.queryForObject(
        """
        SELECT COUNT(DISTINCT t.sentence_key) FROM english_attempt a
        JOIN english_target t ON t.id = a.target_id
        WHERE a.child_id = ? AND a.business_date = ? AND a.validity = 'valid' AND t.target_type = 'sentence'
        """,
        Integer.class, childId, java.sql.Date.valueOf(date));
    Integer rereads = jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM english_attempt a
        JOIN english_target t ON t.id = a.target_id
        WHERE a.child_id = ? AND a.business_date = ? AND t.target_type = 'word'
        """,
        Integer.class, childId, java.sql.Date.valueOf(date));
    List<String> focus = jdbc.query(
        """
        SELECT DISTINCT jsonb_array_elements_text(focus_words) FROM english_attempt
        WHERE child_id = ? AND business_date = ?
        """,
        (rs, i) -> rs.getString(1), childId, java.sql.Date.valueOf(date));
    Map<String, Object> summary = new LinkedHashMap<>();
    summary.put("distinctSentences", distinct == null ? 0 : distinct);
    summary.put("rereads", rereads == null ? 0 : rereads);
    summary.put("focusWords", focus);
    summary.put("items", sessions.stream().map(s -> Map.of("sessionId", s.get("id"))).toList());
    return summary;
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> summarize(Map<String, Object> facts) {
    AITask<Map> task = new AITask<>(AITaskType.REPORT_SUMMARY, jsons.write(facts), List.of(), Map.class, "{}",
        Instant.now().plusSeconds(30), AITask.Priority.BACKGROUND);
    AIResult<Map<String, Object>> result = (AIResult<Map<String, Object>>) (AIResult<?>) aiAdapter.run(task);
    Map<String, Object> out = new LinkedHashMap<>();
    if (result.status() != AIStatus.OK || result.value() == null) {
      out.put("summary", null);
      out.put("attentionItems", List.of());
      return out;
    }
    Map<String, Object> grounded = ReportSummaries.ground(
        facts, result.value().get("summary"), result.value().get("attentionItems"));
    out.put("summary", grounded.get("summary"));
    out.put("attentionItems", grounded.get("attentionItems"));
    return out;
  }

  private Map<String, Object> tomorrowNote(AuthPrincipal principal, LocalDate tomorrow) {
    Map<String, Object> note = dadNoteService.dadVisibleNote(principal, tomorrow);
    return Map.of("targetDate", tomorrow.toString(), "published", note != null);
  }

  private Map<String, Object> aiService() {
    List<Map<String, Object>> rows = jdbc.queryForList("SELECT status FROM ai_service_state WHERE id = 1");
    String status = rows.isEmpty() ? "ok" : String.valueOf(rows.getFirst().get("status"));
    return Map.of("status", status);
  }

  private int sourceVersion(String childId, LocalDate date) {
    Integer check = jdbc.queryForObject(
        "SELECT COALESCE(MAX(version),1) FROM daily_check_in WHERE child_id = ? AND business_date = ?",
        Integer.class, childId, java.sql.Date.valueOf(date));
    Integer math = jdbc.queryForObject(
        "SELECT COUNT(*) FROM math_session WHERE child_id = ? AND business_date = ?",
        Integer.class, childId, java.sql.Date.valueOf(date));
    return (check == null ? 1 : check) + (math == null ? 0 : math);
  }

  private void persist(String childId, LocalDate date, Map<String, Object> data) {
    List<Map<String, Object>> existing = jdbc.queryForList(
        "SELECT id FROM daily_report WHERE child_id = ? AND business_date = ?",
        childId, java.sql.Date.valueOf(date));
    if (existing.isEmpty()) {
      jdbc.update(
          """
          INSERT INTO daily_report (id, child_id, business_date, check_in_summary, weekly_plan_summary, activity_summary, pb_events,
            optional_assignment_summary, challenge_summary, math_summary, english_summary, summary, attention_items, source_version)
          VALUES (?,?,?,?::jsonb,?::jsonb,?::jsonb,?::jsonb,?::jsonb,?::jsonb,?::jsonb,?::jsonb,?,?::jsonb,?)
          """,
          Ulids.next(), childId, java.sql.Date.valueOf(date),
          jsons.write(data.get("checkInSummary")), jsons.write(data.get("weeklyPlanSummary")),
          jsons.write(data.get("activitySummary")), jsons.write(data.get("pbEvents")),
          jsons.write(data.get("optionalAssignmentSummary")), jsons.write(data.get("challengeSummary")),
          jsons.write(data.get("mathSummary")), jsons.write(data.get("englishSummary")),
          data.get("summary"), jsons.write(data.get("attentionItems")), data.get("sourceVersion"));
    } else {
      jdbc.update(
          """
          UPDATE daily_report SET check_in_summary=?::jsonb, weekly_plan_summary=?::jsonb, activity_summary=?::jsonb, pb_events=?::jsonb,
            optional_assignment_summary=?::jsonb, challenge_summary=?::jsonb, math_summary=?::jsonb, english_summary=?::jsonb,
            summary=?, attention_items=?::jsonb, generated_at=now(), source_version=?
          WHERE child_id=? AND business_date=?
          """,
          jsons.write(data.get("checkInSummary")), jsons.write(data.get("weeklyPlanSummary")),
          jsons.write(data.get("activitySummary")), jsons.write(data.get("pbEvents")),
          jsons.write(data.get("optionalAssignmentSummary")), jsons.write(data.get("challengeSummary")),
          jsons.write(data.get("mathSummary")), jsons.write(data.get("englishSummary")),
          data.get("summary"), jsons.write(data.get("attentionItems")), data.get("sourceVersion"),
          childId, java.sql.Date.valueOf(date));
    }
  }

  private Map<String, Object> jsonMap(Object raw) {
    if (raw == null) {
      return Map.of();
    }
    if (raw instanceof Map<?, ?> map) {
      @SuppressWarnings("unchecked")
      Map<String, Object> cast = (Map<String, Object>) map;
      return cast;
    }
    return jsons.map(raw);
  }

  private List<Object> jsonList(Object raw) {
    return jsons.list(raw);
  }
}
