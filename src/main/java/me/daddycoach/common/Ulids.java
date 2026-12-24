package me.daddycoach.common;

import java.security.SecureRandom;
import java.time.Instant;

public final class Ulids {
  private static final char[] CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
  private static final SecureRandom RANDOM = new SecureRandom();

  private Ulids() {}

  public static String next() {
    long time = Instant.now().toEpochMilli();
    char[] out = new char[26];
    for (int i = 9; i >= 0; i--) {
      out[i] = CROCKFORD[(int) (time & 31)];
      time >>>= 5;
    }
    byte[] entropy = new byte[10];
    RANDOM.nextBytes(entropy);
    int bitBuffer = 0;
    int bitCount = 0;
    int idx = 10;
    for (byte b : entropy) {
      bitBuffer = (bitBuffer << 8) | (b & 0xff);
      bitCount += 8;
      while (bitCount >= 5 && idx < 26) {
        bitCount -= 5;
        out[idx++] = CROCKFORD[(bitBuffer >>> bitCount) & 31];
      }
    }
    while (idx < 26) {
      out[idx++] = CROCKFORD[RANDOM.nextInt(32)];
    }
    return new String(out);
  }
}
