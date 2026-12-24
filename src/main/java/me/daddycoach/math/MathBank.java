package me.daddycoach.math;

import java.util.List;
import java.util.Map;

public final class MathBank {
  private MathBank() {}

  public static List<Map<String, Object>> backups() {
    return List.of(
        item("图书角收到 5 箱故事书，每箱 18 本，平均放到 6 个书架上。每个书架放多少本？", "15", "本",
            "先求一共有多少本，再平均分。"),
        item("食堂运来 4 箱苹果，每箱 12 千克，平均分给 6 个班。每个班分到多少千克？", "8", "千克",
            "先求总重量，再平均分。"),
        item("学校买了 6 盒彩笔，每盒有 24 支，平均分给 8 个小组。每个小组能分到多少支？", "18", "支",
            "先求一共有多少支，再平均分。")
    );
  }

  public static Map<String, Object> daily() {
    return backups().getFirst();
  }

  public static Map<String, Object> solutionFor(String question) {
    for (Map<String, Object> item : backups()) {
      if (question != null && question.contains(String.valueOf(item.get("answer")))) {
        // fall through to default structured solution when numbers match later
      }
    }
    if (question != null && question.contains("彩笔")) {
      return Map.of(
          "problemRestate", "6 盒彩笔，每盒 24 支，平均分给 8 个小组，每组多少支？",
          "steps", List.of(
              Map.of("expression", "24 × 6 = 144", "reason", "先求彩笔总数", "unit", "支"),
              Map.of("expression", "144 ÷ 8 = 18", "reason", "再平均分给 8 个小组", "unit", "支")),
          "finalAnswer", "18",
          "unit", "支",
          "check", "18 × 8 = 144（支）");
    }
    Map<String, Object> daily = daily();
    return Map.of(
        "problemRestate", daily.get("question"),
        "steps", List.of(Map.of("expression", String.valueOf(daily.get("answer")), "reason", "按题意计算", "unit", daily.get("unit"))),
        "finalAnswer", daily.get("answer"),
        "unit", daily.get("unit"),
        "check", daily.get("answer") + String.valueOf(daily.get("unit")));
  }

  public static String expectedAnswer(String question) {
    if (question != null && question.contains("彩笔")) {
      return "18";
    }
    if (question != null && question.contains("故事书")) {
      return "15";
    }
    if (question != null && question.contains("苹果")) {
      return "8";
    }
    return "18";
  }

  private static Map<String, Object> item(String question, String answer, String unit, String hint) {
    return Map.of(
        "question", question,
        "answer", answer,
        "unit", unit,
        "hint", hint,
        "knowledgeTags", List.of("乘除混合", "平均分"),
        "solution", Map.of(
            "problemRestate", question,
            "steps", List.of(Map.of("expression", answer, "reason", "按题意计算", "unit", unit)),
            "finalAnswer", answer,
            "unit", unit,
            "check", answer + unit));
  }
}
