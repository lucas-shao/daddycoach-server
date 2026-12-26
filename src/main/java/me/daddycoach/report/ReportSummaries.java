package me.daddycoach.report;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ReportSummaries {
  private ReportSummaries() {}

  public static Map<String, Object> fromFacts(Map<String, Object> facts) {
    Facts parsed = Facts.from(facts);
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("summary", parsed.summary());
    out.put("attentionItems", parsed.attentionItems());
    return out;
  }

  public static Map<String, Object> ground(Map<String, Object> facts, Object summary, Object attentionItems) {
    Facts parsed = Facts.from(facts);
    String text = summary == null ? "" : String.valueOf(summary);
    List<Map<String, Object>> items = attentionList(attentionItems);
    if (text.isBlank() || contradicts(parsed, text, items)) {
      return fromFacts(facts);
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("summary", text);
    out.put("attentionItems", items);
    return out;
  }

  static boolean contradicts(Facts facts, String summary, List<Map<String, Object>> attentionItems) {
    String blob = summary + " " + attentionItems.stream()
        .map(item -> String.valueOf(item.getOrDefault("text", "")))
        .reduce("", (a, b) -> a + " " + b);
    if (facts.noPlannedPractice() && blob.contains("按计划完成了练习")) {
      return true;
    }
    if (facts.learningHidden() && mentionsLearning(blob)) {
      return true;
    }
    if (facts.mathSessions() <= 0 && mentionsFabricatedMath(blob)) {
      return true;
    }
    if (facts.mathSessions() > 0 && blob.contains("平均分") && !facts.rawContains("平均分")) {
      return true;
    }
    return facts.mathSessions() > 0 && blob.contains("数学卡点") && !facts.rawContains("数学卡点")
        && !facts.rawContains("difficulty_point") && !facts.rawContains("stuckPoints");
  }

  private static boolean mentionsFabricatedMath(String blob) {
    return blob.contains("平均分")
        || blob.contains("数学卡点")
        || blob.contains("数学上还在练习")
        || blob.contains("今天的数学");
  }

  private static boolean mentionsLearning(String blob) {
    return mentionsFabricatedMath(blob)
        || blob.contains("数学")
        || blob.contains("英文")
        || blob.contains("英语")
        || blob.contains("单词")
        || blob.contains("做题")
        || blob.contains("跟读")
        || blob.contains("错题");
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> attentionList(Object raw) {
    if (!(raw instanceof List<?> list)) {
      return List.of();
    }
    List<Map<String, Object>> items = new ArrayList<>();
    for (Object item : list) {
      if (item instanceof Map<?, ?> map) {
        items.add((Map<String, Object>) map);
      } else if (item != null) {
        items.add(Map.of("text", String.valueOf(item), "factRefs", List.of()));
      }
    }
    return items;
  }

  record Facts(
      String status,
      int plannedCount,
      int completedCount,
      int mathSessions,
      Double mathRate,
      int englishSentences,
      List<Map<String, Object>> activities,
      String rawJson,
      boolean learningHidden
  ) {
    static Facts from(Map<String, Object> facts) {
      Map<String, Object> source = facts == null ? Map.of() : facts;
      Map<String, Object> checkIn = asMap(source.get("checkInSummary"));
      boolean learningHidden = source.containsKey("mathSummary") && source.get("mathSummary") == null
          && source.containsKey("englishSummary") && source.get("englishSummary") == null;
      Map<String, Object> math = learningHidden ? Map.of() : asMap(source.get("mathSummary"));
      Map<String, Object> english = learningHidden ? Map.of() : asMap(source.get("englishSummary"));
      return new Facts(
          string(checkIn.get("status")),
          integer(checkIn.get("plannedCount")),
          integer(checkIn.get("completedCount")),
          learningHidden ? 0 : integer(math.get("sessions")),
          learningHidden ? null : decimal(math.get("firstIndependentCorrectRate")),
          learningHidden ? 0 : integer(english.get("distinctSentences")),
          asMapList(source.get("activitySummary")),
          String.valueOf(source),
          learningHidden);
    }

    boolean noPlannedPractice() {
      return plannedCount <= 0 || "rest".equals(status) || "unplanned".equals(status);
    }

    boolean rawContains(String token) {
      return rawJson != null && rawJson.contains(token);
    }

    String summary() {
      if (noPlannedPractice() && activities.isEmpty() && (learningHidden || (mathSessions <= 0 && englishSentences <= 0))) {
        return "今天是休息日，没有安排练习。";
      }
      StringBuilder sb = new StringBuilder();
      if (noPlannedPractice()) {
        sb.append(activities.isEmpty() ? "今天没有安排计划练习。" : "今天没有安排计划练习，记录了兴趣活动。");
      } else if (plannedCount > 0 && completedCount >= plannedCount) {
        sb.append("今天按计划完成了练习。");
      } else if (completedCount > 0) {
        sb.append("今天完成了部分计划练习。");
      } else {
        sb.append("今天的计划练习还没有全部完成。");
      }
      if (!activities.isEmpty() && !noPlannedPractice()) {
        sb.append(activityPhrase());
      } else if (!activities.isEmpty() && noPlannedPractice() && sb.indexOf("兴趣活动") < 0) {
        sb.append(activityPhrase());
      }
      if (!learningHidden && mathSessions > 0) {
        sb.append("数学练习了").append(mathSessions).append("次");
        if (mathRate != null) {
          sb.append("，独立首次正确率").append(Math.round(mathRate * 100)).append("%");
        }
        sb.append("。");
      }
      if (!learningHidden && englishSentences > 0) {
        sb.append("英语练习了").append(englishSentences).append("句。");
      }
      return sb.toString();
    }

    List<Map<String, Object>> attentionItems() {
      List<Map<String, Object>> items = new ArrayList<>();
      if (!noPlannedPractice() && completedCount < plannedCount) {
        items.add(Map.of("text", "还有计划练习没有完成，可以一起看看原因。", "factRefs", List.of(1)));
      }
      if (!learningHidden && mathSessions > 0 && mathRate != null && mathRate < 0.8) {
        items.add(Map.of("text", "可以再看看今天的数学练习。", "factRefs", List.of(1)));
      }
      return items;
    }

    private String activityPhrase() {
      List<String> parts = new ArrayList<>();
      for (Map<String, Object> activity : activities) {
        String name = string(activity.get("name"));
        Object value = activity.get("value");
        String unit = string(activity.get("unit"));
        if (name.isBlank()) {
          continue;
        }
        if (value == null) {
          parts.add(name);
        } else {
          parts.add(name + value + unit);
        }
      }
      if (parts.isEmpty()) {
        return "";
      }
      return "活动记录：" + String.join("、", parts) + "。";
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> asMap(Object raw) {
    if (raw instanceof Map<?, ?> map) {
      return (Map<String, Object>) map;
    }
    return Map.of();
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> asMapList(Object raw) {
    if (!(raw instanceof List<?> list)) {
      return List.of();
    }
    List<Map<String, Object>> items = new ArrayList<>();
    for (Object item : list) {
      if (item instanceof Map<?, ?> map) {
        items.add((Map<String, Object>) map);
      }
    }
    return items;
  }

  private static String string(Object raw) {
    return raw == null ? "" : String.valueOf(raw);
  }

  private static int integer(Object raw) {
    if (raw instanceof Number n) {
      return n.intValue();
    }
    if (raw == null) {
      return 0;
    }
    try {
      return Integer.parseInt(String.valueOf(raw));
    } catch (Exception e) {
      return 0;
    }
  }

  private static Double decimal(Object raw) {
    if (raw instanceof Number n) {
      return n.doubleValue();
    }
    return null;
  }
}
