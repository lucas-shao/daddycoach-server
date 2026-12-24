package me.daddycoach.media;

import me.daddycoach.common.ApiException;
import org.springframework.http.HttpStatus;

public final class WavParser {
  private WavParser() {}

  public static int durationMs(byte[] bytes) {
    if (bytes == null || bytes.length < 12 || !ascii(bytes, 0, "RIFF") || !ascii(bytes, 8, "WAVE")) {
      throw invalid();
    }
    int offset = 12;
    boolean sawFmt = false;
    boolean sawData = false;
    int byteRate = 0;
    int sampleRate = 0;
    int channels = 0;
    int bitsPerSample = 0;
    long dataSize = 0;
    while (offset + 8 <= bytes.length) {
      String chunkId = new String(bytes, offset, 4, java.nio.charset.StandardCharsets.US_ASCII);
      long chunkSize = leUInt(bytes, offset + 4);
      long dataStart = (long) offset + 8;
      if (chunkSize < 0 || dataStart + chunkSize > bytes.length) {
        throw invalid();
      }
      int start = (int) dataStart;
      int size = (int) chunkSize;
      if ("fmt ".equals(chunkId)) {
        if (chunkSize < 16) {
          throw invalid();
        }
        channels = leUShort(bytes, start + 2);
        sampleRate = (int) leUInt(bytes, start + 4);
        byteRate = (int) leUInt(bytes, start + 8);
        bitsPerSample = leUShort(bytes, start + 14);
        sawFmt = true;
      } else if ("data".equals(chunkId)) {
        dataSize = chunkSize;
        sawData = true;
      }
      long next = dataStart + chunkSize;
      if ((chunkSize & 1L) == 1L) {
        if (next < bytes.length) {
          next += 1;
        }
      }
      if (next > bytes.length) {
        throw invalid();
      }
      offset = (int) next;
      if (sawFmt && sawData && offset >= bytes.length) {
        break;
      }
    }
    if (!sawFmt || !sawData) {
      throw invalid();
    }
    if (byteRate <= 0 && sampleRate > 0 && channels > 0 && bitsPerSample > 0) {
      byteRate = sampleRate * channels * bitsPerSample / 8;
    }
    if (byteRate <= 0) {
      throw invalid();
    }
    long duration = (dataSize * 1000L) / byteRate;
    if (duration > Integer.MAX_VALUE) {
      throw invalid();
    }
    return (int) duration;
  }

  private static ApiException invalid() {
    return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "AUDIO_INVALID", "录音时长不符合要求");
  }

  private static boolean ascii(byte[] bytes, int offset, String text) {
    if (bytes.length < offset + text.length()) {
      return false;
    }
    for (int i = 0; i < text.length(); i++) {
      if (bytes[offset + i] != (byte) text.charAt(i)) {
        return false;
      }
    }
    return true;
  }

  private static int leUShort(byte[] b, int off) {
    if (off + 2 > b.length) {
      throw invalid();
    }
    return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8);
  }

  private static long leUInt(byte[] b, int off) {
    if (off + 4 > b.length) {
      throw invalid();
    }
    return (b[off] & 0xffL)
        | ((b[off + 1] & 0xffL) << 8)
        | ((b[off + 2] & 0xffL) << 16)
        | ((b[off + 3] & 0xffL) << 24);
  }
}
