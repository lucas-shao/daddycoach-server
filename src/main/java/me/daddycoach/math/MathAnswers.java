package me.daddycoach.math;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MathAnswers {
  private static final Pattern NUMBER = Pattern.compile("(-?\\d+(?:\\.\\d+)?)");

  private MathAnswers() {}

  public static boolean blank(String text) {
    return text == null || text.trim().isEmpty();
  }

  public static boolean invalid(String text) {
    if (blank(text)) {
      return true;
    }
    String t = text.trim();
    return !NUMBER.matcher(t).find() && t.length() < 1;
  }

  public static boolean looksNumeric(String text) {
    return text != null && NUMBER.matcher(text).find();
  }

  public static String lastNumber(String text) {
    if (text == null) {
      return null;
    }
    Matcher m = NUMBER.matcher(text.replace(",", ""));
    String last = null;
    while (m.find()) {
      last = m.group(1);
    }
    return last;
  }

  public static boolean numericEquals(String answer, String expected) {
    String a = lastNumber(answer);
    String e = lastNumber(expected);
    if (a == null || e == null) {
      return false;
    }
    try {
      return new BigDecimal(a).compareTo(new BigDecimal(e)) == 0;
    } catch (Exception ex) {
      return a.equals(e);
    }
  }

  public static boolean unitMissing(String answer, String unit) {
    if (unit == null || unit.isBlank() || answer == null) {
      return false;
    }
    return numericEquals(answer, answer) && !answer.contains(unit);
  }

  public static String normalize(String text) {
    return text == null ? "" : text.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
  }
}
