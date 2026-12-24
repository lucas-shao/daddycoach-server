package me.daddycoach.common;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

public final class Times {
  public static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
  private static final DateTimeFormatter ISO_OFFSET = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

  private Times() {}

  public static LocalDate businessDate(Clock clock) {
    return LocalDate.now(clock.withZone(SHANGHAI));
  }

  public static OffsetDateTime toShanghai(Instant instant) {
    if (instant == null) {
      return null;
    }
    return instant.atZone(SHANGHAI).toOffsetDateTime().truncatedTo(ChronoUnit.SECONDS);
  }

  public static String format(Instant instant) {
    OffsetDateTime odt = toShanghai(instant);
    return odt == null ? null : ISO_OFFSET.format(odt);
  }

  public static Instant startOfDay(LocalDate date) {
    return date.atStartOfDay(SHANGHAI).toInstant();
  }
}
