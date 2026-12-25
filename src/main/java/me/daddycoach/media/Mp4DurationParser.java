package me.daddycoach.media;

public final class Mp4DurationParser {
  private Mp4DurationParser() {}

  public static Integer durationMs(byte[] bytes) {
    if (bytes == null || bytes.length < 32) {
      return null;
    }
    for (int i = 0; i + 24 < bytes.length; i++) {
      if (bytes[i] == 'm' && bytes[i + 1] == 'v' && bytes[i + 2] == 'h' && bytes[i + 3] == 'd') {
        int version = bytes[i + 4] & 0xFF;
        long timescale;
        long duration;
        if (version == 1) {
          if (i + 36 > bytes.length) {
            return null;
          }
          timescale = u32(bytes, i + 24);
          duration = u64(bytes, i + 28);
        } else {
          if (i + 24 > bytes.length) {
            return null;
          }
          timescale = u32(bytes, i + 16);
          duration = u32(bytes, i + 20);
        }
        if (timescale <= 0 || duration < 0) {
          return null;
        }
        long ms = duration * 1000L / timescale;
        if (ms > Integer.MAX_VALUE) {
          return Integer.MAX_VALUE;
        }
        return (int) ms;
      }
    }
    return null;
  }

  public static boolean looksLikeMp4(byte[] bytes) {
    return bytes != null && bytes.length >= 12
        && bytes[4] == 'f' && bytes[5] == 't' && bytes[6] == 'y' && bytes[7] == 'p';
  }

  private static long u32(byte[] b, int off) {
    return (b[off] & 0xffL) << 24
        | (b[off + 1] & 0xffL) << 16
        | (b[off + 2] & 0xffL) << 8
        | (b[off + 3] & 0xffL);
  }

  private static long u64(byte[] b, int off) {
    return u32(b, off) << 32 | u32(b, off + 4);
  }
}
