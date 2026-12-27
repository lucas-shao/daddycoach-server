package me.daddycoach.media;

import java.time.Instant;

public final class PlaybackTickets {
  private PlaybackTickets() {}

  /**
   * Quantize ticket expiry to a fixed bucket so repeated playback calls in the same
   * window mint the same HMAC ticket. Remaining TTL is always at least one bucket
   * (and at least the configured playback TTL).
   */
  public static Instant quantizedExpiry(Instant now, int bucketSeconds, int ttlMinutes) {
    int bucket = bucketSeconds <= 0 ? 3600 : bucketSeconds;
    long minTtl = Math.max(60L, ttlMinutes <= 0 ? 300L : ttlMinutes * 60L);
    long epoch = now.getEpochSecond();
    long bucketStart = Math.floorDiv(epoch, bucket) * (long) bucket;
    long extra = Math.max(minTtl, bucket);
    return Instant.ofEpochSecond(bucketStart + bucket + extra);
  }
}
