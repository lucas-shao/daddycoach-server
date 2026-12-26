package me.daddycoach.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReportSummariesTest {
  @Test
  void restDayDoesNotClaimPracticeOrMathStuckPoints() {
    Map<String, Object> facts = Map.of(
        "checkInSummary", Map.of("status", "rest", "plannedCount", 0, "completedCount", 0),
        "mathSummary", Map.of("sessions", 0),
        "englishSummary", Map.of("distinctSentences", 0),
        "activitySummary", List.of());
    Map<String, Object> grounded = ReportSummaries.ground(
        facts,
        "今天按计划完成了练习，数学上还在练习平均分。",
        List.of(Map.of("text", "可以再看看今天的数学卡点。", "factRefs", List.of(1))));
    String blob = grounded.get("summary") + " " + grounded.get("attentionItems");
    assertFalse(blob.contains("按计划完成了练习"));
    assertFalse(blob.contains("平均分"));
    assertFalse(blob.contains("数学卡点"));
    assertTrue(String.valueOf(grounded.get("summary")).contains("休息日"));
  }

  @Test
  void activeDayWithoutMathOmitsFabricatedMathStuckPoints() {
    Map<String, Object> facts = Map.of(
        "checkInSummary", Map.of("status", "completed", "plannedCount", 2, "completedCount", 2),
        "mathSummary", Map.of("sessions", 0),
        "englishSummary", Map.of("distinctSentences", 0),
        "activitySummary", List.of(Map.of("name", "跳绳", "value", 86, "unit", "个")));
    Map<String, Object> generated = ReportSummaries.fromFacts(facts);
    String blob = generated.get("summary") + " " + generated.get("attentionItems");
    assertTrue(String.valueOf(generated.get("summary")).contains("按计划完成了练习"));
    assertFalse(blob.contains("平均分"));
    assertFalse(blob.contains("数学卡点"));
  }

  @Test
  void hiddenLearningFactsOmitMathAndEnglishCopy() {
    Map<String, Object> facts = new java.util.LinkedHashMap<>();
    facts.put("checkInSummary", Map.of("status", "rest", "plannedCount", 0, "completedCount", 0));
    facts.put("mathSummary", null);
    facts.put("englishSummary", null);
    facts.put("challengeSummary", null);
    facts.put("activitySummary", List.of());
    Map<String, Object> grounded = ReportSummaries.ground(
        facts,
        "今天按计划完成了练习，数学练习了1次，英语练习了2句。",
        List.of(Map.of("text", "可以再看看今天的数学练习。", "factRefs", List.of(1))));
    String blob = grounded.get("summary") + " " + grounded.get("attentionItems");
    assertFalse(blob.contains("数学"));
    assertTrue(String.valueOf(grounded.get("summary")).contains("休息日"));
  }

  @Test
  void hiddenLearningAllowsOrdinaryEnglishMinutesAndStillRejectsFollowReadCopy() {
    Map<String, Object> facts = new java.util.LinkedHashMap<>();
    facts.put("checkInSummary", Map.of("status", "completed", "plannedCount", 2, "completedCount", 2));
    facts.put("mathSummary", null);
    facts.put("englishSummary", null);
    facts.put("challengeSummary", null);
    facts.put("activitySummary", List.of(
        Map.of("name", "英语", "value", 20, "unit", "分钟"),
        Map.of("name", "阅读", "value", 30, "unit", "分钟")));

    Map<String, Object> allowed = ReportSummaries.ground(
        facts,
        "今天英语练习了20分钟，阅读了30分钟",
        List.of());
    assertEquals("今天英语练习了20分钟，阅读了30分钟", allowed.get("summary"));

    Map<String, Object> followRead = ReportSummaries.ground(
        facts, "英语跟读了5句", List.of());
    String followBlob = followRead.get("summary") + " " + followRead.get("attentionItems");
    assertFalse(followBlob.contains("跟读"));
    assertTrue(String.valueOf(followRead.get("summary")).contains("英语20分钟"));

    Map<String, Object> words = ReportSummaries.ground(
        facts, "英文单词发音更好了", List.of());
    String wordsBlob = words.get("summary") + " " + words.get("attentionItems");
    assertFalse(wordsBlob.contains("英文"));
    assertFalse(wordsBlob.contains("单词"));

    Map<String, Object> math = ReportSummaries.ground(
        facts, "数学做题很认真", List.of());
    String mathBlob = math.get("summary") + " " + math.get("attentionItems");
    assertFalse(mathBlob.contains("数学"));
    assertFalse(mathBlob.contains("做题"));
  }

  @Test
  void activeDayWithMathKeepsGroundedMathFacts() {
    Map<String, Object> facts = Map.of(
        "checkInSummary", Map.of("status", "partial", "plannedCount", 2, "completedCount", 1),
        "mathSummary", Map.of("sessions", 2, "firstIndependentCorrectRate", 0.5),
        "englishSummary", Map.of("distinctSentences", 0),
        "activitySummary", List.of());
    Map<String, Object> generated = ReportSummaries.fromFacts(facts);
    String summary = String.valueOf(generated.get("summary"));
    assertTrue(summary.contains("数学练习了2次"));
    assertTrue(summary.contains("独立首次正确率50%"));
    assertFalse(summary.contains("平均分"));
  }
}
