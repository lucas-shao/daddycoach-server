package me.daddycoach.checkin;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class GreetingCopyTest {
  @Test
  void detectsForbiddenLearningKeywords() {
    assertTrue(GreetingCopy.containsForbidden("今天去做数学题"));
    assertTrue(GreetingCopy.containsForbidden("英文句子"));
    assertTrue(GreetingCopy.containsForbidden("英语练习"));
    assertTrue(GreetingCopy.containsForbidden("今天记得练英语"));
    assertFalse(GreetingCopy.containsForbidden("今天阅读了三十分钟"));
    assertTrue(GreetingCopy.containsForbidden("不会的单词"));
    assertTrue(GreetingCopy.containsForbidden("一起做题"));
    assertTrue(GreetingCopy.containsForbidden("开始跟读"));
    assertTrue(GreetingCopy.containsForbidden("看看错题"));
    assertFalse(GreetingCopy.containsForbidden("弹错一个音也没关系，慢慢来"));
  }

  @Test
  void restrictedPromptKeepsWarmthAndForbidsLearningWords() {
    String prompt = GreetingCopy.restrictedPrompt("date=2026-12-25");
    assertTrue(prompt.contains("亲情"));
    assertTrue(prompt.contains("数学"));
    assertTrue(prompt.contains("禁止"));
    assertTrue(prompt.contains("每日一诗"));
    assertTrue(GreetingCopy.greetingUnsafe(Map.of(
        "greetingText", "今天的英文可以先听一遍再开口",
        "quoteText", "听君一席话",
        "quoteAuthor", "俗语",
        "funnyTwist", "先听示范")));
    assertFalse(GreetingCopy.greetingUnsafe(Map.of(
        "greetingText", "今天也按自己的节奏来，爸爸在这儿给你加油。",
        "quoteText", "学而不思则罔",
        "quoteAuthor", "孔子",
        "funnyTwist", "慢慢来")));
  }
}
