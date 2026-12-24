package me.daddycoach.challenge;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import me.daddycoach.auth.AuthService;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.Jsons;
import me.daddycoach.common.Times;
import me.daddycoach.math.MathService;
import me.daddycoach.security.AuthPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ChallengeService {
  private final JdbcTemplate jdbc;
  private final Jsons jsons;
  private final Clock clock;
  private final MathService mathService;

  public ChallengeService(JdbcTemplate jdbc, Jsons jsons, Clock clock, MathService mathService) {
    this.jdbc = jdbc;
    this.jsons = jsons;
    this.clock = clock;
    this.mathService = mathService;
  }

  @Transactional
  public Map<String, Object> list(AuthPrincipal principal, LocalDate date) {
    AuthService.requireDadOrDevice(principal);
    LocalDate d = date == null ? Times.businessDate(clock) : date;
    ensureGenerated(principal.childId(), d);
    List<Map<String, Object>> rows = jdbc.queryForList(
        """
        SELECT c.*, v.question, v.knowledge_tags, m.mastery, m.correct_streak, m.tags
        FROM daily_challenge c
        JOIN mistake_entry m ON m.id = c.mistake_id
        LEFT JOIN math_practice_variant v ON v.id = c.variant_id
        WHERE c.child_id = ? AND c.business_date = ?
        ORDER BY c.priority, c.id
        """,
        principal.childId(), java.sql.Date.valueOf(d));
    String state = stateFor(principal.childId(), d, rows);
    List<Map<String, Object>> items = new ArrayList<>();
    int total = rows.size();
    int index = 1;
    for (Map<String, Object> row : rows) {
      items.add(itemView(row, index++, total));
    }
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("businessDate", d.toString());
    data.put("state", state);
    data.put("items", items);
    return data;
  }

  public Map<String, Object> get(AuthPrincipal principal, String id) {
    AuthService.requireDevice(principal);
    List<Map<String, Object>> rows = jdbc.queryForList(
        """
        SELECT c.*, v.question, v.unit, v.knowledge_tags, m.mastery, m.correct_streak, m.tags, m.summary
        FROM daily_challenge c
        JOIN mistake_entry m ON m.id = c.mistake_id
        LEFT JOIN math_practice_variant v ON v.id = c.variant_id
        WHERE c.id = ? AND c.child_id = ?
        """,
        id, principal.childId());
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    Map<String, Object> row = rows.getFirst();
    Map<String, Object> data = itemView(row, 1, 1);
    data.put("unit", row.get("unit"));
    data.put("summary", row.get("summary"));
    data.put("attempts", attempts(String.valueOf(row.get("variant_id"))));
    return data;
  }

  public Map<String, Object> listMistakes(AuthPrincipal principal, String masteryParam, List<String> masteryValues,
                                          String from, String to, Integer limit, String cursor) {
    AuthService.requireDadOrDevice(principal);
    LocalDate today = Times.businessDate(clock);
    LocalDate fromDate = from == null || from.isBlank() ? today.minusDays(30) : LocalDate.parse(from);
    LocalDate toDate = to == null || to.isBlank() ? today : LocalDate.parse(to);
    Set<String> masteries = parseMasteries(masteryParam, masteryValues);
    int pageSize = limit == null ? 20 : Math.min(100, Math.max(1, limit));
    String cursorDate = null;
    String cursorId = null;
    if (cursor != null && !cursor.isBlank()) {
      String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
      String[] parts = decoded.split("\\|", 2);
      cursorDate = parts[0];
      cursorId = parts.length > 1 ? parts[1] : "";
    }
    StringBuilder sql = new StringBuilder(
        """
        SELECT * FROM mistake_entry
        WHERE child_id = ? AND archived_date >= ? AND archived_date <= ?
        """);
    List<Object> args = new ArrayList<>();
    args.add(principal.childId());
    args.add(java.sql.Date.valueOf(fromDate));
    args.add(java.sql.Date.valueOf(toDate));
    if (!masteries.isEmpty()) {
      sql.append(" AND mastery IN (").append(placeholders(masteries.size())).append(")");
      args.addAll(masteries);
    }
    if (cursorDate != null) {
      sql.append(" AND (archived_date, id) < (?, ?)");
      args.add(java.sql.Date.valueOf(cursorDate));
      args.add(cursorId);
    }
    sql.append(" ORDER BY archived_date DESC, id DESC LIMIT ?");
    args.add(pageSize + 1);
    List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());
    boolean more = rows.size() > pageSize;
    if (more) {
      rows = rows.subList(0, pageSize);
    }
    List<Map<String, Object>> items = new ArrayList<>();
    for (Map<String, Object> row : rows) {
      items.add(mistakeListView(row));
    }
    String next = null;
    if (more && !rows.isEmpty()) {
      Map<String, Object> last = rows.getLast();
      String raw = last.get("archived_date") + "|" + last.get("id");
      next = Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("items", items);
    data.put("nextCursor", next);
    return data;
  }

  public Map<String, Object> mistakeDetail(AuthPrincipal principal, String id) {
    AuthService.requireDadOrDevice(principal);
    Map<String, Object> mistake = loadMistake(principal.childId(), id);
    Map<String, Object> data = mistakeListView(mistake);
    data.put("sourceQuestionId", mistake.get("source_question_id"));
    data.put("sourceKind", mistake.get("source_kind"));
    data.put("errorCount", mistake.get("error_count"));
    data.put("masteredAt", formatTs(mistake.get("mastered_at")));
    Object sourceId = mistake.get("source_question_id");
    List<Map<String, Object>> sessions = jdbc.queryForList(
        "SELECT * FROM math_session WHERE id = ? AND child_id = ? AND deleted_at IS NULL",
        sourceId, principal.childId());
    if (!sessions.isEmpty() && sessions.getFirst().get("unlocked_at") != null) {
      data.put("explanation", jsons.map(String.valueOf(sessions.getFirst().get("solution"))));
    } else {
      data.put("explanation", null);
    }
    List<Map<String, Object>> variants = jdbc.queryForList(
        "SELECT id FROM math_practice_variant WHERE child_id = ? AND (mistake_id = ? OR source_session_id = ?) AND deleted_at IS NULL",
        principal.childId(), id, sourceId);
    List<String> variantIds = variants.stream().map(v -> String.valueOf(v.get("id"))).toList();
    List<Map<String, Object>> allAttempts = new ArrayList<>();
    for (String variantId : variantIds) {
      allAttempts.addAll(attempts(variantId));
    }
    if (!sessions.isEmpty()) {
      List<Map<String, Object>> turns = jdbc.queryForList(
          "SELECT turn_no AS \"turnNo\", action, input_text AS text, valid, created_at FROM math_session_turn WHERE session_id = ? ORDER BY turn_no",
          sourceId);
      data.put("initialAttempt", turns.isEmpty() ? (allAttempts.isEmpty() ? null : allAttempts.getFirst()) : turns.getFirst());
    } else {
      data.put("initialAttempt", allAttempts.isEmpty() ? null : allAttempts.getFirst());
    }
    data.put("subsequentAttempts", allAttempts.size() <= 1 ? List.of() : allAttempts.subList(1, allAttempts.size()));
    data.put("reviewDates", jdbc.query(
        "SELECT DISTINCT business_date FROM daily_challenge WHERE mistake_id = ? ORDER BY business_date",
        (rs, i) -> rs.getDate(1).toLocalDate().toString(), id));
    data.put("masteryHistory", jdbc.queryForList(
        """
        SELECT before_state AS "before", after_state AS "after", credit_date AS "creditDate", reason, created_at AS "createdAt"
        FROM mastery_event WHERE mistake_id = ? ORDER BY created_at
        """,
        id));
    return data;
  }

  @Transactional
  public Map<String, Object> practice(AuthPrincipal principal, String id) {
    AuthService.requireDevice(principal);
    Map<String, Object> mistake = loadMistake(principal.childId(), id);
    Map<String, Object> variant = mathService.createMistakeVariant(principal.childId(), mistake, "mistake_practice");
    jdbc.update("UPDATE mistake_entry SET last_practice_at = now(), updated_at = now() WHERE id = ?", id);
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("id", variant.get("id"));
    view.put("question", variant.get("question"));
    view.put("unit", variant.get("unit"));
    return Map.of("variant", view);
  }

  @Transactional
  public void ensureGenerated(String childId, LocalDate date) {
    Integer existing = jdbc.queryForObject(
        "SELECT COUNT(*) FROM daily_challenge WHERE child_id = ? AND business_date = ?",
        Integer.class, childId, java.sql.Date.valueOf(date));
    if (existing != null && existing > 0) {
      return;
    }
    jdbc.update(
        "UPDATE daily_challenge SET status = 'expired' WHERE child_id = ? AND business_date < ? AND status = 'pending'",
        childId, java.sql.Date.valueOf(date));
    List<Map<String, Object>> candidates = jdbc.queryForList(
        """
        SELECT * FROM mistake_entry
        WHERE child_id = ? AND archived_date < ? AND mastery IN ('pending','review','improving')
        ORDER BY
          CASE mastery WHEN 'review' THEN 1 WHEN 'pending' THEN 2 WHEN 'improving' THEN 3 ELSE 4 END,
          error_count DESC,
          COALESCE(last_practice_at, created_at) ASC,
          archived_date ASC,
          id ASC
        """,
        childId, java.sql.Date.valueOf(date));
    List<Map<String, Object>> picked = pickDiverse(candidates, 2);
    int priority = 1;
    for (Map<String, Object> mistake : picked) {
      Map<String, Object> variant = mathService.createMistakeVariant(childId, mistake, "challenge");
      jdbc.update(
          """
          INSERT INTO daily_challenge (id, child_id, business_date, mistake_id, variant_id, priority, status)
          VALUES (?,?,?,?,?,?,'pending')
          """,
          me.daddycoach.common.Ulids.next(), childId, java.sql.Date.valueOf(date), mistake.get("id"), variant.get("id"), priority++);
    }
  }

  public Map<String, Object> homeSummary(String childId, LocalDate date) {
    ensureGenerated(childId, date);
    Integer total = jdbc.queryForObject(
        "SELECT COUNT(*) FROM daily_challenge WHERE child_id = ? AND business_date = ?",
        Integer.class, childId, java.sql.Date.valueOf(date));
    Integer completed = jdbc.queryForObject(
        "SELECT COUNT(*) FROM daily_challenge WHERE child_id = ? AND business_date = ? AND status = 'completed'",
        Integer.class, childId, java.sql.Date.valueOf(date));
    int t = total == null ? 0 : total;
    int c = completed == null ? 0 : completed;
    Map<String, Object> summary = new LinkedHashMap<>();
    summary.put("available", t > 0);
    summary.put("total", t);
    summary.put("completed", c);
    return summary;
  }

  private String stateFor(String childId, LocalDate date, List<Map<String, Object>> rows) {
    if (!rows.isEmpty()) {
      return "available";
    }
    Integer history = jdbc.queryForObject(
        "SELECT COUNT(*) FROM mistake_entry WHERE child_id = ? AND archived_date < ?",
        Integer.class, childId, java.sql.Date.valueOf(date));
    if (history == null || history == 0) {
      return "no_history";
    }
    Integer active = jdbc.queryForObject(
        "SELECT COUNT(*) FROM mistake_entry WHERE child_id = ? AND archived_date < ? AND mastery IN ('pending','review','improving')",
        Integer.class, childId, java.sql.Date.valueOf(date));
    if (active == null || active == 0) {
      return "all_mastered";
    }
    return "no_history";
  }

  private List<Map<String, Object>> pickDiverse(List<Map<String, Object>> candidates, int max) {
    List<Map<String, Object>> picked = new ArrayList<>();
    Set<String> usedTags = new LinkedHashSet<>();
    for (Map<String, Object> candidate : candidates) {
      if (picked.size() >= max) {
        break;
      }
      List<String> tags = jsons.stringList(String.valueOf(candidate.get("tags")));
      boolean overlap = tags.stream().anyMatch(usedTags::contains);
      if (!picked.isEmpty() && overlap && candidates.size() > picked.size()) {
        continue;
      }
      picked.add(candidate);
      usedTags.addAll(tags);
    }
    if (picked.size() < Math.min(max, candidates.size())) {
      for (Map<String, Object> candidate : candidates) {
        if (picked.size() >= max) {
          break;
        }
        if (picked.stream().noneMatch(p -> p.get("id").equals(candidate.get("id")))) {
          picked.add(candidate);
        }
      }
    }
    return picked;
  }

  private Map<String, Object> itemView(Map<String, Object> row, int index, int total) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("id", row.get("id"));
    item.put("index", index);
    item.put("total", total);
    item.put("mistakeId", row.get("mistake_id"));
    item.put("variantId", row.get("variant_id"));
    Object tags = row.get("knowledge_tags") != null ? row.get("knowledge_tags") : row.get("tags");
    item.put("knowledgeTags", jsons.stringList(String.valueOf(tags)));
    item.put("question", row.get("question"));
    item.put("status", row.get("status"));
    item.put("mastery", row.get("mastery"));
    item.put("correctStreak", row.get("correct_streak"));
    return item;
  }

  private Map<String, Object> mistakeListView(Map<String, Object> row) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("id", row.get("id"));
    item.put("summary", row.get("summary"));
    item.put("tags", jsons.stringList(String.valueOf(row.get("tags"))));
    item.put("difficultyPoint", row.get("difficulty_point"));
    item.put("archivedDate", String.valueOf(row.get("archived_date")));
    item.put("mastery", row.get("mastery"));
    item.put("correctStreak", row.get("correct_streak"));
    item.put("lastPracticeAt", formatTs(row.get("last_practice_at")));
    return item;
  }

  private List<Map<String, Object>> attempts(String variantId) {
    if (variantId == null || "null".equals(variantId)) {
      return List.of();
    }
    return jdbc.queryForList(
        """
        SELECT id, answer, attempt_no AS "attemptNo", hint_used AS "hintUsed", verdict,
               is_first_valid AS "isFirstValid", submitted_at AS "submittedAt"
        FROM math_attempt WHERE variant_id = ? ORDER BY attempt_no
        """,
        variantId);
  }

  private Map<String, Object> loadMistake(String childId, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM mistake_entry WHERE id = ? AND child_id = ?", id, childId);
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    return rows.getFirst();
  }

  private Set<String> parseMasteries(String masteryParam, List<String> masteryValues) {
    Set<String> values = new LinkedHashSet<>();
    if (masteryValues != null) {
      for (String value : masteryValues) {
        addMasteryTokens(values, value);
      }
    }
    addMasteryTokens(values, masteryParam);
    if (values.isEmpty()) {
      values.addAll(List.of("pending", "review", "improving"));
    }
    return values;
  }

  private void addMasteryTokens(Set<String> values, String raw) {
    if (raw == null || raw.isBlank()) {
      return;
    }
    for (String part : raw.split(",")) {
      String token = part.trim();
      if (!token.isEmpty()) {
        values.add(token);
      }
    }
  }

  private String placeholders(int n) {
    return String.join(",", java.util.Collections.nCopies(n, "?"));
  }

  private String formatTs(Object value) {
    if (value instanceof java.sql.Timestamp ts) {
      return Times.format(ts.toInstant());
    }
    return null;
  }
}
