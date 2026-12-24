package me.daddycoach.common;

import java.text.BreakIterator;
import java.util.Locale;

public final class Graphemes {
  private Graphemes() {}

  public static int count(String text) {
    if (text == null || text.isEmpty()) {
      return 0;
    }
    BreakIterator it = BreakIterator.getCharacterInstance(Locale.ROOT);
    it.setText(text);
    int count = 0;
    int start = it.first();
    for (int end = it.next(); end != BreakIterator.DONE; start = end, end = it.next()) {
      if (end > start) {
        count++;
      }
    }
    return count;
  }
}
