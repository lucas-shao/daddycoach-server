package me.daddycoach.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import me.daddycoach.common.ApiException;
import org.junit.jupiter.api.Test;

public class WavParserTest {
  @Test
  void parsesCanonicalPcmWav() {
    byte[] wav = pcmWav(1200, false, false);
    assertEquals(1200, WavParser.durationMs(wav));
  }

  @Test
  void parsesFfmpegStyleWavWithListChunk() {
    byte[] wav = pcmWav(1500, true, false);
    assertEquals(1500, WavParser.durationMs(wav));
  }

  @Test
  void skipsOddSizedChunkUsingRiffPadding() {
    byte[] wav = pcmWav(1100, true, true);
    assertEquals(1100, WavParser.durationMs(wav));
  }

  @Test
  void rejectsTruncatedAndZeroDataWav() {
    byte[] truncated = new byte[] {'R', 'I', 'F', 'F', 4, 0, 0, 0, 'W', 'A', 'V', 'E'};
    ApiException truncatedError = assertThrows(ApiException.class, () -> WavParser.durationMs(truncated));
    assertEquals("AUDIO_INVALID", truncatedError.getCode());

    byte[] zeroData = pcmWav(0, true, false);
    assertEquals(0, WavParser.durationMs(zeroData));
    assertTrue(zeroData.length > 44);
  }

  public static byte[] pcmWav(int durationMs, boolean withList, boolean withOddJunk) {
    int sampleRate = 8000;
    int samples = durationMs <= 0 ? 0 : Math.max(1, sampleRate * durationMs / 1000);
    int dataSize = samples * 2;
    byte[] listPayload = withList ? listInfoPayload() : new byte[0];
    int extra = 0;
    if (withList) {
      extra += 8 + listPayload.length + (listPayload.length % 2);
    }
    if (withOddJunk) {
      extra += 8 + 1 + 1;
    }
    ByteBuffer buf = ByteBuffer.allocate(44 + extra + dataSize).order(ByteOrder.LITTLE_ENDIAN);
    buf.put("RIFF".getBytes(StandardCharsets.US_ASCII));
    buf.putInt(36 + extra + dataSize);
    buf.put("WAVE".getBytes(StandardCharsets.US_ASCII));
    buf.put("fmt ".getBytes(StandardCharsets.US_ASCII));
    buf.putInt(16);
    buf.putShort((short) 1);
    buf.putShort((short) 1);
    buf.putInt(sampleRate);
    buf.putInt(sampleRate * 2);
    buf.putShort((short) 2);
    buf.putShort((short) 16);
    if (withOddJunk) {
      buf.put("JUNK".getBytes(StandardCharsets.US_ASCII));
      buf.putInt(1);
      buf.put((byte) 0x7F);
      buf.put((byte) 0);
    }
    if (withList) {
      buf.put("LIST".getBytes(StandardCharsets.US_ASCII));
      buf.putInt(listPayload.length);
      buf.put(listPayload);
      if ((listPayload.length & 1) == 1) {
        buf.put((byte) 0);
      }
    }
    buf.put("data".getBytes(StandardCharsets.US_ASCII));
    buf.putInt(dataSize);
    buf.put(new byte[dataSize]);
    return buf.array();
  }

  private static byte[] listInfoPayload() {
    byte[] software = "Lavf61.7.100".getBytes(StandardCharsets.US_ASCII);
    ByteBuffer buf = ByteBuffer.allocate(4 + 8 + software.length).order(ByteOrder.LITTLE_ENDIAN);
    buf.put("INFO".getBytes(StandardCharsets.US_ASCII));
    buf.put("ISFT".getBytes(StandardCharsets.US_ASCII));
    buf.putInt(software.length);
    buf.put(software);
    return buf.array();
  }
}
