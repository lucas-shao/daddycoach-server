package me.daddycoach.poetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import me.daddycoach.checkin.GreetingCopy;
import org.junit.jupiter.api.Test;

class DailyPoemSelectorTest {
  @Test
  void libraryHasSeasonalAndOccasionCoverage() {
    assertTrue(DailyPoemLibrary.seasonCount("春") >= 18);
    assertTrue(DailyPoemLibrary.seasonCount("夏") >= 18);
    assertTrue(DailyPoemLibrary.seasonCount("秋") >= 18);
    assertTrue(DailyPoemLibrary.seasonCount("冬") >= 18);
    assertTrue(DailyPoemLibrary.seasonCount("春")
        + DailyPoemLibrary.seasonCount("夏")
        + DailyPoemLibrary.seasonCount("秋")
        + DailyPoemLibrary.seasonCount("冬") >= 72);
    for (String occasion : List.of(
        "元旦", "除夕", "春节", "元宵", "清明", "端午", "七夕", "中秋", "重阳", "腊八",
        "立春", "雨水", "惊蛰", "春分", "谷雨", "立夏", "小满", "芒种", "夏至", "小暑",
        "大暑", "立秋", "处暑", "白露", "秋分", "寒露", "霜降", "立冬", "小雪", "大雪",
        "冬至", "小寒", "大寒")) {
      DailyPoem poem = DailyPoemLibrary.occasionPoem(occasion);
      assertTrue(poem != null, occasion);
      assertFalse(poem.lines().isBlank(), occasion);
      assertFalse(poem.attribution().isBlank(), occasion);
      assertFalse(poem.appreciation().isBlank(), occasion);
    }
  }

  @Test
  void everyLibraryEntryIsCompleteAndKidSafe() {
    Set<String> ids = new HashSet<>();
    for (DailyPoem poem : DailyPoemLibrary.allPoems()) {
      assertTrue(ids.add(poem.id()), poem.id());
      assertFalse(poem.lines().isBlank(), poem.id());
      assertFalse(poem.attribution().isBlank(), poem.id());
      assertFalse(poem.appreciation().isBlank(), poem.id());
      assertTrue(poem.attribution().contains("《") && poem.attribution().contains("》"), poem.attribution());
      assertTrue(poem.attribution().length() <= 64, poem.attribution());
      assertFalse(GreetingCopy.containsForbidden(poem.lines()), poem.lines());
      assertFalse(GreetingCopy.containsForbidden(poem.appreciation()), poem.appreciation());
    }
  }

  @Test
  void seasonalSelectionCoversFourSeasons() {
    assertEquals("冬", DailyPoemSelector.seasonOf(LocalDate.of(2026, 12, 27)));
    assertEquals("春", DailyPoemSelector.seasonOf(LocalDate.of(2026, 3, 15)));
    assertEquals("夏", DailyPoemSelector.seasonOf(LocalDate.of(2026, 7, 15)));
    assertEquals("秋", DailyPoemSelector.seasonOf(LocalDate.of(2026, 10, 15)));
    DailyPoem winter = DailyPoemSelector.poemFor(LocalDate.of(2026, 12, 27));
    assertTrue(DailyPoemLibrary.seasonPoems("冬").stream().anyMatch(poem -> poem.id().equals(winter.id())));
    DailyPoem spring = DailyPoemSelector.poemFor(LocalDate.of(2026, 4, 8));
    assertTrue(DailyPoemLibrary.seasonPoems("春").stream().anyMatch(poem -> poem.id().equals(spring.id())));
    DailyPoem summer = DailyPoemSelector.poemFor(LocalDate.of(2026, 7, 15));
    assertTrue(DailyPoemLibrary.seasonPoems("夏").stream().anyMatch(poem -> poem.id().equals(summer.id()))
        || DailyPoemSelector.occasionOn(LocalDate.of(2026, 7, 15)) != null);
    DailyPoem autumn = DailyPoemSelector.poemFor(LocalDate.of(2026, 10, 15));
    assertTrue(DailyPoemLibrary.seasonPoems("秋").stream().anyMatch(poem -> poem.id().equals(autumn.id()))
        || DailyPoemSelector.occasionOn(LocalDate.of(2026, 10, 15)) != null);
  }

  @Test
  void festivalAndSolarTermOverridesUseDedicatedPoems() {
    assertEquals("元旦", DailyPoemSelector.occasionOn(LocalDate.of(2026, 1, 1)));
    assertEquals(DailyPoemLibrary.occasionPoem("元旦").id(),
        DailyPoemSelector.poemFor(LocalDate.of(2026, 1, 1)).id());

    assertEquals("春节", DailyPoemSelector.occasionOn(LocalDate.of(2026, 2, 17)));
    assertEquals("除夕", DailyPoemSelector.occasionOn(LocalDate.of(2026, 2, 16)));
    assertEquals("端午", DailyPoemSelector.occasionOn(LocalDate.of(2026, 6, 19)));
    assertEquals("中秋", DailyPoemSelector.occasionOn(LocalDate.of(2026, 9, 25)));
    assertEquals("重阳", DailyPoemSelector.occasionOn(LocalDate.of(2026, 10, 18)));
    assertEquals("立春", DailyPoemSelector.occasionOn(LocalDate.of(2026, 2, 4)));
    assertEquals("清明", DailyPoemSelector.occasionOn(LocalDate.of(2026, 4, 5)));
    assertEquals("冬至", DailyPoemSelector.occasionOn(LocalDate.of(2026, 12, 22)));

    assertEquals(DailyPoemLibrary.occasionPoem("春节").lines(),
        DailyPoemSelector.poemFor(LocalDate.of(2026, 2, 17)).lines());
    assertEquals(DailyPoemLibrary.occasionPoem("端午").lines(),
        DailyPoemSelector.poemFor(LocalDate.of(2026, 6, 19)).lines());
    assertEquals(DailyPoemLibrary.occasionPoem("中秋").lines(),
        DailyPoemSelector.poemFor(LocalDate.of(2025, 10, 6)).lines());
    assertEquals(DailyPoemLibrary.occasionPoem("重阳").lines(),
        DailyPoemSelector.poemFor(LocalDate.of(2027, 10, 8)).lines());
  }

  @Test
  void sameDayIsIdempotent() {
    LocalDate date = LocalDate.of(2026, 12, 27);
    DailyPoem first = DailyPoemSelector.poemFor(date);
    DailyPoem second = DailyPoemSelector.poemFor(date);
    assertEquals(first, second);
  }

  @Test
  void consecutiveDaysDoNotRepeatWithinOrAcrossSeasons() {
    LocalDate start = LocalDate.of(2026, 1, 1);
    DailyPoem prev = DailyPoemSelector.poemFor(start);
    for (int i = 1; i <= 400; i++) {
      DailyPoem current = DailyPoemSelector.poemFor(start.plusDays(i));
      assertNotEquals(prev.lines(), current.lines(), start.plusDays(i).toString());
      prev = current;
    }
  }

  @Test
  void lunarFestivalsMatchVerifiedCivilDates() {
    assertEquals(new ChineseLunarCalendar.LunarDate(2026, 1, 1, false),
        ChineseLunarCalendar.fromSolar(LocalDate.of(2026, 2, 17)));
    assertEquals(new ChineseLunarCalendar.LunarDate(2026, 5, 5, false),
        ChineseLunarCalendar.fromSolar(LocalDate.of(2026, 6, 19)));
    assertEquals(new ChineseLunarCalendar.LunarDate(2026, 8, 15, false),
        ChineseLunarCalendar.fromSolar(LocalDate.of(2026, 9, 25)));
    assertEquals(new ChineseLunarCalendar.LunarDate(2026, 9, 9, false),
        ChineseLunarCalendar.fromSolar(LocalDate.of(2026, 10, 18)));
    assertTrue(ChineseLunarCalendar.isNewYearEve(LocalDate.of(2026, 2, 16)));
    assertTrue(ChineseLunarCalendar.isNewYearEve(LocalDate.of(2027, 2, 5)));
    assertEquals(new ChineseLunarCalendar.LunarDate(2025, 8, 15, false),
        ChineseLunarCalendar.fromSolar(LocalDate.of(2025, 10, 6)));
  }
}
