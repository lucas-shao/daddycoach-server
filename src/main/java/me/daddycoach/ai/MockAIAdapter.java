package me.daddycoach.ai;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import me.daddycoach.report.ReportSummaries;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "daddycoach.ai.adapter", havingValue = "mock")
public class MockAIAdapter implements AIAdapter {
  private final ObjectMapper mapper;

  public MockAIAdapter(ObjectMapper mapper) {
    this.mapper = mapper;
  }

  @Override
  public <T> AIResult<T> run(AITask<T> task) {
    String prompt = task.promptText() == null ? "" : task.promptText();
    if (prompt.contains("__DEGRADE__")) {
      return AIResult.degraded(AIFailure.AI_UNAVAILABLE, 1);
    }
    Object payload = switch (task.type()) {
      case RECOGNITION_OCR -> ocr(prompt);
      case MATH_GUIDE -> mathGuide(prompt);
      case VARIANT_GENERATE -> variants(prompt);
      case REPORT_SUMMARY -> report(prompt);
      case ENGLISH_FEEDBACK -> englishFeedback(prompt);
      case DAILY_GREETING -> greeting(prompt);
      default -> Map.of("ok", true);
    };
    try {
      T value = mapper.convertValue(payload, task.outputType());
      return AIResult.ok(value, 1);
    } catch (Exception e) {
      return AIResult.degraded(AIFailure.AI_INVALID_OUTPUT, 1);
    }
  }

  private Map<String, Object> ocr(String prompt) {
    boolean english = prompt.toLowerCase().contains("english");
    int regions = 1;
    if (prompt.contains("regionCount=")) {
      try {
        regions = Integer.parseInt(prompt.replaceAll("(?s).*regionCount=(\\d+).*", "$1"));
      } catch (Exception ignored) {
        regions = english ? 2 : 1;
      }
    }
    List<Map<String, Object>> items = new ArrayList<>();
    for (int i = 1; i <= Math.max(1, regions); i++) {
      Map<String, Object> region = new LinkedHashMap<>();
      region.put("order", i);
      region.put("text", english
          ? (i == 1 ? "I usually get up at seven." : "She is eight years old.")
          : "学校买了 6 盒彩笔，每盒有 24 支，平均分给 8 个小组。每个小组能分到多少支？");
      region.put("confidence", 0.93);
      region.put("uncertainTokens", List.of());
      region.put("warnings", List.of());
      items.add(region);
    }
    return Map.of("regions", items);
  }

  private Map<String, Object> mathGuide(String prompt) {
    int hintLevel = 1;
    if (prompt.contains("hintLevel=")) {
      try {
        hintLevel = Integer.parseInt(prompt.replaceAll("(?s).*hintLevel=(\\d+).*", "$1"));
      } catch (Exception ignored) {
        hintLevel = 1;
      }
    }
    String stage = prompt.contains("stage=try") || prompt.contains("stage=explain") ? "try" : "think";
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("stage", stage);
    out.put("question", "think".equals(stage)
        ? "最后要找的是彩笔总数，还是每个小组的数量？"
        : "每盒有 24 支，一共有 6 盒，可以先算什么？");
    out.put("options", List.of(
        Map.of("id", "A", "text", "彩笔总数"),
        Map.of("id", "B", "text", "每个小组的数量")));
    out.put("hintLevel", Math.min(3, Math.max(1, hintLevel)));
    out.put("knowledgeTags", List.of("乘除混合", "平均分"));
    out.put("confidence", 0.9);
    out.put("allowedActions", List.of("answer", "ask", "hint", "dont_know", "final_answer"));
    out.put("feedback", "我们一步一步来想。");
    out.put("finalAnswer", "18");
    out.put("unit", "支");
    out.put("solution", Map.of(
        "problemRestate", "6 盒彩笔，每盒 24 支，平均分给 8 个小组，每组多少支？",
        "steps", List.of(
            Map.of("expression", "24 × 6 = 144", "reason", "先求彩笔总数", "unit", "支"),
            Map.of("expression", "144 ÷ 8 = 18", "reason", "再平均分给 8 个小组", "unit", "支")),
        "finalAnswer", "18",
        "unit", "支",
        "check", "18 × 8 = 144（支）"));
    return out;
  }

  private Map<String, Object> variants(String prompt) {
    List<Map<String, Object>> items = new ArrayList<>();
    items.add(variant(
        "图书角收到 5 箱故事书，每箱 18 本，平均放到 6 个书架上。每个书架放多少本？",
        "15", "本", "先求一共有多少本，再平均分。"));
    items.add(variant(
        "食堂运来 4 箱苹果，每箱 12 千克，平均分给 6 个班。每个班分到多少千克？",
        "8", "千克", "先求总重量，再平均分。"));
    if (prompt.contains("daily")) {
      return Map.of("items", List.of(items.getFirst()));
    }
    return Map.of("items", items);
  }

  private Map<String, Object> variant(String question, String answer, String unit, String hint) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("question", question);
    item.put("answer", answer);
    item.put("unit", unit);
    item.put("hint", hint);
    item.put("knowledgeTags", List.of("乘除混合", "平均分"));
    item.put("solution", Map.of(
        "problemRestate", question,
        "steps", List.of(Map.of("expression", answer, "reason", "按题意计算", "unit", unit)),
        "finalAnswer", answer,
        "unit", unit,
        "check", answer + unit));
    return item;
  }

  private Map<String, Object> englishFeedback(String prompt) {
    List<Map<String, Object>> comparison = new ArrayList<>();
    comparison.add(Map.of("target", "usually", "recognized", prompt.contains("usual") ? "usual" : "usually",
        "match", !prompt.contains("usual get")));
    List<Map<String, Object>> focus = new ArrayList<>();
    if (prompt.contains("usual") && !prompt.toLowerCase().contains("recognized=i usually")) {
      focus.add(Map.of("word", "usually", "position", 1, "suggestion", "再听一遍 usually"));
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("comparison", comparison);
    out.put("focusWords", focus);
    out.put("feedback", focus.isEmpty()
        ? "读得很清楚，继续保持。"
        : "我们再听一遍 usually，然后一起慢慢读。");
    return out;
  }

  private Map<String, Object> greeting(String prompt) {
    if (prompt.contains("__FORBIDDEN_GREETING__")) {
      return Map.of(
          "greetingText", "今天去做数学题吧",
          "quoteText", "学而不思则罔",
          "quoteAuthor", "孔子",
          "funnyTwist", "做题也要开心");
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("greetingText", "今天也按自己的节奏来，爸爸为你加油。");
    out.put("quoteText", "千里之行，始于足下。");
    out.put("quoteAuthor", "老子");
    out.put("funnyTwist", "跳绳也是从一个开始。");
    return out;
  }

  private Map<String, Object> report(String prompt) {
    try {
      Map<String, Object> facts = mapper.readValue(prompt, new TypeReference<Map<String, Object>>() {});
      return ReportSummaries.fromFacts(facts);
    } catch (Exception e) {
      return ReportSummaries.fromFacts(Map.of());
    }
  }
}
