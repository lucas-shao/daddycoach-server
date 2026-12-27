package me.daddycoach.checkin;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import me.daddycoach.ai.AIAdapter;
import me.daddycoach.ai.AIResult;
import me.daddycoach.ai.AIStatus;
import me.daddycoach.ai.AITask;
import me.daddycoach.ai.AITaskType;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Times;
import me.daddycoach.common.Ulids;
import me.daddycoach.poetry.DailyPoem;
import me.daddycoach.poetry.DailyPoemSelector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class GreetingService {
  private static final Logger log = LoggerFactory.getLogger(GreetingService.class);

  private final JdbcTemplate jdbc;
  private final Clock clock;
  private final AIAdapter aiAdapter;

  public GreetingService(JdbcTemplate jdbc, Clock clock, AIAdapter aiAdapter) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.aiAdapter = aiAdapter;
  }

  public Map<String, Object> greetingFor(String familyId, LocalDate date) {
    List<Map<String, Object>> cached = jdbc.queryForList(
        "SELECT * FROM daily_greeting WHERE family_id = ? AND greeting_date = ?",
        familyId, java.sql.Date.valueOf(date));
    Map<String, Object> src;
    String source;
    if (!cached.isEmpty() && !GreetingCopy.greetingUnsafe(cached.getFirst())) {
      src = cached.getFirst();
      source = String.valueOf(src.get("source"));
    } else {
      src = safeFallback(date);
      source = "FALLBACK_BANK";
    }
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("date", date.toString());
    view.put("greetingText", first(src, "greeting_text", "greetingText"));
    applyPoem(view, date);
    view.put("source", source);
    if (GreetingCopy.greetingTextUnsafe(String.valueOf(view.get("greetingText")))) {
      Map<String, Object> safe = safeFallback(date);
      view.put("greetingText", safe.get("greeting_text"));
      applyPoem(view, date);
      view.put("source", "FALLBACK_BANK");
    }
    return view;
  }

  @Scheduled(cron = "${daddycoach.greeting.cron:0 10 0 * * MON}")
  public void pregenerateWeek() {
    List<String> families = jdbc.query("SELECT id FROM family", (rs, i) -> rs.getString(1));
    LocalDate today = Times.businessDate(clock);
    for (String familyId : families) {
      for (int i = 0; i < 7; i++) {
        generateFor(familyId, today.plusDays(i));
      }
    }
  }

  public void generateFor(String familyId, LocalDate date) {
    Integer exists = jdbc.queryForObject(
        "SELECT COUNT(*) FROM daily_greeting WHERE family_id = ? AND greeting_date = ?",
        Integer.class, familyId, java.sql.Date.valueOf(date));
    if (exists != null && exists > 0) {
      refreshPoem(familyId, date);
      return;
    }
    Map<String, Object> generated = generateAi(date);
    if (generated == null || GreetingCopy.greetingUnsafe(generated)) {
      generated = safeFallback(date);
      insert(familyId, date, generated, "FALLBACK_BANK");
      return;
    }
    insert(familyId, date, generated, "CODEX");
  }

  public void refreshCachedPoems() {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT family_id, greeting_date, greeting_text, quote_text, quote_author, funny_twist FROM daily_greeting");
    for (Map<String, Object> row : rows) {
      LocalDate date = ((java.sql.Date) row.get("greeting_date")).toLocalDate();
      DailyPoem poem = DailyPoemSelector.poemFor(date);
      if (poem.lines().equals(String.valueOf(row.get("quote_text")))
          && poem.attribution().equals(String.valueOf(row.get("quote_author")))
          && poem.appreciation().equals(String.valueOf(row.get("funny_twist")))) {
        continue;
      }
      String greeting = String.valueOf(row.get("greeting_text"));
      jdbc.update(
          """
          UPDATE daily_greeting
          SET quote_text = ?, quote_author = ?, funny_twist = ?, combo_hash = ?
          WHERE family_id = ? AND greeting_date = ?
          """,
          poem.lines(), poem.attribution(), poem.appreciation(),
          Hashes.sha256Hex(greeting + "|" + poem.lines() + "|" + poem.attribution() + "|" + poem.appreciation()),
          row.get("family_id"), row.get("greeting_date"));
    }
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> generateAi(LocalDate date) {
    try {
      AITask<Map> task = new AITask<>(
          AITaskType.DAILY_GREETING,
          GreetingCopy.restrictedPrompt("date=" + date),
          List.of(),
          Map.class,
          "{}",
          Instant.now().plusSeconds(30),
          AITask.Priority.BACKGROUND);
      AIResult<Map<String, Object>> result = (AIResult<Map<String, Object>>) (AIResult<?>) aiAdapter.run(task);
      if (result.status() != AIStatus.OK || result.value() == null) {
        return null;
      }
      return result.value();
    } catch (Exception e) {
      log.info("Greeting generation degraded for {}", date);
      return null;
    }
  }

  private void insert(String familyId, LocalDate date, Map<String, Object> src, String source) {
    String greeting = String.valueOf(first(src, "greeting_text", "greetingText"));
    DailyPoem poem = DailyPoemSelector.poemFor(date);
    jdbc.update(
        """
        INSERT INTO daily_greeting (id, family_id, greeting_date, greeting_text, quote_text, quote_author, funny_twist, combo_hash, source)
        VALUES (?,?,?,?,?,?,?,?,?)
        ON CONFLICT (family_id, greeting_date) DO NOTHING
        """,
        Ulids.next(), familyId, java.sql.Date.valueOf(date), greeting, poem.lines(), poem.attribution(),
        poem.appreciation(),
        Hashes.sha256Hex(greeting + "|" + poem.lines() + "|" + poem.attribution() + "|" + poem.appreciation()),
        source);
  }

  private void refreshPoem(String familyId, LocalDate date) {
    DailyPoem poem = DailyPoemSelector.poemFor(date);
    String greeting = jdbc.queryForObject(
        "SELECT greeting_text FROM daily_greeting WHERE family_id = ? AND greeting_date = ?",
        String.class, familyId, java.sql.Date.valueOf(date));
    if (greeting == null) {
      return;
    }
    jdbc.update(
        """
        UPDATE daily_greeting
        SET quote_text = ?, quote_author = ?, funny_twist = ?, combo_hash = ?
        WHERE family_id = ? AND greeting_date = ?
        """,
        poem.lines(), poem.attribution(), poem.appreciation(),
        Hashes.sha256Hex(greeting + "|" + poem.lines() + "|" + poem.attribution() + "|" + poem.appreciation()),
        familyId, java.sql.Date.valueOf(date));
  }

  Map<String, Object> safeFallback(LocalDate date) {
    List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM greeting_fallback_bank ORDER BY seq");
    List<Map<String, Object>> safe = rows.stream().filter(row -> !GreetingCopy.greetingUnsafe(row)).toList();
    DailyPoem poem = DailyPoemSelector.poemFor(date);
    if (safe.isEmpty()) {
      Map<String, Object> fallback = new LinkedHashMap<>();
      fallback.put("greeting_text", "每一次坚持都值得开心");
      fallback.put("quote_text", poem.lines());
      fallback.put("quote_author", poem.attribution());
      fallback.put("funny_twist", poem.appreciation());
      return fallback;
    }
    int idx = Math.floorMod((int) date.toEpochDay(), safe.size());
    Map<String, Object> chosen = new LinkedHashMap<>(safe.get(idx));
    chosen.put("quote_text", poem.lines());
    chosen.put("quote_author", poem.attribution());
    chosen.put("funny_twist", poem.appreciation());
    return chosen;
  }

  private static void applyPoem(Map<String, Object> view, LocalDate date) {
    DailyPoem poem = DailyPoemSelector.poemFor(date);
    view.put("quoteText", poem.lines());
    view.put("quoteAuthor", poem.attribution());
    view.put("funnyTwist", poem.appreciation());
  }

  private static Object first(Map<String, Object> src, String snake, String camel) {
    if (src.containsKey(snake) && src.get(snake) != null) {
      return src.get(snake);
    }
    return src.get(camel);
  }
}
