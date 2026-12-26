package me.daddycoach.checkin;

import java.util.List;
import java.util.Map;

public final class GreetingCopy {
  public static final List<String> FORBIDDEN = List.of("数学", "英文", "英语", "单词", "做题", "跟读", "错题");
  public static final String WEEKLY_PROMPT = """
      请为小朋友生成今日爸爸问候。主题仅限亲情、兴趣运动（钢琴、舞蹈、跳绳、颠球）和日常鼓励。
      禁止出现以下词语：数学、英文、英语、单词、做题、跟读、错题。
      输出 JSON：greetingText, quoteText, quoteAuthor, funnyTwist。
      """;

  private GreetingCopy() {}

  public static boolean containsForbidden(String text) {
    if (text == null || text.isBlank()) {
      return false;
    }
    for (String word : FORBIDDEN) {
      if (text.contains(word)) {
        return true;
      }
    }
    return false;
  }

  public static boolean greetingUnsafe(Map<String, Object> greeting) {
    if (greeting == null) {
      return true;
    }
    return containsForbidden(string(greeting.get("greetingText"), greeting.get("greeting_text")))
        || containsForbidden(string(greeting.get("quoteText"), greeting.get("quote_text")))
        || containsForbidden(string(greeting.get("quoteAuthor"), greeting.get("quote_author")))
        || containsForbidden(string(greeting.get("funnyTwist"), greeting.get("funny_twist")));
  }

  public static String restrictedPrompt(String original) {
    String base = original == null ? "" : original;
    if (base.contains("禁止出现以下词语")) {
      return base;
    }
    return WEEKLY_PROMPT + "\n" + base;
  }

  private static String string(Object primary, Object fallback) {
    Object value = primary != null ? primary : fallback;
    return value == null ? "" : String.valueOf(value);
  }
}
