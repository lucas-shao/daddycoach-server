package me.daddycoach.poetry;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Gregorian-to-lunar conversion for 1900-01-31 through 2099.
 * Month lengths follow the Hong Kong Observatory tables used by the
 * public lunar-date encoding (leap month in the low nibble).
 */
public final class ChineseLunarCalendar {
  private static final LocalDate START = LocalDate.of(1900, 1, 31);
  private static final int[] YEAR_INFO = {
      0x04bd8, 0x04ae0, 0x0a570, 0x054d5, 0x0d260, 0x0d950, 0x16554, 0x056a0, 0x09ad0, 0x055d2,
      0x04ae0, 0x0a5b6, 0x0a4d0, 0x0d250, 0x1d255, 0x0b540, 0x0d6a0, 0x0ada2, 0x095b0, 0x14977,
      0x04970, 0x0a4b0, 0x0b4b5, 0x06a50, 0x06d40, 0x1ab54, 0x02b60, 0x09570, 0x052f2, 0x04970,
      0x06566, 0x0d4a0, 0x0ea50, 0x16a95, 0x05ad0, 0x02b60, 0x186e3, 0x092e0, 0x1c8d7, 0x0c950,
      0x0d4a0, 0x1d8a6, 0x0b550, 0x056a0, 0x1a5b4, 0x025d0, 0x092d0, 0x0d2b2, 0x0a950, 0x0b557,
      0x06ca0, 0x0b550, 0x15355, 0x04da0, 0x0a5b0, 0x14573, 0x052b0, 0x0a9a8, 0x0e950, 0x06aa0,
      0x0aea6, 0x0ab50, 0x04b60, 0x0aae4, 0x0a570, 0x05260, 0x0f263, 0x0d950, 0x05b57, 0x056a0,
      0x096d0, 0x04dd5, 0x04ad0, 0x0a4d0, 0x0d4d4, 0x0d250, 0x0d558, 0x0b540, 0x0b6a0, 0x195a6,
      0x095b0, 0x049b0, 0x0a974, 0x0a4b0, 0x0b27a, 0x06a50, 0x06d40, 0x0af46, 0x0ab60, 0x09570,
      0x04af5, 0x04970, 0x064b0, 0x074a3, 0x0ea50, 0x06b58, 0x05ac0, 0x0ab60, 0x096d5, 0x092e0,
      0x0c960, 0x0d954, 0x0d4a0, 0x0da50, 0x07552, 0x056a0, 0x0abb7, 0x025d0, 0x092d0, 0x0cab5,
      0x0a950, 0x0b4a0, 0x0baa4, 0x0ad50, 0x055d9, 0x04ba0, 0x0a5b0, 0x15176, 0x052b0, 0x0a930,
      0x07954, 0x06aa0, 0x0ad50, 0x05b52, 0x04b60, 0x0a6e6, 0x0a4e0, 0x0d260, 0x0ea65, 0x0d530,
      0x05aa0, 0x076a3, 0x096d0, 0x04afb, 0x04ad0, 0x0a4d0, 0x1d0b6, 0x0d250, 0x0d520, 0x0dd45,
      0x0b5a0, 0x056d0, 0x055b2, 0x049b0, 0x0a577, 0x0a4b0, 0x0aa50, 0x1b255, 0x06d20, 0x0ada0,
      0x14b63, 0x09370, 0x049f8, 0x04970, 0x064b0, 0x168a6, 0x0ea50, 0x06aa0, 0x1a6c4, 0x0aae0,
      0x092e0, 0x0d2e3, 0x0c960, 0x0d557, 0x0d4a0, 0x0da50, 0x05d55, 0x056a0, 0x0a6d0, 0x055d4,
      0x052d0, 0x0a9b8, 0x0a950, 0x0b4a0, 0x0b6a6, 0x0ad50, 0x055a0, 0x0aba4, 0x0a5b0, 0x052b0,
      0x0b273, 0x06930, 0x07337, 0x06aa0, 0x0ad50, 0x14b55, 0x04b60, 0x0a570, 0x054e4, 0x0d160,
      0x0e968, 0x0d520, 0x0daa0, 0x16aa6, 0x056d0, 0x04ae0, 0x0a9d4, 0x0a2d0, 0x0d150, 0x0f252
  };

  private ChineseLunarCalendar() {}

  public record LunarDate(int year, int month, int day, boolean leapMonth) {}

  public static LunarDate fromSolar(LocalDate solar) {
    if (solar.isBefore(START) || solar.getYear() >= 2100) {
      throw new IllegalArgumentException("date out of lunar range: " + solar);
    }
    int offset = (int) ChronoUnit.DAYS.between(START, solar);
    int year = 1900;
    for (int info : YEAR_INFO) {
      int yearDays = yearDays(info);
      if (offset < yearDays) {
        return monthDay(year, info, offset);
      }
      offset -= yearDays;
      year++;
    }
    throw new IllegalArgumentException("date out of lunar range: " + solar);
  }

  public static boolean isNewYearEve(LocalDate solar) {
    LunarDate tomorrow = fromSolar(solar.plusDays(1));
    return tomorrow.month() == 1 && tomorrow.day() == 1 && !tomorrow.leapMonth();
  }

  private static LunarDate monthDay(int year, int info, int offset) {
    int leap = info % 16;
    int cursor = 0;
    for (int month = 1; month <= 12; month++) {
      int days = monthDays(info, month, false);
      if (offset < cursor + days) {
        return new LunarDate(year, month, offset - cursor + 1, false);
      }
      cursor += days;
      if (leap == month) {
        int leapDays = monthDays(info, month, true);
        if (offset < cursor + leapDays) {
          return new LunarDate(year, month, offset - cursor + 1, true);
        }
        cursor += leapDays;
      }
    }
    throw new IllegalStateException("lunar offset overflow for " + year);
  }

  private static int monthDays(int info, int month, boolean leap) {
    if (leap) {
      return ((info >> 16) % 2) + 29;
    }
    return ((info >> (16 - month)) % 2) + 29;
  }

  private static int yearDays(int info) {
    int days = 29 * 12;
    boolean leap = info % 16 != 0;
    if (leap) {
      days += 29;
    }
    int bits = info / 16;
    int count = 12 + (leap ? 1 : 0);
    for (int i = 0; i < count; i++) {
      if (bits % 2 == 1) {
        days++;
      }
      bits /= 2;
    }
    return days;
  }
}
