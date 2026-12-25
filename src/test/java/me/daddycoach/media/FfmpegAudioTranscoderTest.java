package me.daddycoach.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import me.daddycoach.common.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FfmpegAudioTranscoderTest {
  @TempDir Path temp;

  @Test
  void missingFfmpegFailsWithUnavailable() {
    FfmpegAudioTranscoder transcoder = new FfmpegAudioTranscoder(
        temp.resolve("missing-ffmpeg").toString(),
        temp.resolve("missing-ffprobe").toString(),
        Duration.ofSeconds(5));
    assertFalse(transcoder.available());
    byte[] webm = new byte[] {0x1A, 0x45, (byte) 0xDF, (byte) 0xA3, 0, 1, 2, 3, 4, 5, 6, 7};
    ApiException error = assertThrows(ApiException.class, () -> transcoder.transcodeToM4a(webm, "audio/webm"));
    assertEquals("AUDIO_TRANSCODE_UNAVAILABLE", error.getCode());
    assertEquals(503, error.getStatus().value());
  }

  @Test
  void stubbedFfmpegPathTranscodesWithoutRealEncoder() throws Exception {
    Path stubM4a = temp.resolve("stub.m4a");
    Files.write(stubM4a, syntheticM4a());
    Path ffmpeg = writeExecutable("ffmpeg-stub", """
        #!/bin/sh
        if [ "$1" = "-version" ]; then
          echo "ffmpeg stub"
          exit 0
        fi
        out=""
        for arg in "$@"; do
          out="$arg"
        done
        cp "%s" "$out"
        exit 0
        """.formatted(stubM4a.toAbsolutePath()));
    Path ffprobe = writeExecutable("ffprobe-stub", """
        #!/bin/sh
        if [ "$1" = "-version" ]; then
          echo "ffprobe stub"
          exit 0
        fi
        echo "1.500"
        exit 0
        """);
    FfmpegAudioTranscoder transcoder = new FfmpegAudioTranscoder(
        ffmpeg.toString(), ffprobe.toString(), Duration.ofSeconds(5));
    assertTrue(transcoder.available());
    byte[] webm = new byte[] {0x1A, 0x45, (byte) 0xDF, (byte) 0xA3, 1, 2, 3, 4, 5, 6, 7, 8};
    AudioTranscoder.TranscodeResult result = transcoder.transcodeToM4a(webm, "audio/webm;codecs=opus");
    assertEquals("audio/mp4", result.mime());
    assertTrue(Mp4DurationParser.looksLikeMp4(result.bytes()));
    assertEquals(1500, result.durationMs());
  }

  @Test
  void corruptInputFailsCleanlyWhenFfmpegPresent() {
    assumeTrue(binaryOnPath("ffmpeg"), "ffmpeg is required for corrupt-input coverage");
    FfmpegAudioTranscoder transcoder = new FfmpegAudioTranscoder("ffmpeg", "ffprobe", Duration.ofSeconds(10));
    byte[] corrupt = new byte[64];
    corrupt[0] = 0x1A;
    corrupt[1] = 0x45;
    corrupt[2] = (byte) 0xDF;
    corrupt[3] = (byte) 0xA3;
    ApiException error = assertThrows(ApiException.class, () -> transcoder.transcodeToM4a(corrupt, "audio/webm"));
    assertEquals("AUDIO_INVALID", error.getCode());
    assertEquals(422, error.getStatus().value());
  }

  @Test
  void realFfmpegTranscodesWebmOpusToM4a() throws Exception {
    assumeTrue(binaryOnPath("ffmpeg") && binaryOnPath("ffprobe"), "ffmpeg/ffprobe required");
    Path webm = temp.resolve("sample.webm");
    run(temp, "ffmpeg", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=1.5",
        "-c:a", "libopus", "-f", "webm", webm.toString());
    byte[] input = Files.readAllBytes(webm);
    assertEquals("audio/webm", MediaTypeDetector.detect(input, "audio/webm;codecs=opus").mime());
    FfmpegAudioTranscoder transcoder = new FfmpegAudioTranscoder("ffmpeg", "ffprobe", Duration.ofSeconds(20));
    AudioTranscoder.TranscodeResult result = transcoder.transcodeToM4a(input, "audio/webm");
    assertEquals("audio/mp4", result.mime());
    assertTrue(Mp4DurationParser.looksLikeMp4(result.bytes()));
    assertTrue(result.durationMs() > 0);
    assertTrue(result.bytes().length > 0);
  }

  private Path writeExecutable(String name, String body) throws Exception {
    Path path = temp.resolve(name);
    Files.writeString(path, body, StandardCharsets.UTF_8);
    assertTrue(path.toFile().setExecutable(true));
    return path;
  }

  private static boolean binaryOnPath(String name) {
    try {
      Process process = new ProcessBuilder(name, "-version").start();
      return process.waitFor() == 0;
    } catch (Exception e) {
      return false;
    }
  }

  private static void run(Path dir, String... command) throws Exception {
    Process process = new ProcessBuilder(command).directory(dir.toFile()).inheritIO().start();
    assertEquals(0, process.waitFor());
  }

  static byte[] syntheticM4a() {
    byte[] bytes = new byte[64];
    bytes[0] = 0;
    bytes[1] = 0;
    bytes[2] = 0;
    bytes[3] = 24;
    bytes[4] = 'f';
    bytes[5] = 't';
    bytes[6] = 'y';
    bytes[7] = 'p';
    bytes[8] = 'M';
    bytes[9] = '4';
    bytes[10] = 'A';
    bytes[11] = ' ';
    return bytes;
  }
}
