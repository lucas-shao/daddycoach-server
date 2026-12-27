package me.daddycoach.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class PlaybackTicketsTest {
  @Test
  void sameHourBucketProducesIdenticalExpiry() {
    Instant a = Instant.parse("2026-12-27T10:00:01Z");
    Instant b = Instant.parse("2026-12-27T10:59:59Z");
    Instant expA = PlaybackTickets.quantizedExpiry(a, 3600, 5);
    Instant expB = PlaybackTickets.quantizedExpiry(b, 3600, 5);
    assertEquals(expA, expB);
    assertEquals(Instant.parse("2026-12-27T12:00:00Z"), expA);
    assertTrue(expA.getEpochSecond() - b.getEpochSecond() >= 3600);
  }

  @Test
  void nextHourBucketMintsANewExpiry() {
    Instant first = PlaybackTickets.quantizedExpiry(Instant.parse("2026-12-27T10:59:59Z"), 3600, 5);
    Instant second = PlaybackTickets.quantizedExpiry(Instant.parse("2026-12-27T11:00:00Z"), 3600, 5);
    assertEquals(Instant.parse("2026-12-27T12:00:00Z"), first);
    assertEquals(Instant.parse("2026-12-27T13:00:00Z"), second);
  }
}
