package me.daddycoach.poetry;

import java.time.LocalDate;
import java.util.List;

public final class DailyPoemSelector {
  private DailyPoemSelector() {}

  public static DailyPoem poemFor(LocalDate date) {
    LocalDate start = date.minusDays(40);
    DailyPoem prev = raw(start.minusDays(1));
    DailyPoem current = prev;
    for (LocalDate cursor = start; !cursor.isAfter(date); cursor = cursor.plusDays(1)) {
      current = raw(cursor);
      if (current.id().equals(prev.id()) || current.lines().equals(prev.lines())) {
        current = alternate(current, cursor);
      }
      prev = current;
    }
    return current;
  }

  public static String seasonOf(LocalDate date) {
    int month = date.getMonthValue();
    if (month >= 3 && month <= 5) {
      return "春";
    }
    if (month >= 6 && month <= 8) {
      return "夏";
    }
    if (month >= 9 && month <= 11) {
      return "秋";
    }
    return "冬";
  }

  static DailyPoem raw(LocalDate date) {
    String occasion = occasionOn(date);
    if (occasion != null) {
      DailyPoem dedicated = DailyPoemLibrary.occasionPoem(occasion);
      if (dedicated != null) {
        return dedicated;
      }
    }
    List<DailyPoem> pool = DailyPoemLibrary.seasonPoems(seasonOf(date));
    int idx = Math.floorMod((int) date.toEpochDay(), pool.size());
    return pool.get(idx);
  }

  static String occasionOn(LocalDate date) {
    if (date.getMonthValue() == 1 && date.getDayOfMonth() == 1) {
      return "元旦";
    }
    ChineseLunarCalendar.LunarDate lunar;
    try {
      lunar = ChineseLunarCalendar.fromSolar(date);
    } catch (IllegalArgumentException e) {
      lunar = null;
    }
    if (lunar != null && !lunar.leapMonth()) {
      if (lunar.month() == 1 && lunar.day() == 1) {
        return "春节";
      }
      if (lunar.month() == 1 && lunar.day() == 15) {
        return "元宵";
      }
      if (lunar.month() == 5 && lunar.day() == 5) {
        return "端午";
      }
      if (lunar.month() == 7 && lunar.day() == 7) {
        return "七夕";
      }
      if (lunar.month() == 8 && lunar.day() == 15) {
        return "中秋";
      }
      if (lunar.month() == 9 && lunar.day() == 9) {
        return "重阳";
      }
      if (lunar.month() == 12 && lunar.day() == 8) {
        return "腊八";
      }
    }
    if (lunar != null && ChineseLunarCalendar.isNewYearEve(date)) {
      return "除夕";
    }
    return SolarTermCalendar.termOn(date);
  }

  private static DailyPoem alternate(DailyPoem current, LocalDate date) {
    List<DailyPoem> pool = DailyPoemLibrary.seasonPoems(seasonOf(date));
    int idx = Math.floorMod((int) date.toEpochDay() + 1, pool.size());
    DailyPoem next = pool.get(idx);
    if (!next.id().equals(current.id()) && !next.lines().equals(current.lines())) {
      return next;
    }
    return pool.get(Math.floorMod(idx + 1, pool.size()));
  }
}
