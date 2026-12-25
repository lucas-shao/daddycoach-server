package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import me.daddycoach.ai.AIResult;
import me.daddycoach.ai.AIStatus;
import me.daddycoach.ai.AITask;
import me.daddycoach.ai.AITaskType;
import me.daddycoach.ai.MockAIAdapter;
import org.junit.jupiter.api.Test;

class MockAIAdapterReportTest {
  private final MockAIAdapter adapter = new MockAIAdapter(new ObjectMapper());

  @Test
  void restDayReportIsGroundedInFacts() {
    Map<String, Object> facts = Map.of(
        "checkInSummary", Map.of("status", "unplanned", "plannedCount", 0, "completedCount", 0),
        "mathSummary", Map.of("sessions", 0),
        "englishSummary", Map.of("distinctSentences", 0),
        "activitySummary", List.of());
    Map<String, Object> report = run(facts);
    String blob = report.get("summary") + " " + report.get("attentionItems");
    assertFalse(blob.contains("按计划完成了练习"));
    assertFalse(blob.contains("平均分"));
    assertFalse(blob.contains("数学卡点"));
  }

  @Test
  void mathDayMentionsActualSessionCount() {
    Map<String, Object> facts = Map.of(
        "checkInSummary", Map.of("status", "completed", "plannedCount", 1, "completedCount", 1),
        "mathSummary", Map.of("sessions", 1, "firstIndependentCorrectRate", 1.0),
        "englishSummary", Map.of("distinctSentences", 0),
        "activitySummary", List.of());
    Map<String, Object> report = run(facts);
    assertTrue(String.valueOf(report.get("summary")).contains("数学练习了1次"));
    assertFalse(String.valueOf(report.get("summary")).contains("平均分"));
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> run(Map<String, Object> facts) {
    try {
      String json = new ObjectMapper().writeValueAsString(facts);
      AITask<Map> task = new AITask<>(AITaskType.REPORT_SUMMARY, json, List.of(), Map.class, "{}",
          Instant.now().plusSeconds(5), AITask.Priority.BACKGROUND);
      AIResult<Map<String, Object>> result = (AIResult<Map<String, Object>>) (AIResult<?>) adapter.run(task);
      assertEquals(AIStatus.OK, result.status());
      return result.value();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
